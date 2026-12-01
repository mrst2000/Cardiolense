package com.example.ml

import android.content.Context
import android.net.Uri
import com.example.data.model.ClassThresholdConfig
import com.example.data.model.DefaultEcgLabels
import com.example.data.model.ModelFileStatus
import com.example.data.model.ModelPackState
import com.example.data.model.StageTiming
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * Manages one-time offline AI model pack provisioning into `context.filesDir/models/`
 * (with secondary lookup in `context.assets`) plus a single shared LiteRT `Environment`.
 */
class ModelPackManager(private val context: Context) {

    companion object {
        const val DEFAULT_MODEL_PACK_URL =
            "https://github.com/mrst2000/pulselens-models/releases/download/v1.0/pulselens_android_assets.zip"

        const val FILE_UNET = "open_ecg_unet_int8.tflite"
        const val FILE_IMPUTE = "impute_ecg_int8.tflite"
        const val FILE_FOUNDER = "ecgfounder_12lead_int8.tflite"
        const val FILE_TASKS = "ecgfounder_tasks.txt"
        const val FILE_THRESHOLDS = "ecgfounder_thresholds.json"

        private const val MAX_REDIRECTS = 10
        private const val MAX_UNZIP_BYTES = 260L * 1024L * 1024L // 260 MB zip-bomb safety ceiling

        val EXPECTED_FILES = listOf(
            Triple(FILE_UNET, "Open-ECG-Digitizer U-Net", "~25 MB • 4-channel segmentation INT8"),
            Triple(FILE_IMPUTE, "ImputeECG Reconstructor", "~6 MB • 12-lead temporal completion INT8"),
            Triple(FILE_FOUNDER, "ECGFounder 150-Class AI", "~28 MB • 12-lead diagnostic classifier INT8"),
            Triple(FILE_TASKS, "150 Diagnosis Labels", "Newline-separated cardiac taxonomy"),
            Triple(FILE_THRESHOLDS, "Calibrated Thresholds", "Per-class acute MI/ST sensitivity JSON")
        )
    }

    val modelsDir: File get() = File(context.filesDir, "models").apply { mkdirs() }

    private val _state = MutableStateFlow(ModelPackState())
    val state: StateFlow<ModelPackState> = _state.asStateFlow()

    @Volatile
    private var sharedEnv: Environment? = null

    private var activeDownloadJob: Job? = null

    @Synchronized
    fun getSharedEnvironment(): Environment {
        return sharedEnv ?: Environment.create().also { sharedEnv = it }
    }

    fun refreshModelStatus() {
        val statuses = EXPECTED_FILES.map { (fileName, displayName, desc) ->
            val diskFile = File(modelsDir, fileName)
            if (diskFile.exists() && diskFile.length() > 0L) {
                ModelFileStatus(
                    fileName = fileName,
                    displayName = displayName,
                    expectedDescription = desc,
                    isPresent = true,
                    source = "Local Storage",
                    sizeBytes = diskFile.length()
                )
            } else {
                val assetSize = getAssetSizeOrZero(fileName)
                ModelFileStatus(
                    fileName = fileName,
                    displayName = displayName,
                    expectedDescription = desc,
                    isPresent = assetSize > 0L,
                    source = if (assetSize > 0L) "App Assets" else "Missing",
                    sizeBytes = assetSize
                )
            }
        }

        val requiredModelsPresent = listOf(FILE_UNET, FILE_IMPUTE, FILE_FOUNDER).all { name ->
            statuses.firstOrNull { it.fileName == name }?.isPresent == true
        }

        _state.update { cur ->
            cur.copy(
                isReady = requiredModelsPresent,
                files = statuses,
                statusMessage = when {
                    cur.isDownloading || cur.isExtracting -> cur.statusMessage
                    requiredModelsPresent -> "100% Offline AI Ready (3 Models Verified)"
                    else -> "Download once from GitHub or import local ZIP to enable offline AI"
                }
            )
        }
    }

    fun recordRunTelemetry(acceleratorUsed: String, timings: List<StageTiming>) {
        _state.update {
            it.copy(
                activeAccelerator = acceleratorUsed,
                lastTimings = timings
            )
        }
    }

    /**
     * Loads a LiteRT CompiledModel sequentially from `filesDir/models/` or `context.assets`,
     * attempting `Accelerator.GPU` first and cleanly falling back to `Accelerator.CPU` if `LiteRtException` is thrown.
     */
    data class LoadedCompiledModel(
        val model: CompiledModel,
        val acceleratorName: String
    )

    fun loadCompiledModel(fileName: String): LoadedCompiledModel {
        val env = getSharedEnvironment()
        val localFile = File(modelsDir, fileName)
        val useDisk = localFile.exists() && localFile.length() > 0L

        // Try GPU first, then fall back cleanly to CPU on LiteRtException
        return try {
            val gpuOptions = CompiledModel.Options(Accelerator.GPU)
            val model = if (useDisk) {
                CompiledModel.create(localFile.absolutePath, gpuOptions, env)
            } else {
                CompiledModel.create(context.assets, fileName, gpuOptions, env)
            }
            LoadedCompiledModel(model, "GPU")
        } catch (_: LiteRtException) {
            val cpuOptions = CompiledModel.Options(Accelerator.CPU)
            val model = if (useDisk) {
                CompiledModel.create(localFile.absolutePath, cpuOptions, env)
            } else {
                CompiledModel.create(context.assets, fileName, cpuOptions, env)
            }
            LoadedCompiledModel(model, "CPU")
        } catch (_: Throwable) {
            val cpuOptions = CompiledModel.Options(Accelerator.CPU)
            val model = if (useDisk) {
                CompiledModel.create(localFile.absolutePath, cpuOptions, env)
            } else {
                CompiledModel.create(context.assets, fileName, cpuOptions, env)
            }
            LoadedCompiledModel(model, "CPU")
        }
    }

    fun loadTaskLabels(): List<String> {
        val text = readTextResourceOrNull(FILE_TASKS) ?: return DefaultEcgLabels.LABELS_150
        val parsed = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return if (parsed.size >= 10) parsed else DefaultEcgLabels.LABELS_150
    }

    fun loadThresholds(labels: List<String>): Map<String, ClassThresholdConfig> {
        val raw = readTextResourceOrNull(FILE_THRESHOLDS)
            ?: return DefaultEcgLabels.buildDefaultThresholds(labels)
        return DefaultEcgLabels.parseThresholdsJson(raw, labels)
    }

    private fun readTextResourceOrNull(fileName: String): String? {
        val diskFile = File(modelsDir, fileName)
        if (diskFile.exists() && diskFile.length() > 0L) {
            return runCatching { diskFile.readText() }.getOrNull()
        }
        return runCatching {
            context.assets.open(fileName).bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    private fun getAssetSizeOrZero(fileName: String): Long {
        return runCatching {
            context.assets.openFd(fileName).use { it.length }
        }.getOrElse {
            runCatching {
                context.assets.open(fileName).use { stream ->
                    var total = 0L
                    val buf = ByteArray(8192)
                    while (true) {
                        val r = stream.read(buf)
                        if (r <= 0) break
                        total += r
                    }
                    total
                }
            }.getOrDefault(0L)
        }
    }

    /**
     * One-Tap Download from GitHub Release URL using HttpURLConnection with explicit HTTP
     * 301/302/303/307/308 redirect handling, streaming to cacheDir, real-time progress,
     * safe Zip-Slip protected extraction, verification, and cleanup.
     */
    suspend fun downloadAndInstallFromUrl(rawUrl: String) = withContext(Dispatchers.IO) {
        val trimmedUrl = rawUrl.trim()
        if (!trimmedUrl.startsWith("https://", ignoreCase = true)) {
            _state.update {
                it.copy(
                    isDownloading = false,
                    isExtracting = false,
                    errorMessage = "Please enter a valid HTTPS GitHub Release ZIP URL."
                )
            }
            return@withContext
        }

        val tempZip = File(context.cacheDir, "cardiolens_model_pack_tmp.zip")
        try {
            activeDownloadJob = coroutineContext[Job]
            _state.update {
                it.copy(
                    isDownloading = true,
                    isExtracting = false,
                    downloadProgress = 0f,
                    downloadedMb = 0f,
                    totalMb = 0f,
                    errorMessage = null,
                    statusMessage = "Connecting to GitHub Release..."
                )
            }

            val conn = openConnectionFollowingRedirects(trimmedUrl)
            try {
                val responseCode = conn.responseCode
                if (responseCode !in 200..299) {
                    throw IllegalStateException("Download failed (HTTP $responseCode). Check the release URL or use Import Local ZIP.")
                }

                val totalBytes = conn.contentLengthLong
                val totalMb = if (totalBytes > 0) totalBytes / (1024f * 1024f) else 0f

                if (tempZip.exists()) tempZip.delete()
                conn.inputStream.use { input ->
                    FileOutputStream(tempZip).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var downloaded = 0L
                        var lastEmit = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L) {
                                lastEmit = now
                                val dlMb = downloaded / (1024f * 1024f)
                                val frac = if (totalBytes > 0) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
                                val msg = if (totalBytes > 0) {
                                    String.format("Downloading %.1f / %.1f MB (%d%%)", dlMb, totalMb, (frac * 100).toInt())
                                } else {
                                    String.format("Downloading %.1f MB...", dlMb)
                                }
                                _state.update {
                                    it.copy(
                                        downloadedMb = dlMb,
                                        totalMb = totalMb,
                                        downloadProgress = frac,
                                        statusMessage = msg
                                    )
                                }
                            }
                        }
                        output.flush()
                    }
                }
            } finally {
                conn.disconnect()
            }

            // Extract safely into filesDir/models/
            _state.update {
                it.copy(
                    isDownloading = false,
                    isExtracting = true,
                    downloadProgress = 1f,
                    statusMessage = "Extracting & verifying offline AI models..."
                )
            }

            FileInputStream(tempZip).use { fis ->
                extractZipSafelyToModelsDir(fis)
            }

            _state.update {
                it.copy(
                    isDownloading = false,
                    isExtracting = false,
                    errorMessage = null,
                    statusMessage = "Offline AI model pack installed!"
                )
            }
            refreshModelStatus()
        } catch (ce: CancellationException) {
            _state.update {
                it.copy(
                    isDownloading = false,
                    isExtracting = false,
                    statusMessage = "Download cancelled.",
                    errorMessage = null
                )
            }
            throw ce
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isDownloading = false,
                    isExtracting = false,
                    errorMessage = e.message ?: "Unable to download model pack.",
                    statusMessage = "Download failed — tap Retry or Import Local ZIP"
                )
            }
        } finally {
            if (tempZip.exists()) tempZip.delete()
            activeDownloadJob = null
        }
    }

    /**
     * Offline fallback: Imports a local ZIP picked via SAF (`ActivityResultContracts.OpenDocument`)
     * and extracts directly into `context.filesDir/models/` with Zip-Slip protection.
     */
    suspend fun importLocalZip(uri: Uri) = withContext(Dispatchers.IO) {
        try {
            _state.update {
                it.copy(
                    isDownloading = false,
                    isExtracting = true,
                    errorMessage = null,
                    statusMessage = "Importing local offline AI pack..."
                )
            }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                extractZipSafelyToModelsDir(stream)
            } ?: throw IllegalStateException("Could not open selected ZIP file.")

            _state.update {
                it.copy(
                    isExtracting = false,
                    errorMessage = null,
                    statusMessage = "Local AI model pack imported!"
                )
            }
            refreshModelStatus()
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isExtracting = false,
                    errorMessage = e.message ?: "Failed to import ZIP file.",
                    statusMessage = "Import failed — verify the ZIP contains the 3 .tflite models"
                )
            }
        }
    }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
    }

    suspend fun deleteCachedModels() = withContext(Dispatchers.IO) {
        modelsDir.listFiles()?.forEach { it.delete() }
        _state.update {
            it.copy(
                errorMessage = null,
                statusMessage = "Cached offline models removed."
            )
        }
        refreshModelStatus()
    }

    /**
     * Follows HTTP 301/302/303/307/308 redirects explicitly (GitHub releases redirect to
     * objects.githubusercontent.com) and validates every redirect target uses HTTPS.
     */
    private fun openConnectionFollowingRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        var redirects = 0
        while (redirects < MAX_REDIRECTS) {
            val url = URL(currentUrl)
            if (!url.protocol.equals("https", ignoreCase = true)) {
                throw SecurityException("Blocked non-HTTPS redirect target.")
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 45_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "CardioLens-Android/1.0")
                setRequestProperty("Accept", "application/octet-stream, application/zip, */*")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect missing Location header (HTTP $code).")
                }
                currentUrl = URL(url, location).toString()
                redirects++
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many HTTP redirects while downloading model pack.")
    }

    /**
     * Extracts target model files into `filesDir/models/` with strict Zip-Slip canonical path
     * protection, flattening nested ZIP subdirectories so all target files sit directly inside `models/`.
     */
    private fun extractZipSafelyToModelsDir(rawStream: InputStream) {
        val targetDir = modelsDir
        val canonicalRoot = targetDir.canonicalPath + File.separator
        val allowedNames = setOf(FILE_UNET, FILE_IMPUTE, FILE_FOUNDER, FILE_TASKS, FILE_THRESHOLDS)
        var totalExtractedBytes = 0L
        var extractedTargetCount = 0

        ZipInputStream(BufferedInputStream(rawStream)).use { zis ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }

                // Flatten nested folder path cleanly & reject any traversal tokens
                val rawName = entry.name.replace('\\', '/')
                if (rawName.contains("..")) {
                    zis.closeEntry()
                    throw SecurityException("Blocked unsafe ZIP entry path: $rawName")
                }
                val baseName = rawName.substringAfterLast('/').trim()
                if (baseName.isEmpty() || baseName.startsWith(".")) {
                    zis.closeEntry()
                    continue
                }

                // Only unpack recognized CardioLens/PulseLens assets (ignore macOS __MACOSX junk)
                if (baseName !in allowedNames) {
                    zis.closeEntry()
                    continue
                }

                val outFile = File(targetDir, baseName)
                if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                    zis.closeEntry()
                    throw SecurityException("Zip-Slip path traversal blocked for $baseName")
                }

                val tempOut = File(targetDir, "$baseName.part")
                FileOutputStream(tempOut).use { fos ->
                    var fileBytes = 0L
                    while (true) {
                        val read = zis.read(buf)
                        if (read == -1) break
                        totalExtractedBytes += read
                        fileBytes += read
                        if (totalExtractedBytes > MAX_UNZIP_BYTES) {
                            throw IllegalStateException("ZIP archive exceeded safe size limit.")
                        }
                        fos.write(buf, 0, read)
                    }
                    fos.flush()
                    if (fileBytes <= 0L) {
                        throw IllegalStateException("Extracted file $baseName is empty (0 bytes).")
                    }
                }
                if (outFile.exists()) outFile.delete()
                if (!tempOut.renameTo(outFile)) {
                    tempOut.copyTo(outFile, overwrite = true)
                    tempOut.delete()
                }
                extractedTargetCount++
                zis.closeEntry()
            }
        }

        if (extractedTargetCount == 0) {
            throw IllegalStateException(
                "No recognized model files found inside ZIP. Expected open_ecg_unet_int8.tflite, impute_ecg_int8.tflite, and ecgfounder_12lead_int8.tflite."
            )
        }

        // Verify all 3 core .tflite files exist with non-zero size
        val missingCore = listOf(FILE_UNET, FILE_IMPUTE, FILE_FOUNDER).filter { name ->
            val f = File(targetDir, name)
            !f.exists() || f.length() <= 0L
        }
        if (missingCore.isNotEmpty()) {
            throw IllegalStateException("Incomplete model pack. Missing: ${missingCore.joinToString()}")
        }
    }
}

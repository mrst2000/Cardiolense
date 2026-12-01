package com.example

import android.app.Activity
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ImagePrepScreen
import com.example.ui.screens.ModelInspectorSheet
import com.example.ui.screens.ProcessingScreen
import com.example.ui.screens.ReportScreen
import com.example.ui.theme.CardioLensTheme
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.RESULT_FORMAT_JPEG
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.SCANNER_MODE_BASE
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.launch

const val ROUTE_HOME = "home"
const val ROUTE_IMAGE_REVIEW = "image_review"
const val ROUTE_PROCESSING = "processing"
const val ROUTE_REPORT = "report"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        setContent {
            CardioLensApp()
        }
    }
}

@Composable
fun CardioLensApp(
    viewModel: CardioLensViewModel = viewModel()
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val isDarkTheme by viewModel.darkTheme.collectAsStateWithLifecycle()
    val modelPackState by viewModel.modelPackState.collectAsStateWithLifecycle()
    val modelPackUrl by viewModel.modelPackUrl.collectAsStateWithLifecycle()
    val scanConfig by viewModel.scanConfig.collectAsStateWithLifecycle()
    val channelMapping by viewModel.unetChannelMapping.collectAsStateWithLifecycle()
    val scanHistory by viewModel.scanHistory.collectAsStateWithLifecycle()
    val pipelineProgress by viewModel.pipelineProgress.collectAsStateWithLifecycle()
    val activeReport by viewModel.activeReport.collectAsStateWithLifecycle()
    val pendingReviewBitmap by viewModel.pendingReviewBitmap.collectAsStateWithLifecycle()
    val showModelSheet by viewModel.showModelSheet.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    // Route camera scan or gallery pick to Pre-Analysis Rotate & Crop Review Screen first
    val openImageForReview: (android.net.Uri) -> Unit = { uri ->
        viewModel.prepareImageForReview(uri) {
            navController.navigate(ROUTE_IMAGE_REVIEW) {
                launchSingleTop = true
            }
        }
    }

    // 1. ML Kit Document Scanner: SCANNER_MODE_BASE + RESULT_FORMAT_JPEG + pageLimit(1) + galleryImportAllowed(true)
    val scannerOptions = remember {
        GmsDocumentScannerOptions.Builder()
            .setScannerMode(SCANNER_MODE_BASE)
            .setResultFormats(RESULT_FORMAT_JPEG)
            .setPageLimit(1)
            .setGalleryImportAllowed(true)
            .build()
    }
    val documentScanner = remember(scannerOptions) {
        GmsDocumentScanning.getClient(scannerOptions)
    }

    // 2. Android Photo Picker (Zero storage permissions required)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            openImageForReview(uri)
        }
    }

    val docScannerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
            val pageUri = scanResult?.pages?.firstOrNull()?.imageUri
            if (pageUri != null) {
                openImageForReview(pageUri)
            } else {
                viewModel.showMessage("No scanned ECG page returned. Please try again.")
            }
        }
    }

    // 3. SAF OpenDocument ZIP Picker for Offline Local Model Pack Import
    val localZipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importLocalZip(uri)
        }
    }

    val startCameraScan: () -> Unit = {
        if (activity != null) {
            documentScanner.getStartScanIntent(activity)
                .addOnSuccessListener { intentSender ->
                    val request = IntentSenderRequest.Builder(intentSender).build()
                    docScannerLauncher.launch(request)
                }
                .addOnFailureListener {
                    viewModel.showMessage("ML Kit Document Scanner unavailable on this device — opening Photo Picker instead.")
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
        } else {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
    }

    val startGalleryImport: () -> Unit = {
        photoPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    val startLocalZipImport: () -> Unit = {
        localZipPickerLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
    }

    CardioLensTheme(darkTheme = isDarkTheme) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.navigationBarsPadding()
                )
            }
        ) { _ ->
            Box(
                modifier = Modifier.fillMaxSize()
            ) {
                NavHost(
                    navController = navController,
                    startDestination = ROUTE_HOME
                ) {
                    composable(ROUTE_HOME) {
                        HomeScreen(
                            modelPackState = modelPackState,
                            scanConfig = scanConfig,
                            history = scanHistory,
                            isDarkTheme = isDarkTheme,
                            onToggleTheme = { viewModel.toggleDarkTheme() },
                            onOpenModelInspector = { viewModel.setShowModelSheet(true) },
                            onDownloadModels = { viewModel.downloadModelPack(modelPackUrl) },
                            onCancelDownload = { viewModel.cancelDownload() },
                            onImportLocalZip = startLocalZipImport,
                            onScanPaperEcg = startCameraScan,
                            onImportGalleryImage = startGalleryImport,
                            onTryPreviewCase = { previewCase ->
                                viewModel.runPreviewShowcase(
                                    caseType = previewCase,
                                    onNavigateToProcessing = {
                                        navController.navigate(ROUTE_PROCESSING) { launchSingleTop = true }
                                    },
                                    onNavigateToReport = {
                                        navController.navigate(ROUTE_REPORT) {
                                            popUpTo(ROUTE_HOME) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    },
                                    onFailureBack = {
                                        navController.popBackStack(ROUTE_HOME, inclusive = false)
                                    }
                                )
                            },
                            onLayoutChange = { viewModel.updatePaperLayout(it) },
                            onSpeedChange = { viewModel.updatePaperSpeed(it) },
                            onGainChange = { viewModel.updatePaperGain(it) },
                            onOpenHistoryScan = { id ->
                                viewModel.openSavedReport(id) {
                                    navController.navigate(ROUTE_REPORT) { launchSingleTop = true }
                                }
                            },
                            onDeleteHistoryScan = { id -> viewModel.deleteSavedScan(id) }
                        )
                    }

                    composable(ROUTE_IMAGE_REVIEW) {
                        val reviewBmp = pendingReviewBitmap
                        if (reviewBmp != null) {
                            ImagePrepScreen(
                                bitmap = reviewBmp,
                                scanConfig = scanConfig,
                                onRotate = { deg -> viewModel.rotatePendingReview(deg) },
                                onLayoutChange = { viewModel.updatePaperLayout(it) },
                                onBack = {
                                    viewModel.clearPendingReview()
                                    navController.popBackStack(ROUTE_HOME, inclusive = false)
                                },
                                onConfirmAnalyze = { l, t, r, b ->
                                    viewModel.analyzeReviewedBitmap(
                                        cropLeft = l,
                                        cropTop = t,
                                        cropRight = r,
                                        cropBottom = b,
                                        onNavigateToProcessing = {
                                            navController.navigate(ROUTE_PROCESSING) { launchSingleTop = true }
                                        },
                                        onNavigateToReport = {
                                            navController.navigate(ROUTE_REPORT) {
                                                popUpTo(ROUTE_HOME) { inclusive = false }
                                                launchSingleTop = true
                                            }
                                        },
                                        onFailureBack = {
                                            navController.popBackStack(ROUTE_HOME, inclusive = false)
                                        }
                                    )
                                }
                            )
                        } else {
                            LaunchedEffect(Unit) {
                                navController.popBackStack(ROUTE_HOME, inclusive = false)
                            }
                        }
                    }

                    composable(ROUTE_PROCESSING) {
                        ProcessingScreen(progress = pipelineProgress)
                    }

                    composable(ROUTE_REPORT) {
                        val currentReport = activeReport
                        if (currentReport != null) {
                            ReportScreen(
                                report = currentReport,
                                onBack = { navController.popBackStack(ROUTE_HOME, inclusive = false) },
                                onRescan = startCameraScan,
                                onShareReport = {
                                    scope.launch {
                                        val shareIntent = viewModel.createShareIntent(currentReport)
                                        context.startActivity(Intent.createChooser(shareIntent, "Share CardioLens ECG Report"))
                                    }
                                },
                                onOpenModelInspector = { viewModel.setShowModelSheet(true) }
                            )
                        } else {
                            LaunchedEffect(Unit) {
                                navController.popBackStack(ROUTE_HOME, inclusive = false)
                            }
                        }
                    }
                }

                if (showModelSheet) {
                    ModelInspectorSheet(
                        state = modelPackState,
                        currentUrl = modelPackUrl,
                        channelMapping = channelMapping,
                        onDismiss = { viewModel.setShowModelSheet(false) },
                        onDownloadUrl = { url -> viewModel.downloadModelPack(url) },
                        onCancelDownload = { viewModel.cancelDownload() },
                        onImportLocalZip = startLocalZipImport,
                        onDeleteCachedModels = { viewModel.deleteCachedModels() },
                        onUpdateChannelMapping = { viewModel.updateUnetChannelMapping(it) }
                    )
                }
            }
        }
    }
}

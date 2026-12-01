package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class CardioExtendedColors(
    val medicalTeal: Color,
    val medicalTealContainer: Color,
    val alertCrimson: Color,
    val alertCrimsonContainer: Color,
    val cautionAmber: Color,
    val cautionAmberContainer: Color,
    val electricIndigo: Color,
    val electricIndigoContainer: Color,
    val clinicalMint: Color,
    val imputedViolet: Color,
    val cardBorder: Color,
    val ecgGridBg: Color,
    val ecgGridMajor: Color,
    val ecgGridMinor: Color,
    val isDark: Boolean
)

val LocalCardioColors = staticCompositionLocalOf {
    CardioExtendedColors(
        medicalTeal = MedicalTeal,
        medicalTealContainer = MedicalTealContainer,
        alertCrimson = AlertCrimson,
        alertCrimsonContainer = AlertCrimsonContainer,
        cautionAmber = CautionAmber,
        cautionAmberContainer = CautionAmberContainer,
        electricIndigo = ElectricIndigo,
        electricIndigoContainer = ElectricIndigoContainer,
        clinicalMint = ClinicalMint,
        imputedViolet = ImputedViolet,
        cardBorder = ObsidianBorder,
        ecgGridBg = EcgGridDarkBg,
        ecgGridMajor = EcgGridDarkMajor,
        ecgGridMinor = EcgGridDarkMinor,
        isDark = true
    )
}

private val CardioDarkColorScheme = darkColorScheme(
    primary = MedicalTeal,
    onPrimary = ObsidianCanvas,
    primaryContainer = MedicalTealContainer,
    onPrimaryContainer = MedicalTeal,
    secondary = ElectricIndigo,
    onSecondary = Color.White,
    secondaryContainer = ElectricIndigoContainer,
    onSecondaryContainer = Color(0xFFC7C4FF),
    tertiary = CautionAmber,
    onTertiary = ObsidianCanvas,
    tertiaryContainer = CautionAmberContainer,
    onTertiaryContainer = CautionAmber,
    error = AlertCrimson,
    onError = Color.White,
    errorContainer = AlertCrimsonContainer,
    onErrorContainer = Color(0xFFFFB4BE),
    background = ObsidianCanvas,
    onBackground = TextPrimaryDark,
    surface = ObsidianSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = Color(0xFF0F1625),
    surfaceContainer = ObsidianSurface,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    surfaceContainerHighest = ObsidianSurfaceHighest,
    outline = ObsidianBorder,
    outlineVariant = Color(0xFF1E2B45)
)

private val CardioLightColorScheme = lightColorScheme(
    primary = MedicalTealLight,
    onPrimary = Color.White,
    primaryContainer = MedicalTealLightContainer,
    onPrimaryContainer = Color(0xFF004F42),
    secondary = ElectricIndigoLight,
    onSecondary = Color.White,
    secondaryContainer = ElectricIndigoLightContainer,
    onSecondaryContainer = Color(0xFF282099),
    tertiary = CautionAmberLight,
    onTertiary = Color.White,
    tertiaryContainer = CautionAmberLightContainer,
    onTertiaryContainer = Color(0xFF6B3E00),
    error = AlertCrimsonLight,
    onError = Color.White,
    errorContainer = AlertCrimsonLightContainer,
    onErrorContainer = Color(0xFF8A0E26),
    background = PorcelainCanvas,
    onBackground = TextPrimaryLight,
    surface = PorcelainSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = PorcelainSurfaceHigh,
    onSurfaceVariant = TextSecondaryLight,
    surfaceContainerLowest = PorcelainSurface,
    surfaceContainerLow = Color(0xFFF9FBFE),
    surfaceContainer = PorcelainSurface,
    surfaceContainerHigh = PorcelainSurfaceHigh,
    surfaceContainerHighest = PorcelainSurfaceHighest,
    outline = PorcelainBorder,
    outlineVariant = Color(0xFFDCE5F0)
)

val CardioShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

object CardioTheme {
    val colors: CardioExtendedColors
        @Composable get() = LocalCardioColors.current
}

@Composable
fun CardioLensTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) CardioDarkColorScheme else CardioLightColorScheme
    val extendedColors = if (darkTheme) {
        CardioExtendedColors(
            medicalTeal = MedicalTeal,
            medicalTealContainer = MedicalTealContainer,
            alertCrimson = AlertCrimson,
            alertCrimsonContainer = AlertCrimsonContainer,
            cautionAmber = CautionAmber,
            cautionAmberContainer = CautionAmberContainer,
            electricIndigo = ElectricIndigo,
            electricIndigoContainer = ElectricIndigoContainer,
            clinicalMint = ClinicalMint,
            imputedViolet = ImputedViolet,
            cardBorder = ObsidianBorder,
            ecgGridBg = EcgGridDarkBg,
            ecgGridMajor = EcgGridDarkMajor,
            ecgGridMinor = EcgGridDarkMinor,
            isDark = true
        )
    } else {
        CardioExtendedColors(
            medicalTeal = MedicalTealLight,
            medicalTealContainer = MedicalTealLightContainer,
            alertCrimson = AlertCrimsonLight,
            alertCrimsonContainer = AlertCrimsonLightContainer,
            cautionAmber = CautionAmberLight,
            cautionAmberContainer = CautionAmberLightContainer,
            electricIndigo = ElectricIndigoLight,
            electricIndigoContainer = ElectricIndigoLightContainer,
            clinicalMint = Color(0xFF059669),
            imputedViolet = ImputedVioletLight,
            cardBorder = PorcelainBorder,
            ecgGridBg = EcgGridLightBg,
            ecgGridMajor = EcgGridLightMajor,
            ecgGridMinor = EcgGridLightMinor,
            isDark = false
        )
    }

    CompositionLocalProvider(LocalCardioColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CardioTypography,
            shapes = CardioShapes,
            content = content
        )
    }
}

package com.kino.desktop.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kino.desktop.data.preferences.AccentPreset
import com.kino.desktop.data.preferences.ThemeMode
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg

// Kino Flagship Netflix-Red & Near-Black OLED Palette (synchronized 1:1 with Android VelaTheme.kt)
val KinoTrueBlack = Color(0xFF0A0A0D)
val KinoSurface = Color(0xFF14141A)
val KinoSurfaceElevated = Color(0xFF1C1C24)
val KinoSurfaceHigh = Color(0xFF252530)
val KinoCrimson = Color(0xFFE50914)
val KinoCrimsonHover = Color(0xFFF6121D)
val KinoCrimsonDeep = Color(0xFFB20710)
val KinoRedGlow = Color(0x59E50914) // rgba(229, 9, 20, 0.35)
val KinoNavPillBg = Color(0x38E50914)
val KinoNavPillBorder = Color(0x99E50914)
val KinoCrimsonLight = Color(0xFFFFFFFF)
val KinoCrimsonContainer = Color(0xFF3A080C)
val KinoOnPrimary = Color(0xFFFFFFFF)
val KinoTextPrimary = Color(0xFFF6F7FA)
val KinoTextSecondary = Color(0xFFA1A6B8)
val KinoOutline = Color(0xFF2A2A36)
val KinoError = Color(0xFFFF5A5F)

// Optional Light Palette (crisp high-contrast buttons & text)
val KinoLightBg = Color(0xFFF6F7FA)
val KinoLightSurface = Color(0xFFFFFFFF)
val KinoLightElevated = Color(0xFFECEEF4)
val KinoLightPrimary = Color(0xFFB20710)
val KinoLightText = Color(0xFF10131A)
val KinoLightSecondary = Color(0xFF525A6D)

object KinoMotion {
    const val FAST_MS = 180
    const val DEFAULT_MS = 220
    const val EMPHASIZED_MS = 250
}

object KinoSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 28.dp
}

object KinoRadii {
    val chip = 8.dp
    val control = 12.dp
    val card = 16.dp
    val hero = 22.dp
}

private val KinoTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.1).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontFeatureSettings = "tnum"
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = "tnum"
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum"
    )
)

private val KinoShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

val LocalReducedMotion = staticCompositionLocalOf { false }

fun isWindowsSystemDark(): Boolean = runCatching {
    val light = Advapi32Util.registryGetIntValue(
        WinReg.HKEY_CURRENT_USER,
        "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
        "AppsUseLightTheme"
    )
    light == 0
}.getOrDefault(true)

fun readWindowsAccentColor(): Color? = runCatching {
    val abgr = Advapi32Util.registryGetIntValue(
        WinReg.HKEY_CURRENT_USER,
        "Software\\Microsoft\\Windows\\DWM",
        "AccentColor"
    )
    val r = abgr and 0xFF
    val g = (abgr ushr 8) and 0xFF
    val b = (abgr ushr 16) and 0xFF
    Color(r / 255f, g / 255f, b / 255f, 1f)
}.getOrNull()

fun isWindowsReducedMotion(): Boolean = runCatching {
    val enabled = Advapi32Util.registryGetIntValue(
        WinReg.HKEY_CURRENT_USER,
        "Control Panel\\Desktop",
        "UserPreferencesMask"
    )
    enabled == 0
}.getOrDefault(false)

@Composable
fun KinoTheme(
    themeMode: ThemeMode = ThemeMode.OLED_DARK,
    dynamicColor: Boolean = false,
    accentPreset: AccentPreset = AccentPreset.CRIMSON,
    content: @Composable () -> Unit
) {
    val systemDark = remember { isWindowsSystemDark() }
    val useDark = when (themeMode) {
        ThemeMode.OLED_DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }
    val winAccent = remember(dynamicColor) { if (dynamicColor) readWindowsAccentColor() else null }

    val colorScheme = if (useDark) {
        val primary = winAccent ?: Color(accentPreset.darkHex)
        val container = if (winAccent != null) lerp(KinoTrueBlack, winAccent, 0.22f) else Color(accentPreset.containerDarkHex)
        val onContainer = if (winAccent != null) lerp(winAccent, Color.White, 0.45f) else Color(accentPreset.highlightHex)
        darkColorScheme(
            primary = primary,
            onPrimary = KinoOnPrimary,
            primaryContainer = container,
            onPrimaryContainer = onContainer,
            secondary = Color(0xFFC8D0E0),
            onSecondary = Color(0xFF10131C),
            secondaryContainer = KinoSurfaceElevated,
            onSecondaryContainer = KinoTextPrimary,
            tertiary = Color(0xFF7CB4FF),
            onTertiary = Color(0xFF0A1728),
            background = KinoTrueBlack,
            onBackground = KinoTextPrimary,
            surface = KinoSurface,
            onSurface = KinoTextPrimary,
            surfaceVariant = KinoSurfaceElevated,
            onSurfaceVariant = KinoTextSecondary,
            surfaceContainerLowest = KinoTrueBlack,
            surfaceContainerLow = Color(0xFF101016),
            surfaceContainer = KinoSurface,
            surfaceContainerHigh = KinoSurfaceElevated,
            surfaceContainerHighest = KinoSurfaceHigh,
            outline = Color(0xFF3A3A48),
            outlineVariant = KinoOutline,
            error = KinoError,
            onError = Color(0xFF260608)
        )
    } else {
        val primary = winAccent ?: Color(accentPreset.lightHex)
        val container = lerp(Color.White, primary, 0.14f)
        val onContainer = lerp(primary, Color.Black, 0.45f)
        lightColorScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = container,
            onPrimaryContainer = onContainer,
            secondary = Color(0xFF475063),
            onSecondary = Color.White,
            secondaryContainer = KinoLightElevated,
            onSecondaryContainer = KinoLightText,
            background = KinoLightBg,
            onBackground = KinoLightText,
            surface = KinoLightSurface,
            onSurface = KinoLightText,
            surfaceVariant = KinoLightElevated,
            onSurfaceVariant = KinoLightSecondary,
            outlineVariant = Color(0xFFDCDFE8),
            error = Color(0xFFC42B2B),
            onError = Color.White
        )
    }

    val reducedMotion = remember { isWindowsReducedMotion() }

    CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KinoTypography,
            shapes = KinoShapes
        ) {
            CompositionLocalProvider(
                LocalContentColor provides colorScheme.onBackground,
                content = content
            )
        }
    }
}

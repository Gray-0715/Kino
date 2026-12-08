package com.vela.player.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.vela.player.data.preferences.ThemeMode

// Kino Flagship Netflix-Red & Near-Black OLED Palette (synchronized 1:1 with Desktop KinoTheme.kt)
val VelaTrueBlack = Color(0xFF0A0A0D)
val VelaSurface = Color(0xFF14141A)
val VelaSurfaceElevated = Color(0xFF1C1C24)
val VelaSurfaceHigh = Color(0xFF252530)
val VelaAmber = Color(0xFFE50914)
val VelaRedHover = Color(0xFFF6121D)
val VelaRedDeep = Color(0xFFB20710)
val VelaRedGlow = Color(0x59E50914) // rgba(229, 9, 20, 0.35)
val VelaNavPillBg = Color(0x38E50914)
val VelaNavPillBorder = Color(0x99E50914)
val VelaAmberLight = Color(0xFFFFFFFF)
val VelaAmberContainer = Color(0xFF3A080C)
val VelaOnAmber = Color(0xFFFFFFFF)
val VelaTextPrimary = Color(0xFFF6F7FA)
val VelaTextSecondary = Color(0xFFA1A6B8)
val VelaOutline = Color(0xFF2A2A36)
val VelaError = Color(0xFFFF5A5F)

// Optional Light Palette (crisp high-contrast buttons & text)
val VelaLightBg = Color(0xFFF6F7FA)
val VelaLightSurface = Color(0xFFFFFFFF)
val VelaLightElevated = Color(0xFFECEEF4)
val VelaLightAmber = Color(0xFFB20710)
val VelaLightText = Color(0xFF10131A)
val VelaLightSecondary = Color(0xFF525A6D)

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
}

object KinoRadii {
    val chip = 8.dp
    val control = 12.dp
    val card = 16.dp
    val hero = 22.dp
}

private val VelaOledColorScheme = darkColorScheme(
    primary = VelaAmber,
    onPrimary = VelaOnAmber,
    primaryContainer = VelaAmberContainer,
    onPrimaryContainer = VelaAmberLight,
    secondary = Color(0xFFC8D0E0),
    onSecondary = Color(0xFF10131C),
    secondaryContainer = VelaSurfaceElevated,
    onSecondaryContainer = VelaTextPrimary,
    tertiary = Color(0xFF7CB4FF),
    onTertiary = Color(0xFF0A1728),
    background = VelaTrueBlack,
    onBackground = VelaTextPrimary,
    surface = VelaSurface,
    onSurface = VelaTextPrimary,
    surfaceVariant = VelaSurfaceElevated,
    onSurfaceVariant = VelaTextSecondary,
    surfaceContainerLowest = VelaTrueBlack,
    surfaceContainerLow = Color(0xFF101016),
    surfaceContainer = VelaSurface,
    surfaceContainerHigh = VelaSurfaceElevated,
    surfaceContainerHighest = VelaSurfaceHigh,
    outline = Color(0xFF3A3A48),
    outlineVariant = VelaOutline,
    error = VelaError,
    onError = Color(0xFF260608)
)

private val VelaLightColorScheme = lightColorScheme(
    primary = VelaLightAmber,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFDE4E8),
    onPrimaryContainer = Color(0xFF660717),
    secondary = Color(0xFF475063),
    onSecondary = Color.White,
    secondaryContainer = VelaLightElevated,
    onSecondaryContainer = VelaLightText,
    background = VelaLightBg,
    onBackground = VelaLightText,
    surface = VelaLightSurface,
    onSurface = VelaLightText,
    surfaceVariant = VelaLightElevated,
    onSurfaceVariant = VelaLightSecondary,
    outlineVariant = Color(0xFFDCDFE8),
    error = Color(0xFFC42B2B),
    onError = Color.White
)

private val VelaTypography = Typography(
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

private val VelaShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

val LocalReducedMotion = staticCompositionLocalOf { false }

fun isSystemReduceMotionEnabled(context: Context): Boolean {
    return runCatching {
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        scale == 0f
    }.getOrDefault(false)
}

@Composable
fun VelaTheme(
    themeMode: ThemeMode = ThemeMode.OLED_DARK,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        ThemeMode.OLED_DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (useDark) {
                dynamicDarkColorScheme(context).copy(
                    background = VelaTrueBlack,
                    surfaceContainerLowest = VelaTrueBlack
                )
            } else {
                dynamicLightColorScheme(context)
            }
        }
        useDark -> VelaOledColorScheme
        else -> VelaLightColorScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>()
                .firstOrNull()
            activity?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !useDark
                controller.isAppearanceLightNavigationBars = !useDark
            }
        }
    }

    val motion = remember(context) { androidx.compose.runtime.mutableStateOf(isSystemReduceMotionEnabled(context)) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        motion.value = isSystemReduceMotionEnabled(context)
    }
    val reducedMotion = motion.value

    CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = VelaTypography,
            shapes = VelaShapes
        ) {
            CompositionLocalProvider(
                LocalContentColor provides colorScheme.onBackground,
                content = content
            )
        }
    }
}

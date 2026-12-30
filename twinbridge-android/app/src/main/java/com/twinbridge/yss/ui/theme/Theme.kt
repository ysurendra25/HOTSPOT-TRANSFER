package com.twinbridge.yss.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

data class ThemeConfig(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val seedColorKey: String = "blue"
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

private fun buildDarkScheme(seed: Color) = darkColorScheme(
    primary = seed,
    secondary = seed.copy(alpha = 0.7f),
    tertiary = seed.copy(alpha = 0.5f),
)

private fun buildLightScheme(seed: Color) = lightColorScheme(
    primary = seed,
    secondary = seed.copy(alpha = 0.7f),
    tertiary = seed.copy(alpha = 0.5f),
)

@Composable
fun TwinBridgeTheme(
    config: ThemeConfig = ThemeConfig(),
    content: @Composable () -> Unit
) {
    val darkTheme = when (config.mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val (lightSeed, darkSeed) = ThemeColors[config.seedColorKey] ?: ThemeColors["blue"]!!

    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && config.seedColorKey == "blue" -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> buildDarkScheme(darkSeed)
        else -> buildLightScheme(lightSeed)
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.surface.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = TwinBridgeTypography,
        content = content
    )
}

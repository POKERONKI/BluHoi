package com.bluhoi.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Пастельная лавандовая палитра-фолбэк для светлой темы (Android 11, без dynamic color). */
private val LightFallbackScheme: ColorScheme = lightColorScheme(
    primary = LavenderAccent,
    onPrimary = LavenderOnAccent,
    primaryContainer = LavenderAccentContainer,
    onPrimaryContainer = LavenderOnAccentContainer,
    inversePrimary = LavenderAccentContainer,
    secondary = LavenderSecondary,
    onSecondary = LavenderOnAccent,
    secondaryContainer = LavenderSecondaryContainer,
    onSecondaryContainer = LavenderOnSecondaryContainer,
    tertiary = LavenderTertiary,
    onTertiary = LavenderOnAccent,
    tertiaryContainer = LavenderTertiaryContainer,
    background = LavenderBackground,
    onBackground = LavenderOnSurface,
    surface = LavenderBackground,
    onSurface = LavenderOnSurface,
    surfaceVariant = LavenderSurfaceVariant,
    onSurfaceVariant = LavenderOnSurfaceVariant,
    surfaceBright = Color(0xFFFFF7FC),
    surfaceDim = Color(0xFFDED8E1),
    surfaceContainerLowest = LavenderCardLowest,
    surfaceContainerLow = LavenderCardLow,
    surfaceContainer = LavenderBackground,
    surfaceContainerHigh = LavenderCardHigh,
    surfaceContainerHighest = LavenderCard,
    inverseSurface = LavenderInverseSurface,
    inverseOnSurface = LavenderInverseOnSurface,
    outline = LavenderOutline,
    outlineVariant = LavenderOutlineVariant,
    scrim = LavenderScrim,
    error = LavenderError,
    onError = LavenderOnAccent,
    errorContainer = LavenderErrorContainer,
)

/** Глубокая контрастная тёмная палитра Pixel: графит с лавандовым акцентом. */
private val DarkFallbackScheme: ColorScheme = darkColorScheme(
    primary = DarkAccent,
    onPrimary = DarkOnAccent,
    primaryContainer = DarkAccentContainer,
    onPrimaryContainer = DarkOnAccentContainer,
    inversePrimary = DarkAccent,
    secondary = DarkSecondary,
    onSecondary = Color(0xFF1D1B20),
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = DarkTertiary,
    onTertiary = Color(0xFF3A243F),
    tertiaryContainer = DarkTertiaryContainer,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkBackground,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceBright = Color(0xFF3A3641),
    surfaceDim = Color(0xFF141218),
    surfaceContainerLowest = DarkCardLowest,
    surfaceContainerLow = DarkCardLow,
    surfaceContainer = DarkBackground,
    surfaceContainerHigh = DarkCardHigh,
    surfaceContainerHighest = DarkCardLow,
    inverseSurface = DarkInverseSurface,
    inverseOnSurface = DarkInverseOnSurface,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    scrim = DarkScrim,
    error = DarkError,
    onError = Color(0xFF3B0907),
    errorContainer = DarkErrorContainer,
    onErrorContainer = Color(0xFFF9DEDC),
)

@Composable
fun BluHoiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    // Material 3 Expressive: на Android 12+ берём системную dynamic-палитру Wallpaper,
    // на Android 11 и при отключённом dynamic color — фирменные палитры BluHoi.
    val context = LocalContext.current
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val scheme: ColorScheme = when {
        supportsDynamic && darkTheme -> runCatching { dynamicDarkColorScheme(context) }
            .getOrElse { DarkFallbackScheme }
        supportsDynamic -> runCatching { dynamicLightColorScheme(context) }
            .getOrElse { LightFallbackScheme }
        darkTheme -> DarkFallbackScheme
        else -> LightFallbackScheme
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = BluHoiTypography,
        content = content,
    )
}

/** Возвращает палитру, которую сейчас применит BluHoiTheme (нужна для статус-бара). */
@Composable
fun currentColorScheme(darkTheme: Boolean): ColorScheme {
    val context = LocalContext.current
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    return when {
        supportsDynamic && darkTheme -> runCatching { dynamicDarkColorScheme(context) }
            .getOrElse { DarkFallbackScheme }
        supportsDynamic -> runCatching { dynamicLightColorScheme(context) }
            .getOrElse { LightFallbackScheme }
        darkTheme -> DarkFallbackScheme
        else -> LightFallbackScheme
    }
}

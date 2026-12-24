package `in`.pranavakshit.easyssh.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import `in`.pranavakshit.easyssh.data.ThemeMode

data class EasySSHExtraColors(
    val isDark: Boolean,
    val bgElevated: Color,
    val border: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val purple: Color,
    val ansiPalette: List<Color>,
    val terminalBg: Color,
    val terminalFg: Color,
)

private val DarkExtra = EasySSHExtraColors(
    isDark = true,
    bgElevated = DarkBgElevated,
    border = DarkBorder,
    success = DarkSuccess,
    warning = DarkWarning,
    danger = DarkDanger,
    purple = DarkPurple,
    ansiPalette = AnsiDarkPalette,
    terminalBg = DarkBgCanvas,
    terminalFg = DarkTextPrimary,
)

private val LightExtra = EasySSHExtraColors(
    isDark = false,
    bgElevated = LightBgElevated,
    border = LightBorder,
    success = LightSuccess,
    warning = LightWarning,
    danger = LightDanger,
    purple = LightPurple,
    ansiPalette = AnsiLightPalette,
    terminalBg = LightBgCanvas,
    terminalFg = LightTextPrimary,
)

val LocalEasySSHColors = staticCompositionLocalOf { DarkExtra }

private val EasyDarkScheme = darkColorScheme(
    primary = DarkAccent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1A3152),
    onPrimaryContainer = Color(0xFF79C0FF),
    secondary = DarkPurple,
    background = DarkBgCanvas,
    onBackground = DarkTextPrimary,
    surface = DarkBgSubtle,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkBgElevated,
    onSurfaceVariant = DarkTextSecondary,
    outline = DarkBorder,
    error = DarkDanger,
    onError = Color.White,
)

private val EasyLightScheme = lightColorScheme(
    primary = LightAccent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDF4FF),
    onPrimaryContainer = Color(0xFF0550AE),
    secondary = LightPurple,
    background = LightBgCanvas,
    onBackground = LightTextPrimary,
    surface = LightBgSubtle,
    onSurface = LightTextPrimary,
    surfaceVariant = LightBgElevated,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    error = LightDanger,
    onError = Color.White,
)

@Composable
fun EasySSHTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = if (dark) EasyDarkScheme else EasyLightScheme
    val extra = if (dark) DarkExtra else LightExtra
    CompositionLocalProvider(LocalEasySSHColors provides extra) {
        MaterialTheme(
            colorScheme = scheme,
            typography = EasySSHTypography,
            content = content,
        )
    }
}

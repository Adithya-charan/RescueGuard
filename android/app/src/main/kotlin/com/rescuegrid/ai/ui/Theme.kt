package com.rescuegrid.ai.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** Spacing on a 4/8 dp rhythm. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

/** Emergency red is the same in both themes: white on it stays readable. */
val EmergencyRed = Color(0xFFD92D20)
val AmberFill = Color(0xFFF79009)
val GreenFill = Color(0xFF039855)

/**
 * Status colours for text and tinted containers. The bright spec colours are for fills; these text
 * variants keep enough contrast on both surfaces. Colour is always paired with words or an icon.
 */
data class StatusColors(
    val danger: Color,
    val warning: Color,
    val safe: Color,
    val info: Color,
    val muted: Color,
    val dangerContainer: Color,
    val warningContainer: Color,
    val safeContainer: Color,
    val infoContainer: Color,
    val neutralContainer: Color,
)

private val LightStatus = StatusColors(
    danger = Color(0xFFB42318), warning = Color(0xFFB54708), safe = Color(0xFF027A48),
    info = Color(0xFF175CD3), muted = Color(0xFF667085),
    dangerContainer = Color(0xFFFEF3F2), warningContainer = Color(0xFFFFFAEB), safeContainer = Color(0xFFECFDF3),
    infoContainer = Color(0xFFEFF4FF), neutralContainer = Color(0xFFF2F4F7),
)

private val DarkStatus = StatusColors(
    danger = Color(0xFFFDA29B), warning = Color(0xFFFEC84B), safe = Color(0xFF6CE9A6),
    info = Color(0xFF93C5FD), muted = Color(0xFFA3ADBD),
    dangerContainer = Color(0xFF2E1917), warningContainer = Color(0xFF2B2213), safeContainer = Color(0xFF12281D),
    infoContainer = Color(0xFF132640), neutralContainer = Color(0xFF1C2735),
)

val LocalStatus = staticCompositionLocalOf { LightStatus }

private val LightScheme = lightColorScheme(
    primary = Color(0xFF175CD3), onPrimary = Color.White,
    primaryContainer = Color(0xFFE0EAFF), onPrimaryContainer = Color(0xFF00359E),
    secondary = Color(0xFF344054), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0EAFF), onSecondaryContainer = Color(0xFF101828),
    tertiary = GreenFill,
    background = Color(0xFFF5F7FA), onBackground = Color(0xFF101828),
    surface = Color.White, onSurface = Color(0xFF101828),
    surfaceVariant = Color(0xFFF2F4F7), onSurfaceVariant = Color(0xFF667085),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFF2F4F7),
    outline = Color(0xFFD0D5DD), outlineVariant = Color(0xFFEAECF0),
    error = Color(0xFFD92D20), onError = Color.White,
    errorContainer = Color(0xFFFEF3F2), onErrorContainer = Color(0xFF912018),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF60A5FA), onPrimary = Color(0xFF0B1018),
    primaryContainer = Color(0xFF1C3A63), onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = Color(0xFFD0D5DD), onSecondary = Color(0xFF0B1018),
    secondaryContainer = Color(0xFF24375A), onSecondaryContainer = Color(0xFFF8FAFC),
    tertiary = Color(0xFF6CE9A6),
    background = Color(0xFF0B1018), onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF141C28), onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF1C2735), onSurfaceVariant = Color(0xFFA3ADBD),
    surfaceContainerLowest = Color(0xFF0B1018), surfaceContainerLow = Color(0xFF141C28),
    surfaceContainer = Color(0xFF141C28), surfaceContainerHigh = Color(0xFF1C2735),
    surfaceContainerHighest = Color(0xFF1C2735),
    outline = Color(0xFF344054), outlineVariant = Color(0xFF243041),
    error = Color(0xFFF97066), onError = Color(0xFF0B1018),
    errorContainer = Color(0xFF2E1917), onErrorContainer = Color(0xFFFDA29B),
)

/** Generous line heights so Telugu and Devanagari marks are never clipped. */
private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

private val Type = Typography(
    displaySmall = style(32, 42, FontWeight.Bold),
    headlineLarge = style(28, 38, FontWeight.Bold),
    headlineMedium = style(24, 34, FontWeight.Bold),
    headlineSmall = style(22, 32, FontWeight.Bold),
    titleLarge = style(19, 28, FontWeight.SemiBold),
    titleMedium = style(17, 26, FontWeight.SemiBold),
    titleSmall = style(15, 22, FontWeight.SemiBold),
    bodyLarge = style(16, 26),
    bodyMedium = style(14, 22),
    bodySmall = style(13, 20),
    labelLarge = style(15, 22, FontWeight.SemiBold),
    labelMedium = style(13, 18, FontWeight.Medium),
    labelSmall = style(11, 16, FontWeight.Medium),
)

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** [appearance] is "system", "light" or "dark". */
@Composable
fun RescueTheme(appearance: String = "system", content: @Composable () -> Unit) {
    val dark = when (appearance) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val view = LocalView.current
    SideEffect {
        // The app may be set to a different theme than the phone, so bar icons follow the app.
        (view.context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalStatus provides if (dark) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = Type,
            shapes = Corners,
            content = content,
        )
    }
}

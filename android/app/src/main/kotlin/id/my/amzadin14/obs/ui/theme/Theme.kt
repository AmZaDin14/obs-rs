package id.my.amzadin14.obs.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * Fixed high-contrast semantic broadcast colors (>= 4.5:1 contrast in both light and dark themes).
 */
@Immutable
data class BroadcastColors(
    val programRed: Color = Color(0xFFB71C1C),
    val onProgramRed: Color = Color(0xFFFFFFFF),
    val previewGreen: Color = Color(0xFF1B5E20),
    val onPreviewGreen: Color = Color(0xFFFFFFFF),
    val warningAmber: Color = Color(0xFFFFB300),
    val onWarningAmber: Color = Color(0xFF1C1B1F),
    val connectedGreen: Color = Color(0xFF1B5E20),
    val onConnectedGreen: Color = Color(0xFFFFFFFF),
)

val LocalBroadcastColors = staticCompositionLocalOf { BroadcastColors() }

private val FallbackDarkColorScheme = darkColorScheme(
    primary = Color(0xFF90CAF9),
    onPrimary = Color(0xFF003258),
    surface = Color(0xFF121316),
    onSurface = Color(0xFFE3E2E6),
)

private val FallbackLightColorScheme = lightColorScheme(
    primary = Color(0xFF0061A4),
    onPrimary = Color(0xFFFFFFFF),
    surface = Color(0xFFFDFBFF),
    onSurface = Color(0xFF1A1C1E),
)

@Composable
fun ObsControlTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> FallbackDarkColorScheme
        else -> FallbackLightColorScheme
    }

    CompositionLocalProvider(LocalBroadcastColors provides BroadcastColors()) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}

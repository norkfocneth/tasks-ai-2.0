package dev.taskai

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

val Night = compositionLocalOf { false }
val ink: Color @Composable get() = if (Night.current) Color(0xFFF2F4FA) else Color(0xFF1A1D2B)
val cyan: Color @Composable get() = if (Night.current) Color(0xFF7BE4EC) else Color(0xFF07707C)
val rose: Color @Composable get() = if (Night.current) Color(0xFFF2AACB) else Color(0xFFA63467)
val panel: Color @Composable get() = if (Night.current) Color(0xFF1A1D2B) else Color(0xFFFCFDFF)
val edge: Color @Composable get() = if (Night.current) Color(0xFF474E6B) else Color(0xFFDCE6F4)
val cream = Color(0xFFF7FAFF)

private val face = FontFamily(
    Font(R.font.manrope_regular),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_bold, FontWeight.Bold),
)

private val type = Typography().run {
    copy(
        bodyLarge = bodyLarge.copy(fontFamily = face),
        bodyMedium = bodyMedium.copy(fontFamily = face),
        titleLarge = titleLarge.copy(fontFamily = face),
        titleMedium = titleMedium.copy(fontFamily = face),
        headlineSmall = headlineSmall.copy(fontFamily = face),
        labelLarge = labelLarge.copy(fontFamily = face),
        labelMedium = labelMedium.copy(fontFamily = face),
    )
}

@Composable
fun OrbTheme(night: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(Night provides night) {
        val colors = if (night) {
            darkColorScheme(
                primary = cyan,
                secondary = rose,
                onSurface = ink,
                surface = Color(0xFF131622),
                background = Color(0xFF070A14),
            )
        } else {
            lightColorScheme(
                primary = cyan,
                secondary = rose,
                onSurface = ink,
                surface = cream,
                background = Color(0xFFF3F8FE),
            )
        }
        MaterialTheme(colorScheme = colors, typography = type) {
            CompositionLocalProvider(LocalContentColor provides ink) {
                ProvideTextStyle(type.bodyLarge, content)
            }
        }
    }
}

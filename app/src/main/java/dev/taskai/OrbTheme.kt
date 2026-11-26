package dev.taskai

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

val Night = compositionLocalOf { false }
val ink: Color @Composable get() = if (Night.current) Color(0xFFF0EDF1) else Color(0xFF221F29)
val cyan: Color @Composable get() = if (Night.current) Color(0xFF86E1E5) else Color(0xFF086D77)
val rose: Color @Composable get() = if (Night.current) Color(0xFFF2B1CC) else Color(0xFFA13869)
val panel: Color @Composable get() = if (Night.current) Color(0xFF222128) else Color.White
val edge: Color @Composable get() = if (Night.current) Color(0xFF494550) else Color.White
val cream = Color(0xFFFFF7F0)
private val face = FontFamily(Font(R.font.manrope_regular), Font(R.font.manrope_medium,FontWeight.Medium),Font(R.font.manrope_bold,FontWeight.Bold))
private val type = Typography().run {
    copy(bodyLarge=bodyLarge.copy(fontFamily=face),bodyMedium=bodyMedium.copy(fontFamily=face),
        titleLarge=titleLarge.copy(fontFamily=face),titleMedium=titleMedium.copy(fontFamily=face),
        headlineSmall=headlineSmall.copy(fontFamily=face),labelLarge=labelLarge.copy(fontFamily=face),labelMedium=labelMedium.copy(fontFamily=face))
}

@Composable fun OrbTheme(night:Boolean, content:@Composable ()->Unit) {
    CompositionLocalProvider(Night provides night) {
        val colors=if(night) darkColorScheme(primary=cyan,secondary=rose,onSurface=ink,surface=Color(0xFF17151B),background=Color(0xFF09090C))
            else lightColorScheme(primary=cyan,secondary=rose,onSurface=ink,surface=cream)
        MaterialTheme(colorScheme=colors,typography=type) {
            CompositionLocalProvider(LocalContentColor provides ink) { ProvideTextStyle(type.bodyLarge,content) }
        }
    }
}


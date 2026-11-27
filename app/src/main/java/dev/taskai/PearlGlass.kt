package dev.taskai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

// The center bows upward while the ends wrap back into a continuous glass rim.
internal val SweptGlassShape = GenericShape { size, _ ->
    val width = size.width
    val height = size.height
    val end = minOf(height * .66f, width * .23f)
    moveTo(end, height * .15f)
    cubicTo(width * .34f, 0f, width * .66f, 0f, width - end, height * .15f)
    cubicTo(width - end * .28f, height * .18f, width, height * .35f, width, height * .57f)
    cubicTo(width, height * .81f, width - end * .30f, height * .99f, width - end, height * .95f)
    cubicTo(width * .65f, height * .87f, width * .35f, height * .87f, end, height * .95f)
    cubicTo(end * .30f, height * .99f, 0f, height * .81f, 0f, height * .57f)
    cubicTo(0f, height * .35f, end * .28f, height * .18f, end, height * .15f)
    close()
}

@Composable
fun Modifier.pearlGlass(shape: Shape, selected: Boolean = false): Modifier {
    val dark = Night.current
    val stops = if (dark) listOf(Color(0xE0252734), Color(0xAE1B1C25))
        else if (selected) listOf(Color(0xFAFFFFFF), Color(0xC2E4FAF8))
        else listOf(Color(0xE6FFFFFF), Color(0x9EF4F8FF), Color(0xD2FFF9F4))
    val rim = if (dark) listOf(Color(0x887C839E), Color(0x3D403C47), Color(0x526EAAB6))
        else listOf(Color.White, Color(0x90B9D2DF), Color(0xF5FFFFFF))
    return clip(shape).background(Brush.linearGradient(stops))
        .border(1.dp, Brush.linearGradient(rim), shape)
}

@Composable
fun PearlAtmosphere(quiet: Boolean) {
    Box(Modifier.fillMaxSize().drawWithCache {
        val w = size.width
        val h = size.height
        val strength = if (quiet) .56f else 1f
        fun bloom(color: Color, x: Float, y: Float, radius: Float) =
            Brush.radialGradient(listOf(color.copy(alpha = strength), color.copy(alpha = 0f)),
                Offset(w*x, h*y), (w*radius).coerceAtLeast(1f))
        val base = Brush.verticalGradient(listOf(Color(0xFFF7FAFC), Color(0xFFE7EFF5), Color(0xFFE8E6E9)))
        val blue = bloom(Color(0xFFB2C9F3), .15f, .47f, 1.04f)
        val lavender = bloom(Color(0xFFB8BDF0), 1f, .56f, 1.02f)
        val apricot = bloom(Color(0xFFFFD5BF), .80f, .37f, .78f)
        val ice = bloom(Color(0xFFDAF7F2), .49f, .22f, .68f)
        onDrawBehind {
            drawRect(base)
            drawRect(blue)
            drawRect(lavender)
            drawRect(apricot)
            drawRect(ice)
        }
    })
}

@Composable
fun GlassDock(page: String, select: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
            .pearlGlass(SweptGlassShape).selectableGroup()
            .padding(start = 9.dp, end = 9.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf("Home" to Icons.Outlined.Home, "Chat" to Icons.Outlined.ChatBubbleOutline,
            "Memory" to Icons.Outlined.Layers, "Settings" to Icons.Outlined.Settings,
            "Island" to Icons.Outlined.Mic)
            .forEach { (name, icon) ->
                val active = page == name
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp)
                        .then(if (active) Modifier.pearlGlass(CircleShape, selected = true) else Modifier.clip(CircleShape))
                        .selectable(active, role = Role.Tab) { select(name) }.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, null, tint = if (active) cyan else ink.copy(.78f), modifier = Modifier.size(20.dp))
                    Text(name, style = MaterialTheme.typography.labelSmall, color = ink.copy(.86f))
                }
            }
    }
}

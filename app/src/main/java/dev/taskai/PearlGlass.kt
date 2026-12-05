package dev.taskai

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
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
    val stops = when {
        dark && selected -> listOf(
            Color(0xFF23283D).copy(alpha = 0.80f),
            Color(0xFF182235).copy(alpha = 0.64f),
            Color(0xFF211C32).copy(alpha = 0.56f),
        )
        dark -> listOf(
            Color(0xFF1B1F30).copy(alpha = 0.74f),
            Color(0xFF151826).copy(alpha = 0.58f),
            Color(0xFF1A1828).copy(alpha = 0.46f),
        )
        selected -> listOf(
            Color.White.copy(alpha = 0.90f),
            Color(0xFFEAF9FC).copy(alpha = 0.76f),
            Color(0xFFF6F1FF).copy(alpha = 0.68f),
        )
        else -> listOf(
            Color.White.copy(alpha = 0.84f),
            Color(0xFFF2F7FF).copy(alpha = 0.64f),
            Color(0xFFFAF6FC).copy(alpha = 0.54f),
        )
    }
    val rim = if (dark) {
        listOf(
            Color(0xFF93DDF0).copy(alpha = if (selected) 0.52f else 0.34f),
            Color(0xFF565E7D).copy(alpha = 0.24f),
            Color(0xFFF2AACB).copy(alpha = 0.28f),
        )
    } else {
        listOf(
            Color.White.copy(alpha = 0.96f),
            Color(0xFF90D5E8).copy(alpha = if (selected) 0.58f else 0.38f),
            Color.White.copy(alpha = 0.88f),
        )
    }
    val topSheen = if (dark) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.42f)
    val glowColor = if (dark) Color(0xFF040712) else Color(0xFF8AB4DC)
    return shadow(
        elevation = if (selected) 8.dp else 4.dp,
        shape = shape,
        ambientColor = glowColor.copy(alpha = if (dark) 0.36f else 0.18f),
        spotColor = glowColor.copy(alpha = if (dark) 0.40f else 0.22f),
    )
        .clip(shape)
        .background(Brush.linearGradient(stops))
        .drawBehind {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(topSheen, Color.Transparent),
                    startY = 0f,
                    endY = size.height * 0.42f,
                )
            )
        }
        .border(1.dp, Brush.linearGradient(rim), shape)
}

@Composable
internal fun Modifier.pressSpring(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.972f else 1f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 540f),
        label = "Press spring",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            enabled = enabled,
            interactionSource = interaction,
            indication = LocalIndication.current,
            onClick = onClick,
        )
}

@Composable
fun GlassDock(page: String, select: (String) -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 680.dp)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .pearlGlass(SweptGlassShape)
                .selectableGroup()
                .padding(start = 9.dp, end = 9.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(
                "Home" to Icons.Outlined.Home,
                "Chat" to Icons.Outlined.ChatBubbleOutline,
                "Memory" to Icons.Outlined.Layers,
                "Settings" to Icons.Outlined.Settings,
                "Island" to Icons.Outlined.Mic,
            ).forEach { (name, icon) ->
                val active = page == name
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val scale by animateFloatAsState(
                    targetValue = when {
                        pressed -> 0.93f
                        active -> 1.02f
                        else -> 1f
                    },
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 560f),
                    label = "Tab spring",
                )
                val iconTint by animateColorAsState(
                    targetValue = if (active) cyan else ink.copy(.78f),
                    animationSpec = tween(180),
                    label = "Tab tint",
                )
                Column(
                    Modifier.weight(1f)
                        .heightIn(min = 48.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .then(
                            if (active) Modifier.pearlGlass(CircleShape, selected = true)
                            else Modifier.clip(CircleShape)
                        )
                        .selectable(
                            selected = active,
                            interactionSource = interaction,
                            indication = LocalIndication.current,
                            role = Role.Tab,
                        ) { select(name) }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, null, tint = iconTint, modifier = Modifier.size(20.dp))
                    Text(
                        name,
                        style = MaterialTheme.typography.labelSmall,
                        color = ink.copy(if (active) .98f else .84f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

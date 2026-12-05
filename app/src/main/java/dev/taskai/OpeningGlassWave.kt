package dev.taskai

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/** A translucent aurora-glass wave sweep on cold launch; the screen remains interactive underneath. */
@Composable
fun OpeningGlassWave() {
    val progress = remember { Animatable(1f) }
    val cyanTint = cyan
    val roseTint = rose
    LaunchedEffect(Unit) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            progress.snapTo(0f)
            delay(40)
            progress.animateTo(1f, tween(920, easing = FastOutSlowInEasing))
        }
    }
    val p = progress.value
    if (p >= 1f) return

    Canvas(Modifier.fillMaxSize()) {
        val width = size.width
        val height = size.height
        val phase = p * PI.toFloat() * 1.45f
        val amplitude = height * 0.020f * (1f - p * 0.40f)
        val crest = height * (1f - p)
        val fade = (1f - ((p - 0.72f) / 0.28f).coerceIn(0f, 1f)).coerceIn(0f, 1f)

        val edge = Path().apply {
            moveTo(0f, crest + sin(phase) * amplitude)
            cubicTo(
                width * 0.24f, crest + sin(phase + 0.9f) * amplitude,
                width * 0.34f, crest + sin(phase + 1.7f) * amplitude,
                width * 0.54f, crest + sin(phase + 2.4f) * amplitude,
            )
            cubicTo(
                width * 0.74f, crest + sin(phase + 3.0f) * amplitude,
                width * 0.86f, crest + sin(phase + 3.8f) * amplitude,
                width, crest + sin(phase + 4.5f) * amplitude,
            )
        }
        val veil = Path().apply {
            addPath(edge)
            lineTo(width, height)
            lineTo(0f, height)
            close()
        }
        drawPath(
            veil,
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.09f * fade),
                    cyanTint.copy(alpha = 0.085f * fade),
                    Color(0xFF8B5CF6).copy(alpha = 0.055f * fade),
                    roseTint.copy(alpha = 0.050f * fade),
                ),
                startY = (crest - 64.dp.toPx()).coerceAtLeast(0f),
                endY = height,
            ),
        )
        drawPath(
            edge,
            brush = Brush.horizontalGradient(
                listOf(
                    cyanTint.copy(alpha = 0.24f * fade),
                    Color(0xFF8B5CF6).copy(alpha = 0.22f * fade),
                    roseTint.copy(alpha = 0.22f * fade),
                )
            ),
            style = Stroke(width = 11.dp.toPx()),
        )
        drawPath(
            edge,
            color = Color.White.copy(alpha = 0.72f * fade),
            style = Stroke(width = 1.5.dp.toPx()),
        )
        repeat(4) { index ->
            val x = width * (0.16f + index * 0.23f)
            val y = crest + sin(phase + index * 1.4f) * amplitude
            drawCircle(
                color = Color.White.copy(alpha = 0.48f * fade),
                radius = 2.0.dp.toPx(),
                center = Offset(x, y),
            )
        }
    }
}

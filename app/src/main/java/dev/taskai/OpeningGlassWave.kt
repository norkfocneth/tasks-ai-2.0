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

/** A short translucent glass-water sweep on cold launch; the screen remains usable underneath it. */
@Composable
fun OpeningGlassWave() {
    val progress = remember { Animatable(1f) }
    val cyanTint = cyan
    val roseTint = rose
    LaunchedEffect(Unit) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            progress.snapTo(0f)
            delay(50)
            progress.animateTo(1f, tween(980, easing = FastOutSlowInEasing))
        }
    }
    val p = progress.value
    if (p >= 1f) return

    Canvas(Modifier.fillMaxSize()) {
        val width = size.width
        val height = size.height
        val phase = p * PI.toFloat() * 1.4f
        val amplitude = height * 0.018f * (1f - p * 0.42f)
        val crest = height * (1f - p)
        val fade = (1f - ((p - 0.76f) / 0.24f).coerceIn(0f, 1f)).coerceIn(0f, 1f)

        val edge = Path().apply {
            moveTo(0f, crest + sin(phase) * amplitude)
            cubicTo(
                width * 0.22f, crest + sin(phase + 0.9f) * amplitude,
                width * 0.31f, crest + sin(phase + 1.7f) * amplitude,
                width * 0.52f, crest + sin(phase + 2.4f) * amplitude,
            )
            cubicTo(
                width * 0.72f, crest + sin(phase + 3.0f) * amplitude,
                width * 0.84f, crest + sin(phase + 3.8f) * amplitude,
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
                    Color.White.copy(alpha = 0.08f * fade),
                    cyanTint.copy(alpha = 0.075f * fade),
                    roseTint.copy(alpha = 0.055f * fade),
                ),
                startY = (crest - 60.dp.toPx()).coerceAtLeast(0f),
                endY = height,
            ),
        )
        drawPath(
            edge,
            color = cyanTint.copy(alpha = 0.20f * fade),
            style = Stroke(width = 10.dp.toPx()),
        )
        drawPath(
            edge,
            color = Color.White.copy(alpha = 0.68f * fade),
            style = Stroke(width = 1.4.dp.toPx()),
        )
        // Tiny glints ride the crest to suggest reflected light through glass.
        repeat(3) { index ->
            val x = width * (0.22f + index * 0.27f)
            val y = crest + sin(phase + index * 1.5f) * amplitude
            drawCircle(
                color = Color.White.copy(alpha = 0.45f * fade),
                radius = 2.1.dp.toPx(),
                center = Offset(x, y),
            )
        }
    }
}

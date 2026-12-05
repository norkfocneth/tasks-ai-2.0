package dev.taskai

import android.animation.ValueAnimator
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal val EaseOutExpo = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

/**
 * Native GPU Compose Moving Aurora mesh background rendered behind every Task AI screen
 * with zero WebView overhead. Multi-layered OKLCH-inspired radial blooms and dual drifting
 * Bezier aurora ribbons animate smoothly while resumed and soften gracefully when [quiet] = true.
 */
@Composable
fun AuroraHomeBackground(quiet: Boolean = false) {
    val night = Night.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val animatorsEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val shouldAnimate = animatorsEnabled && isResumed
    val phaseState: State<Float> = if (shouldAnimate) {
        rememberInfiniteTransition(label = "Moving Aurora").animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 26_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "Aurora phase",
        )
    } else {
        remember { mutableFloatStateOf(0.85f) }
    }

    val baseColor = if (night) Color(0xFF070A14) else Color(0xFFF3F8FE)

    Box(Modifier.fillMaxSize().clipToBounds().background(baseColor)) {
        AuroraCanvasMesh(
            night = night,
            quiet = quiet,
            phaseState = phaseState,
        )
    }
}

@Composable
private fun AuroraCanvasMesh(
    night: Boolean,
    quiet: Boolean,
    phaseState: State<Float>,
) {
    Canvas(Modifier.fillMaxSize().clipToBounds()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val t = phaseState.value
        val strength = if (quiet) 0.62f else 1f

        val baseBrush = if (night) {
            Brush.verticalGradient(
                listOf(Color(0xFF060913), Color(0xFF0B1020), Color(0xFF080B14))
            )
        } else {
            Brush.verticalGradient(
                listOf(Color(0xFFF8FBFF), Color(0xFFEDF4FD), Color(0xFFF6F1FA))
            )
        }
        drawRect(baseBrush)

        val driftX1 = sin(t) * w * 0.10f
        val driftY1 = cos(t * 2f) * h * 0.032f
        val driftX2 = cos(t) * w * 0.09f
        val driftY2 = sin(t * 2f) * h * 0.028f
        val shimmer = 0.92f + 0.08f * sin(t)

        // Bloom 1: Electric Blue
        drawRect(
            Brush.radialGradient(
                colors = listOf(
                    (if (night) Color(0xFF38BDF8) else Color(0xFF4285F4))
                        .copy(alpha = (if (night) 0.24f else 0.28f) * strength * shimmer),
                    Color.Transparent,
                ),
                center = Offset(w * 0.26f + driftX1, h * 0.19f + driftY1),
                radius = maxOf(w, h) * 0.56f,
            )
        )

        // Bloom 2: Luminous Violet
        drawRect(
            Brush.radialGradient(
                colors = listOf(
                    (if (night) Color(0xFF8B5CF6) else Color(0xFF9F7AEA))
                        .copy(alpha = (if (night) 0.22f else 0.24f) * strength),
                    Color.Transparent,
                ),
                center = Offset(w * 0.60f - driftX2 * 0.65f, h * 0.16f - driftY1 * 0.7f),
                radius = maxOf(w, h) * 0.52f,
            )
        )

        // Bloom 3: Aurora Rose
        drawRect(
            Brush.radialGradient(
                colors = listOf(
                    (if (night) Color(0xFFEC799A) else Color(0xFFF48FB1))
                        .copy(alpha = (if (night) 0.18f else 0.24f) * strength),
                    Color.Transparent,
                ),
                center = Offset(w * 0.84f - driftX1 * 0.75f, h * 0.30f + driftY2),
                radius = maxOf(w, h) * 0.48f,
            )
        )

        // Bloom 4: Fresh Cyan / Teal undertone
        drawRect(
            Brush.radialGradient(
                colors = listOf(
                    (if (night) Color(0xFF2DD4BF) else Color(0xFF4FD1E8))
                        .copy(alpha = (if (night) 0.16f else 0.22f) * strength * (1.88f - shimmer)),
                    Color.Transparent,
                ),
                center = Offset(w * 0.20f + driftX2 * 0.7f, h * 0.44f - driftY2),
                radius = maxOf(w, h) * 0.46f,
            )
        )

        // Primary drifting Bezier aurora ribbon (all harmonics are integers for a seamless loop)
        val crestY1 = h * 0.25f + sin(t) * h * 0.018f
        val ribbon1 = Path().apply {
            moveTo(-w * 0.05f, crestY1 + sin(t) * h * 0.016f)
            cubicTo(
                w * 0.28f, crestY1 - h * 0.055f + cos(t * 2f) * h * 0.016f,
                w * 0.66f, crestY1 + h * 0.048f + sin(t * 2f) * h * 0.016f,
                w * 1.05f, crestY1 - h * 0.020f + cos(t) * h * 0.012f,
            )
            lineTo(w * 1.05f, h * 0.58f)
            lineTo(-w * 0.05f, h * 0.58f)
            close()
        }
        drawPath(
            path = ribbon1,
            brush = Brush.verticalGradient(
                colors = listOf(
                    (if (night) Color(0xFF4FD1E8) else Color(0xFF67E8F9))
                        .copy(alpha = (if (night) 0.16f else 0.22f) * strength),
                    (if (night) Color(0xFF8B5CF6) else Color(0xFFA78BFA))
                        .copy(alpha = (if (night) 0.07f else 0.09f) * strength),
                    Color.Transparent,
                ),
                startY = crestY1 - h * 0.07f,
                endY = h * 0.58f,
            ),
        )

        // Secondary delicate specular ribbon crest
        val crestY2 = h * 0.34f + cos(t) * h * 0.016f
        val crestStroke = Path().apply {
            moveTo(-w * 0.05f, crestY2)
            cubicTo(
                w * 0.34f, crestY2 + h * 0.042f + sin(t * 2f) * h * 0.014f,
                w * 0.72f, crestY2 - h * 0.048f + cos(t * 3f) * h * 0.014f,
                w * 1.05f, crestY2 + h * 0.015f,
            )
        }
        val ribbon2 = Path().apply {
            addPath(crestStroke)
            lineTo(w * 1.05f, h * 0.66f)
            lineTo(-w * 0.05f, h * 0.66f)
            close()
        }
        drawPath(
            path = ribbon2,
            brush = Brush.verticalGradient(
                colors = listOf(
                    (if (night) Color(0xFFEC799A) else Color(0xFFF48FB1))
                        .copy(alpha = (if (night) 0.11f else 0.16f) * strength),
                    Color.Transparent,
                ),
                startY = crestY2 - h * 0.05f,
                endY = h * 0.66f,
            ),
        )
        drawPath(
            path = crestStroke,
            brush = Brush.horizontalGradient(
                listOf(
                    Color.Transparent,
                    (if (night) Color(0xFF7BE4EC) else Color.White)
                        .copy(alpha = (if (night) 0.24f else 0.52f) * strength),
                    (if (night) Color(0xFFF2AACB) else Color(0xFFE0F2FE))
                        .copy(alpha = (if (night) 0.18f else 0.42f) * strength),
                    Color.Transparent,
                )
            ),
            style = Stroke(width = 1.5.dp.toPx()),
        )
    }
}

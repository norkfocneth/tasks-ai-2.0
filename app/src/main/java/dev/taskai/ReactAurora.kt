package dev.taskai

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import android.animation.ValueAnimator
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource

/** Lightweight native aurora wallpaper. The former WebView/WebGL host cost a second rendering stack. */
@Composable
fun AuroraHomeBackground() {
    val night = Night.current
    val motion = if (ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "Aurora drift").animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(22_000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "Aurora position",
        )
    } else null
    val drift = motion?.value ?: 0f
    Box(Modifier.fillMaxSize().clipToBounds().background(if (night) Color(0xFF101116) else cream)) {
        Image(
            painter = painterResource(if (night) R.drawable.aurora_night else R.drawable.aurora_day),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                // A very small layer translation keeps the aurora alive without a shader/WebView loop.
                scaleX = 1.035f
                scaleY = 1.035f
                translationX = drift * size.width * 0.012f
                translationY = drift * size.height * 0.004f
            },
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (night) 0.02f else 0.12f),
                        Color.Transparent,
                        (if (night) Color(0xFF101116) else cream).copy(alpha = 0.10f),
                    )
                )
            )
        )
    }
}

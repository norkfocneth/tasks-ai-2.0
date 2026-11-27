package dev.taskai

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.Animatable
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val EaseOutExpo = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

/**
 * Gemini-style React WebGL2 Aurora rendered in a hardened offline transparent WebView
 * behind Home controls, with an instant native gradient/canvas Aurora layer underneath
 * for zero cold-start flicker and WebGL2-less fallback.
 */
@Composable
fun AuroraHomeBackground() {
    val night = Night.current
    val motionEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    val baseColor = if (night) Color(0xFF090B12) else Color(0xFFF6F9FC)

    val phaseState: State<Float> = if (motionEnabled) {
        rememberInfiniteTransition(label = "Aurora fallback phase").animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 32_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "Aurora fallback cycle",
        )
    } else {
        remember { mutableFloatStateOf(0.85f) }
    }

    var webReady by remember { mutableStateOf(false) }
    val webAlpha = remember { Animatable(0f) }
    LaunchedEffect(webReady) {
        if (webReady) {
            webAlpha.animateTo(1f, tween(durationMillis = 280, easing = EaseOutExpo))
        }
    }

    Box(Modifier.fillMaxSize().clipToBounds().background(baseColor)) {
        // Native base + Gemini aurora fallback underneath while WebGL2 warms up or on devices without WebGL2
        AuroraCanvasFallback(night = night, phaseState = phaseState, baseColor = baseColor)
        ReactGeminiAuroraWebView(
            night = night,
            motionEnabled = motionEnabled,
            alpha = webAlpha.value,
            onReady = { webReady = true },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ReactGeminiAuroraWebView(
    night: Boolean,
    motionEnabled: Boolean,
    alpha: Float,
    onReady: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val webView = remember(context) {
        runCatching {
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(AndroidColor.TRANSPARENT)
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                setOnTouchListener { _, _ -> false }
                overScrollMode = View.OVER_SCROLL_NEVER
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                }
            }
        }.getOrNull()
    } ?: return

    var pageLoaded by remember(webView) { mutableStateOf(false) }
    var isResumed by remember(webView) { mutableStateOf(true) }

    DisposableEffect(webView) {
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageLoaded = true
                onReady()
            }
        }
        val nightFlag = if (night) 1 else 0
        val stillFlag = if (motionEnabled) 0 else 1
        webView.loadUrl("file:///android_asset/aurora/home.html?night=$nightFlag&still=$stillFlag")
        onDispose {
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }

    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    isResumed = false
                    runCatching { webView.onPause() }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isResumed = true
                    runCatching { webView.onResume() }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(pageLoaded, night, motionEnabled, isResumed) {
        if (!pageLoaded) return@LaunchedEffect
        val still = !motionEnabled || !isResumed
        runCatching {
            webView.evaluateJavascript(
                "window.__setAuroraState&&window.__setAuroraState({night:$night,still:$still})",
                null,
            )
        }
    }

    AndroidView(
        factory = { webView },
        modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha },
    )
}

@Composable
private fun AuroraCanvasFallback(
    night: Boolean,
    phaseState: State<Float>,
    baseColor: Color,
) {
    Canvas(Modifier.fillMaxSize().clipToBounds().background(baseColor)) {
        val w = size.width
        val h = size.height
        val t = phaseState.value

        val bg = if (night) {
            Brush.verticalGradient(listOf(Color(0xFF080A12), Color(0xFF0D111E), Color(0xFF090B12)))
        } else {
            Brush.verticalGradient(listOf(Color(0xFFFAFCFE), Color(0xFFEEF4FB), Color(0xFFF6F2F6)))
        }
        drawRect(bg)

        val driftX = sin(t) * w * 0.08f
        val driftY = cos(t * 2f) * h * 0.024f
        drawRect(
            Brush.radialGradient(
                colors = listOf(
                    (if (night) Color(0xFF4285F4) else Color(0xFF60A5FA)).copy(alpha = if (night) 0.24f else 0.30f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.30f + driftX, h * 0.22f + driftY),
                radius = w * 0.85f,
            )
        )
        drawRect(
            Brush.radialGradient(
                colors = listOf(
                    (if (night) Color(0xFF8B5CF6) else Color(0xFFA78BFA)).copy(alpha = if (night) 0.20f else 0.24f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.58f - driftX * 0.5f, h * 0.17f),
                radius = w * 0.78f,
            )
        )
        drawRect(
            Brush.radialGradient(
                colors = listOf(
                    (if (night) Color(0xFFD96570) else Color(0xFFF48FB1)).copy(alpha = if (night) 0.18f else 0.26f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.82f - driftX * 0.7f, h * 0.30f - driftY),
                radius = w * 0.75f,
            )
        )

        val crestY = h * 0.26f + sin(t) * h * 0.014f
        val ribbon = Path().apply {
            moveTo(0f, crestY + sin(t) * h * 0.015f)
            cubicTo(
                w * 0.30f, crestY - h * 0.045f + cos(t * 2f) * h * 0.012f,
                w * 0.68f, crestY + h * 0.042f + sin(t) * h * 0.012f,
                w, crestY - h * 0.018f,
            )
            lineTo(w, h * 0.56f)
            lineTo(0f, h * 0.56f)
            close()
        }
        drawPath(
            path = ribbon,
            brush = Brush.verticalGradient(
                colors = listOf(
                    (if (night) Color(0xFF3CD3DC) else Color(0xFF67E8F9)).copy(alpha = if (night) 0.14f else 0.20f),
                    Color.Transparent,
                ),
                startY = crestY - h * 0.06f,
                endY = h * 0.56f,
            ),
        )
    }
}

package dev.taskai

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.compose.ui.graphics.Color
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal object IslandAppearance {
    const val HEIGHT = 34
    const val WIDTH = 112
    const val WIDTH_KEY = "pill_width"
    const val NEURAL_VOICE = "island_neural_voice"
    const val AUTO_ALARMS = "auto_voice_alarms"
    const val ANSWER_CLOUD = "island_gemini_answers"
    const val MAX_OFFSET = 48
    const val SPEAK_REPLY = "speak_island_reply"
    const val CLOUD_INPUT = "gemini_transcription"
    const val OFFSET_KEY = "vertical_offset"
    const val LIVE_LOOP = "island_live_loop"
    const val BARGE_IN = "island_barge_in"

    fun prefs(context: Context) = context.getSharedPreferences("island_appearance", Context.MODE_PRIVATE)

    fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density + .5f).toInt()

    fun surface(context: Context) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFFF8FFFF.toInt(), 0xF2E8EEF8.toInt(), 0xFFFDE7E3.toInt())
    ).apply {
        cornerRadius = dp(context, 40).toFloat()
        setStroke(dp(context, 1), 0xEEFFFFFF.toInt())
    }

    val ink = Color(0xFF202534)
    val cyan = Color(0xFF4CA9B6)
    val peach = Color(0xFFE69581)
}

internal class PearlOrbView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var orbGradient: android.graphics.Shader? = null
    private data class Dot(val x: Float, val y: Float, val depth: Float)
    private val dots = List(94) { i ->
        val y = 1f - 2f * (i + .5f) / 94f
        val radius = sqrt(1f - y * y)
        val angle = i * 2.3999632f
        Dot(radius * cos(angle), y, radius * sin(angle))
    }.filter { it.depth > -.15f }.sortedBy { it.depth }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        val radius = minOf(width, height) * .47f
        val cx = width / 2f
        val cy = height / 2f
        orbGradient = if (radius <= 0f) null else android.graphics.LinearGradient(
            cx - radius, cy - radius, cx + radius, cy + radius,
            0xFF74D9E4.toInt(), 0xFFF4A6AE.toInt(), android.graphics.Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val radius = minOf(width, height) * .47f
        val cx = width / 2f
        val cy = height / 2f
        paint.alpha = 255
        paint.shader = orbGradient
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null
        for (dot in dots) {
            paint.color = android.graphics.Color.WHITE
            paint.alpha = (125 + 125 * dot.depth.coerceAtLeast(0f)).toInt()
            canvas.drawCircle(cx + dot.x * radius, cy + dot.y * radius,
                radius * (.042f + .023f * dot.depth), paint)
        }
    }
}

internal class IslandBars(context: Context) : View(context) {
    enum class Mode { IDLE, LISTENING, BUSY }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val weights = floatArrayOf(.40f, .64f, 1f, .70f, .46f)
    private val colors = intArrayOf(0xff489aa8.toInt(), 0xff70aeb9.toInt(), 0xffbf929d.toInt(),
        0xffcb8f84.toInt(), 0xffcb8f84.toInt())
    @Volatile private var input = 0f
    var mode = Mode.IDLE
        set(value) {
            field = value
            input = 0f
            invalidate()
        }

    fun sample(value: Float) {
        input = value
    }

    override fun onDraw(canvas: Canvas) {
        val motion = android.animation.ValueAnimator.areAnimatorsEnabled()
        val time = if (motion) (android.os.SystemClock.uptimeMillis() % 3600L) / 3600f else 0f
        val center = height * .5f
        paint.strokeWidth = width * .092f
        for (index in weights.indices) {
            val phase = sin(time * 6.283185f * (if (mode == Mode.BUSY) 3 else 1) + index * .83f)
            val level = when (mode) {
                Mode.IDLE -> .18f + .09f * phase
                Mode.LISTENING -> .11f + input * .85f * (.84f + .16f * phase)
                Mode.BUSY -> .26f + .21f * phase
            }
            val x = width * (index + .5f) / weights.size
            val bar = height * weights[index] * level * .5f
            paint.color = colors[index]
            canvas.drawLine(x, center - bar, x, center + bar, paint)
        }
        if (motion || mode == Mode.LISTENING) postInvalidateDelayed(if (mode == Mode.IDLE) 140 else 40)
    }
}

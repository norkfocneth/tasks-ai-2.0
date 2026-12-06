package dev.taskai

import android.content.Context
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.graphics.graphicsLayer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class OrbStyle { Working, Searching, Solving, Listening, Connecting, Weaving, Composing, Breathing, Shaping }
val CurrentOrbStyle = compositionLocalOf { OrbStyle.Listening }
private const val FRAME_COUNT = 132
private const val PERIOD = 120
private const val BLEND = FRAME_COUNT - PERIOD

/** Lines are stored before depth-sorted dots, exactly as the upstream geometry engine emits them. */
internal class OrbFrames(bytes: ByteArray) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val offsets = IntArray(FRAME_COUNT)
    init {
        var cursor=0
        for (frame in offsets.indices) {
            offsets[frame]=cursor
            cursor += 4 + 11 * count(cursor) + 7 * count(cursor+2)
        }
        require(cursor==bytes.size)
    }
    private fun count(offset:Int) = data.getShort(offset).toInt() and 0xffff
    private fun coord(offset:Int) = data.getShort(offset)/128f
    private fun alpha(offset:Int, fade:Float) = ((data.get(offset).toInt() and 255)*fade).toInt()

    fun paint(canvas:android.graphics.Canvas, frame:Int, brush:Paint, fade:Float) {
        var i=offsets[frame]
        val lines=count(i)
        val dots=count(i+2)
        i+=4
        repeat(lines) {
            brush.strokeWidth=coord(i+8)
            brush.alpha=alpha(i+10,fade)
            canvas.drawLine(coord(i),coord(i+2),coord(i+4),coord(i+6),brush)
            i+=11
        }
        repeat(dots) {
            brush.alpha=alpha(i+6,fade)
            canvas.drawCircle(coord(i),coord(i+2),coord(i+4),brush)
            i+=7
        }
    }
}

private val clips=ConcurrentHashMap<String,OrbFrames>()
private suspend fun frames(ctx:Context, key:String) = withContext(Dispatchers.IO) {
    clips.computeIfAbsent(key) { ctx.assets.open("orbs/$key.orb").use { stream -> OrbFrames(stream.readBytes()) } }
}

@Composable fun Orb(size:Dp, animated:Boolean=false, style:OrbStyle=CurrentOrbStyle.current, modifier:Modifier=Modifier) {
    val grid = if(size >= 48.dp) 64 else 20
    val key = style.name.lowercase()+"_"+grid
    val ctx = LocalContext.current
    val clip by produceState<OrbFrames?>(clips[key],key) { value=frames(ctx,key) }
    val night=Night.current
    val brush=remember(grid,night) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader=LinearGradient(0f,0f,grid.toFloat(),grid*.75f,
                if(night) 0xff83e8ef.toInt() else 0xff006d79.toInt(),
                if(night) 0xffffb5d3.toInt() else 0xffa12b68.toInt(),Shader.TileMode.CLAMP)
        }
    }
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val time = if (animated && lifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
        android.animation.ValueAnimator.areAnimatorsEnabled()
    ) {
        rememberInfiniteTransition(label="Orb").animateFloat(0f, PERIOD.toFloat(),
            infiniteRepeatable(tween(PERIOD*1000/30,easing=LinearEasing)),label="Particles")
    } else null
    Canvas(modifier.size(size)) {
        val sequence=clip ?: return@Canvas
        val index=(time?.value?.toInt() ?: 18).coerceIn(0,PERIOD-1)
        drawIntoCanvas {
            val surface=it.nativeCanvas
            val checkpoint=surface.save()
            surface.scale(this.size.width/grid,this.size.height/grid)
            if(index<BLEND) {
                val fade=index.toFloat()/BLEND
                sequence.paint(surface,PERIOD+index,brush,1f-fade)
                sequence.paint(surface,index,brush,fade)
            } else sequence.paint(surface,index,brush,1f)
            surface.restoreToCount(checkpoint)
        }
    }
}

@Composable fun HomeOrb() {
    Box(Modifier.fillMaxWidth().height(147.dp),contentAlignment=Alignment.Center) { Orb(136.dp,animated=true) }
}

@Composable fun OrbPicker(selected:OrbStyle, select:(OrbStyle)->Unit) {
    var open by remember { mutableStateOf(false) }
    Glass(Modifier.fillMaxWidth()) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Orb(36.dp,animated=true,style=selected)
            Spacer(Modifier.width(12.dp))
            Text("Orb animation",Modifier.weight(1f))
            Box {
                TextButton(onClick={open=true}) { Text(selected.name+" ▾") }
                DropdownMenu(expanded=open,onDismissRequest={open=false}) {
                    OrbStyle.entries.forEach { style ->
                        DropdownMenuItem(text={Text(style.name)},onClick={select(style);open=false})
                    }
                }
            }
        }
    }
}

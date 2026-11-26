package dev.taskai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[34])
class OrbAssetsTest {
    @Test fun allStylesRenderDistinctFramesAtBothSizes() {
        val assets=ApplicationProvider.getApplicationContext<Context>().assets
        val brush=Paint(Paint.ANTI_ALIAS_FLAG)
        for (style in OrbStyle.entries) for (size in listOf(20,64)) {
            val path="orbs/${style.name.lowercase()}_$size.orb"
            val clip=assets.open(path).use { OrbFrames(it.readBytes()) }
            fun pixels(frame:Int):IntArray {
                val bitmap=Bitmap.createBitmap(size*2,size*2,Bitmap.Config.ARGB_8888)
                val canvas=Canvas(bitmap)
                canvas.scale(2f,2f)
                clip.paint(canvas,frame,brush,1f)
                val output=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(output,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                bitmap.recycle()
                return output
            }
            val first=pixels(16)
            assertTrue("Empty frame: $path",first.any { it ushr 24 > 0 })
            assertFalse("No movement: $path",first.contentEquals(pixels(71)))
        }
    }
}

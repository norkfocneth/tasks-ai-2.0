package dev.taskai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun sheetText(ctx: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val resolver = ctx.contentResolver
    val type = resolver.getType(uri).orEmpty()
    if (type.startsWith("text/")) {
        return@withContext resolver.openInputStream(uri)!!.bufferedReader().use {
            val buf = CharArray(24001)
            var used = 0
            while (used < buf.size) {
                val n = it.read(buf,used,buf.size-used)
                if(n<0) break
                used += n
            }
            require(used < buf.size) { "Please split this sheet into smaller files." }
            String(buf,0,used)
        }
    }
    val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    fun scan(image: InputImage): String {
        val rows = mutableListOf<MutableList<com.google.mlkit.vision.text.Text.Line>>()
        val lines = Tasks.await(reader.process(image)).textBlocks.flatMap { it.lines }.sortedBy { it.boundingBox?.centerY() }
        for(line in lines) {
            val box = line.boundingBox ?: continue
            val row = rows.lastOrNull()
            val first = row?.first()?.boundingBox
            if (first != null && kotlin.math.abs(first.centerY()-box.centerY()) < minOf(first.height(),box.height())*.55)
                row.add(line)
            else rows.add(mutableListOf(line))
        }
        return rows.joinToString("\n") { row -> row.sortedBy { it.boundingBox?.left }.joinToString(" ") { it.text } }
    }
    try {
        if(type=="application/pdf") {
            resolver.openFileDescriptor(uri,"r")!!.use { fd -> PdfRenderer(fd).use { doc ->
                require(doc.pageCount in 1..12) { "Choose up to 12 pages at a time." }
                (0 until doc.pageCount).joinToString("\n") { i -> doc.openPage(i).use { page ->
                    val scale = 2000f/maxOf(page.width,page.height)
                    val bmp = Bitmap.createBitmap(maxOf(1,(page.width*scale).toInt()), maxOf(1,(page.height*scale).toInt()), Bitmap.Config.ARGB_8888)
                    try { bmp.eraseColor(Color.WHITE); page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        scan(InputImage.fromBitmap(bmp,0))
                    } finally { bmp.recycle() }
                } }
            } }
        } else scan(InputImage.fromFilePath(ctx,uri))
    } finally { reader.close() }
}

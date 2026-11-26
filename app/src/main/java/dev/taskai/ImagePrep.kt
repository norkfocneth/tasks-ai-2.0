package dev.taskai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PreparedImage(val bytes:ByteArray,val mimeType:String)

suspend fun prepareImage(context:Context, uri:Uri):PreparedImage = withContext(Dispatchers.IO) {
    val resolver=context.contentResolver
    val type=resolver.getType(uri).orEmpty()
    require(type.startsWith("image/")) { "Choose a photo or image file." }
    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,bounds) }
    require(bounds.outWidth in 1..20000 && bounds.outHeight in 1..20000) { "This image could not be read." }
    val sample=generateSequence(1) { it*2 }.takeWhile { maxOf(bounds.outWidth,bounds.outHeight)/it > 1600 }.last()
    val options=BitmapFactory.Options().apply { inSampleSize=sample; inPreferredConfig=Bitmap.Config.RGB_565 }
    val bitmap=resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,options) }
        ?: error("This image could not be decoded.")
    try {
        val out=ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG,82,out)) { "Image compression failed." }
        val bytes=out.toByteArray()
        require(bytes.size<=2_000_000) { "This image is too large to send. Choose a smaller photo." }
        PreparedImage(bytes,"image/jpeg")
    } finally { bitmap.recycle() }
}

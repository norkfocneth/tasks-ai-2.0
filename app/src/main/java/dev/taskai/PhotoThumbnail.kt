package dev.taskai

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun PhotoThumbnail(uri:Uri) {
    val resolver=LocalContext.current.contentResolver
    val image= produceState<android.graphics.Bitmap?>(null,uri) {
        value=withContext(Dispatchers.IO) {
            runCatching {
                val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,bounds) }
                val sample=generateSequence(1){it*2}.takeWhile { maxOf(bounds.outWidth,bounds.outHeight)/it>96 }.last()
                val opts=BitmapFactory.Options().apply { inSampleSize=sample; inPreferredConfig=android.graphics.Bitmap.Config.RGB_565 }
                resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it,null,opts) }
            }.getOrNull()
        }
    }.value
    if(image!=null) Image(image.asImageBitmap(),contentDescription="Selected photo",modifier=Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)),contentScale=ContentScale.Crop)
    else Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(rose.copy(.14f)),contentAlignment=Alignment.Center) { Icon(Icons.Outlined.Image,"Selected photo",tint=rose) }
}

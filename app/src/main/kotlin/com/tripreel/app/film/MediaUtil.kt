package com.tripreel.app.film

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import com.tripreel.core.media.MediaBitmap
import java.io.ByteArrayOutputStream

/** 视觉模型喂图：缩到 maxEdge 内（EXIF 方向修正）JPEG q75 Base64（无 data: 前缀）。 */
fun encodeScaledBase64(context: Context, uri: String, maxEdge: Int): String? = runCatching {
    val bmp = MediaBitmap.decodeScaled(context, Uri.parse(uri), maxEdge) ?: return@runCatching null
    ByteArrayOutputStream().use { bos ->
        bmp.compress(Bitmap.CompressFormat.JPEG, 75, bos)
        Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }
}.getOrNull()

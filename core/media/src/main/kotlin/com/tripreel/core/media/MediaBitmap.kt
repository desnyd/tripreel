package com.tripreel.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlin.math.max

/**
 * 解码照片/视频帧并修正方向。
 * BitmapFactory 不读 EXIF orientation——手机竖拍照片直接解码会"躺倒"进影片；
 * 视频轨的旋转元数据同理要手动应用。所有解码出口统一走这里。
 */
object MediaBitmap {

    /** P1-4：解码结果 LruCache（48MB 预算）——预览 scrub、重复进挑照片页不再重解码。 */
    private val cache = object : android.util.LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 按 maxEdge 降采样解码照片，并按 EXIF orientation 旋转/镜像。失败 null。 */
    fun decodeScaled(ctx: Context, uri: Uri, maxEdge: Int): Bitmap? {
        val key = "$uri|$maxEdge"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        val bmp = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(ins, null, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
                var sample = 1
                while (max(opts.outWidth, opts.outHeight) / (sample * 2) >= maxEdge) sample *= 2
                ctx.contentResolver.openInputStream(uri)?.use { ins2 ->
                    val b = BitmapFactory.decodeStream(
                        ins2, null, BitmapFactory.Options().apply { inSampleSize = sample },
                    ) ?: return@runCatching null
                    applyExifRotation(ctx, uri, b)
                }
            }
        }.getOrNull() ?: return null
        cache.put(key, bmp)
        return bmp
    }

    /** 按 EXIF orientation 旋转 bmp（无 EXIF/已正向时原样返回，不复制）。 */
    fun applyExifRotation(ctx: Context, uri: Uri, bmp: Bitmap): Bitmap {
        val orientation = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL) ?: ExifInterface.ORIENTATION_NORMAL
        return rotateByOrientation(bmp, orientation)
    }

    /** 视频抽帧后按轨道旋转角修正（getFrameAtTime 不自动旋转）。 */
    fun applyVideoRotation(retriever: MediaMetadataRetriever, bmp: Bitmap): Bitmap {
        val deg = runCatching {
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        }.getOrDefault(0)
        if (deg % 360 == 0) return bmp
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /** orientation(1..8) → 旋转/镜像矩阵。纯函数，可单测。 */
    fun rotateByOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(-90f); m.preScale(1f, -1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(90f); m.preScale(1f, -1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return bmp // NORMAL / UNDEFINED
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
}

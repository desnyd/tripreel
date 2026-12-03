package com.tripreel.app.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.tripreel.core.domain.media.PhotoCandidate
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按拍摄日期扫描本机相册（重点特色功能：自动挑代表照的数据源）。
 * MediaStore 的 DATE_TAKEN 是 epoch 毫秒；LATITUDE/LONGITUDE 列在多数机型有值，
 * 全 0 或 (90,90) 视为无坐标（交给 AutoPick 的按日补给路径）。
 */
object DevicePhotoScanner {

    suspend fun scan(context: Context, fromMs: Long, toMs: Long, includeVideos: Boolean = true): List<PhotoCandidate> =
        withContext(Dispatchers.IO) {
            val out = ArrayList<PhotoCandidate>()
            out += query(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaKind.Photo, fromMs, toMs)
            if (includeVideos) {
                out += query(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaKind.Video, fromMs, toMs)
            }
            out
        }

    private fun query(
        context: Context,
        base: Uri,
        kind: MediaKind,
        fromMs: Long,
        toMs: Long,
    ): List<PhotoCandidate> {
        val v = kind == MediaKind.Video
        val idCol = MediaStore.MediaColumns._ID
        val dateCol = MediaStore.MediaColumns.DATE_TAKEN
        val latCol = if (v) MediaStore.Video.Media.LATITUDE else MediaStore.Images.Media.LATITUDE
        val lngCol = if (v) MediaStore.Video.Media.LONGITUDE else MediaStore.Images.Media.LONGITUDE
        val wCol = MediaStore.MediaColumns.WIDTH
        val hCol = MediaStore.MediaColumns.HEIGHT
        val proj = if (v) {
            arrayOf(idCol, dateCol, latCol, lngCol, wCol, hCol, MediaStore.Video.Media.DURATION)
        } else {
            arrayOf(idCol, dateCol, latCol, lngCol, wCol, hCol)
        }
        val out = ArrayList<PhotoCandidate>()
        runCatching {
            context.contentResolver.query(
                base, proj, "$dateCol BETWEEN ? AND ?",
                arrayOf(fromMs.toString(), toMs.toString()), "$dateCol ASC",
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(idCol)
                val iDate = c.getColumnIndexOrThrow(dateCol)
                val iLat = c.getColumnIndexOrThrow(latCol)
                val iLng = c.getColumnIndexOrThrow(lngCol)
                val iW = c.getColumnIndexOrThrow(wCol)
                val iH = c.getColumnIndexOrThrow(hCol)
                val iDur = if (v) c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION) else -1
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val taken = c.getLong(iDate)
                    val lat = c.getDouble(iLat)
                    val lng = c.getDouble(iLng)
                    val w = c.getLong(iW)
                    val h = c.getLong(iH)
                    val coord = if (
                        (lat != 0.0 || lng != 0.0) && !(kotlin.math.abs(lat) == 90.0 && lng == 90.0)
                    ) {
                        LatLng(lat, lng)
                    } else {
                        null
                    }
                    out += PhotoCandidate(
                        uri = base.buildUpon().appendPath(id.toString()).build().toString(),
                        kind = kind,
                        coord = coord,
                        takenAtMs = taken.takeIf { it > 0 },
                        areaPx = (w * h).coerceAtLeast(1L),
                        durationMs = if (iDur >= 0) c.getLong(iDur).takeIf { it > 0 } else null,
                    )
                }
            }
        }
        return out
    }
}

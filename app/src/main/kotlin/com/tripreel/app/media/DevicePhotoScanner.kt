package com.tripreel.app.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.tripreel.core.domain.media.PhotoCandidate
import com.tripreel.core.media.MediaProbe
import com.tripreel.core.model.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 按拍摄日期扫描本机相册（重点特色功能：自动挑代表照的数据源）。
 * 位置逐个读文件元数据：MediaStore 的 LATITUDE/LONGITUDE 列自 Android 10 起恒为空，靠它永远匹配不到站点。
 * 读不到坐标的交给 AutoPick 的按日补给路径。
 */
object DevicePhotoScanner {

    suspend fun scan(context: Context, fromMs: Long, toMs: Long, includeVideos: Boolean = true): List<PhotoCandidate> =
        withContext(Dispatchers.IO) {
            val out = ArrayList<PhotoCandidate>()
            out += query(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaKind.Photo, fromMs, toMs)
            if (includeVideos) {
                out += query(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaKind.Video, fromMs, toMs)
            }
            // 逐个开文件是瓶颈：4 路并发，再多就是和相册自己抢 IO
            val probe = MediaProbe(context)
            val gate = Semaphore(4)
            coroutineScope {
                out.map { c -> async { gate.withPermit { c.copy(coord = probe.probe(Uri.parse(c.uri), c.kind).exifCoord) } } }.awaitAll()
            }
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
        val wCol = MediaStore.MediaColumns.WIDTH
        val hCol = MediaStore.MediaColumns.HEIGHT
        val proj = if (v) {
            arrayOf(idCol, dateCol, wCol, hCol, MediaStore.Video.Media.DURATION)
        } else {
            arrayOf(idCol, dateCol, wCol, hCol)
        }
        val out = ArrayList<PhotoCandidate>()
        runCatching {
            context.contentResolver.query(
                base, proj, "$dateCol BETWEEN ? AND ?",
                arrayOf(fromMs.toString(), toMs.toString()), "$dateCol ASC",
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(idCol)
                val iDate = c.getColumnIndexOrThrow(dateCol)
                val iW = c.getColumnIndexOrThrow(wCol)
                val iH = c.getColumnIndexOrThrow(hCol)
                val iDur = if (v) c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION) else -1
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val taken = c.getLong(iDate)
                    val w = c.getLong(iW)
                    val h = c.getLong(iH)
                    out += PhotoCandidate(
                        uri = base.buildUpon().appendPath(id.toString()).build().toString(),
                        kind = kind,
                        coord = null,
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

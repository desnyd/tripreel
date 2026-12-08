package com.tripreel.core.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.MediaMatchMethod
import com.tripreel.core.model.MediaRef
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * EXIF 探针。任何一步失败都不抛——读不到就是 null，
 * 上层走未归类池 + 用户手动挂站（Q8 硬性兜底）。
 */
class MediaProbe(private val context: Context) {

    data class ProbeResult(
        val exifCoord: LatLng?,
        val takenAtEpochMs: Long?,
        val durationMs: Long?,
    )

    fun probe(uri: Uri, kind: MediaKind): ProbeResult {
        val (coord, taken) = if (kind == MediaKind.Photo) readImageExif(uri) else Pair(null, null)
        val dur = if (kind == MediaKind.Video) readVideoDuration(uri) else null
        return ProbeResult(coord, taken, dur)
    }

    /** 组装 MediaRef；吸附结果（stopId/matchMethod）由调用方用 MediaMatcher 决定后传入。probed 传入已探测结果可免二次 EXIF/解码（P1-4）。 */
    fun toMediaRef(id: String, tripId: String, uri: String, kind: MediaKind, stopId: String?, method: MediaMatchMethod, probed: ProbeResult? = null): MediaRef {
        val p = probed ?: probe(Uri.parse(uri), kind)
        return MediaRef(
            id = id,
            uri = uri,
            kind = kind,
            stopId = stopId,
            takenAt = p.takenAtEpochMs,
            exifCoord = p.exifCoord,
            matchMethod = method,
            durationMs = p.durationMs,
        )
    }

    private fun readImageExif(uri: Uri): Pair<LatLng?, Long?> = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val exif = ExifInterface(input)
            val latLng = FloatArray(2)
            val coord = if (exif.getLatLong(latLng)) LatLng(latLng[0].toDouble(), latLng[1].toDouble()) else null
            val taken = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { parseExifDateTime(it) }
            coord to taken
        } ?: Pair(null, null)
    }.getOrDefault(Pair(null, null))

    private fun readVideoDuration(uri: Uri): Long? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    companion object {
        private val EXIF_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

        /** "2026:11:20 14:03:22" → epoch ms（按本机时区，EXIF 无时区信息）。 */
        fun parseExifDateTime(raw: String): Long? = runCatching {
            LocalDateTime.parse(raw.trim(), EXIF_FMT).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull()

        /** epoch → 当日 0 点起分钟（本机时区），供 MediaMatcher 用。 */
        fun minutesOfDay(epochMs: Long): Int {
            val zdt = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
            return zdt.hour * 60 + zdt.minute
        }
    }
}

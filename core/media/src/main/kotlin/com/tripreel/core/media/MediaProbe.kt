package com.tripreel.core.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.tripreel.core.domain.media.VideoMeta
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
        val read: (Uri) -> ProbeResult? = if (kind == MediaKind.Photo) ::readImage else ::readVideo
        return original(uri)?.let(read) ?: read(uri) ?: ProbeResult(null, null, null)
    }

    /**
     * Android 10+ 默认把媒体里的位置信息抹掉再给 App，要拿原件必须显式声明（且有 ACCESS_MEDIA_LOCATION 权限）。
     * 文件选择器给的是文档 URI，先换成对应的媒体库 URI。换不到或没权限时返回 null / 打开失败，调用方回退普通读法。
     */
    private fun original(uri: Uri): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        return runCatching {
            val media = if (uri.authority == MediaStore.AUTHORITY) uri else MediaStore.getMediaUri(context, uri)
            media?.let(MediaStore::setRequireOriginal)
        }.getOrNull()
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

    private fun readImage(uri: Uri): ProbeResult? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val exif = ExifInterface(input)
            val coord = exif.latLong?.let { LatLng(it[0], it[1]) }?.takeUnless { it.lat == 0.0 && it.lng == 0.0 }
            val taken = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { parseExifDateTime(it) }
            ProbeResult(coord, taken, null)
        }
    }.getOrNull()

    private fun readVideo(uri: Uri): ProbeResult? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            ProbeResult(
                exifCoord = VideoMeta.location(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)),
                takenAtEpochMs = VideoMeta.takenAt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)),
                durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull(),
            )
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

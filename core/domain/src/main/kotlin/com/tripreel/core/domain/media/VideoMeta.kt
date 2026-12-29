package com.tripreel.core.domain.media

import com.tripreel.core.model.LatLng
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** 视频容器元数据的文本格式解析（MediaMetadataRetriever 只给原始字符串）。 */
object VideoMeta {
    private val ISO6709 = Regex("""^([+-]\d{1,2}(?:\.\d+)?)([+-]\d{1,3}(?:\.\d+)?)""")
    private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /** `+25.6065+100.2676+1980/` → 坐标；(0,0) 是相机没定位时的占位，不是几内亚湾。 */
    fun location(raw: String?): LatLng? {
        val m = ISO6709.find(raw?.trim().orEmpty()) ?: return null
        val lat = m.groupValues[1].toDouble()
        val lng = m.groupValues[2].toDouble()
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return null
        return LatLng(lat, lng)
    }

    /** `20261120T060322.000Z` → epoch ms。容器里是 UTC；1904 年是没写时间的默认值。 */
    fun takenAt(raw: String?): Long? = runCatching {
        LocalDateTime.parse(raw!!.trim().take(15), DATE).toInstant(ZoneOffset.UTC).toEpochMilli()
    }.getOrNull()?.takeIf { it > 0 }
}

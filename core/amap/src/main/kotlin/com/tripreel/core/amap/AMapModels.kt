package com.tripreel.core.amap

import com.tripreel.core.model.LatLng

/** 高德返回的 POI（已转 WGS-84）。 */
data class AmapPoi(
    val id: String,
    val name: String,
    /** WGS-84（高德原始 GCJ-02 已在本模块转换）。 */
    val location: LatLng,
    val type: String?,
    val cityName: String?,
    val adName: String?,
    val address: String?,
    /** 大众点评近似评分（餐饮类 biz_ext），无则 null。 */
    val rating: Double?,
    /** 人均消费（元），无则 null。 */
    val avgPrice: Double?,
    /** 营业时间原文（extensions=all 的 business.open_time），无则 null。 */
    val openTime: String? = null,
    /** 离搜索中心多少米（仅周边搜索返回）。 */
    val distanceM: Int? = null,
    val tel: String? = null,
)

data class RouteResult(
    val distanceKm: Double,
    val durationMin: Double,
    /** WGS-84 折线（已抽稀）。 */
    val polyline: List<LatLng>,
    /** 高德原始策略/说明。 */
    val strategy: String?,
)

data class WeatherDaily(
    val date: String,
    val dayWeather: String,
    val nightWeather: String,
    val tempLowC: Int?,
    val tempHighC: Int?,
)

class AMapException(
    val status: String,
    val info: String,
    val infocode: String,
) : Exception("AMap API error: status=$status info=$info infocode=$infocode")

/** polyline "lng,lat;lng,lat;..." → 抽稀后的 WGS-84 点列。 */
internal fun parsePolyline(raw: String, maxPoints: Int = 2000): List<LatLng> {
    if (raw.isBlank()) return emptyList()
    val pts = raw.split(';').mapNotNull { pair ->
        val parts = pair.split(',')
        if (parts.size != 2) return@mapNotNull null
        val lng = parts[0].trim().toDoubleOrNull() ?: return@mapNotNull null
        val lat = parts[1].trim().toDoubleOrNull() ?: return@mapNotNull null
        LatLng(lat, lng)
    }
    if (pts.size <= maxPoints) return pts.map { CoordTransform.gcj02ToWgs84(it) }
    val stride = (pts.size + maxPoints - 1) / maxPoints
    val out = ArrayList<LatLng>(maxPoints + 1)
    var i = 0
    while (i < pts.size) {
        out += CoordTransform.gcj02ToWgs84(pts[i])
        i += stride
    }
    // 保证终点不丢（影片路线动画需要）
    val last = CoordTransform.gcj02ToWgs84(pts.last())
    if (out.last() != last) out += last
    return out
}

package com.tripreel.core.data.pipeline

import com.tripreel.core.amap.AMapClient
import com.tripreel.core.data.repo.CityPin
import com.tripreel.core.data.repo.CityPinStore
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.footprint.Footprint

/**
 * 足迹屏：把行程里出现过的城市名解析成坐标+省份，一次缓存（city_pins）。
 * 高德节流/重试在 OkHttpAMapClient 内部；单城失败跳过不阻塞其余。
 */
class FootprintService(
    private val amap: AMapClient,
    private val pins: CityPinStore,
) {
    /** 返回新点亮的城市数。 */
    suspend fun resolveMissing(trips: List<TripAggregate>): Int {
        val names = trips
            .flatMap { agg ->
                agg.days.mapNotNull { it.city?.takeIf { c -> c.isNotBlank() } } +
                    listOfNotNull(agg.trip.destination?.takeIf { it.isNotBlank() })
            }
            .map { Footprint.normalizeCity(it) }
            .distinct()
        val have = pins.allPins().map { Footprint.normalizeCity(it.name) }.toSet()
        var ok = 0
        for (n in names.filter { it !in have }) {
            val geo = runCatching { amap.geocodeCity(n) }.getOrNull() ?: continue
            pins.upsertPin(CityPin(n, geo.province, geo.city.ifBlank { n }, geo.location.lat, geo.location.lng))
            ok++
        }
        return ok
    }
}

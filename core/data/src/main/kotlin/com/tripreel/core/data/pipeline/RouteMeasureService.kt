package com.tripreel.core.data.pipeline

import com.tripreel.core.amap.AMapClient
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.Provenance
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.TransportKind
import com.tripreel.core.model.TransportMode
import kotlinx.coroutines.CancellationException

/**
 * 路线实测管线（roadbook 铁律：数字必须实测，AI/估算一律标注 Provenance 且 source≠Planned）。
 * - 公路/步行：高德实测 → RouteSource.Planned
 * - 铁路/航班/水运等：大圆距离×绕行系数估算 → RouteSource.StraightLine + provenance=estimate
 *   （体检里程可用，但 UI 显示"约"角标；v1.5 接 12306/航班 API 后升级）
 */
class RouteMeasureService(
    private val amap: AMapClient,
    /** 注入便于单测；返回 yyyy-MM-dd。 */
    private val today: () -> String,
    /** false = 无高德 Key：不发起任何请求，全部段计 skipped（文字版模式）。 */
    private val keyAvailable: () -> Boolean = { true },
) {
    /** skipped = 两端缺坐标没法算；failed = 有坐标但请求失败（断网/限流），重试可能就好。 */
    data class MeasureSummary(val measuredPlanned: Int, val estimated: Int, val skipped: Int, val failed: Int = 0)

    suspend fun measureTrip(store: TripStore, tripId: String, onlyMissing: Boolean = true): MeasureSummary {
        val agg = store.loadAggregate(tripId) ?: return MeasureSummary(0, 0, 0)
        return measureLegs(agg, onlyMissing) { store.upsertLeg(tripId, it) }
    }

    /** 只在内存里实测，不写库：起草管线用它做到「实测完再一次入库」。 */
    suspend fun measureAll(agg: TripAggregate): Pair<TripAggregate, MeasureSummary> {
        val done = HashMap<String, Leg>()
        val summary = measureLegs(agg, onlyMissing = true) { done[it.id] = it }
        return agg.copy(legs = agg.legs.map { done[it.id] ?: it }) to summary
    }

    private suspend fun measureLegs(agg: TripAggregate, onlyMissing: Boolean, onMeasured: suspend (Leg) -> Unit): MeasureSummary {
        if (!keyAvailable()) return MeasureSummary(0, 0, agg.legs.count { onlyMissing && it.planned == null })
        val stopById = agg.stops.associateBy { it.id }
        val dayById = agg.days.associateBy { it.id }
        var planned = 0
        var estimated = 0
        var skipped = 0
        var failed = 0
        for (leg in agg.legs) {
            if (onlyMissing && leg.planned != null) continue
            val fromStop = stopById[leg.fromStopId]
            val toStop = stopById[leg.toStopId]
            val from = fromStop?.coord
            val to = toStop?.coord
            if (from == null || to == null) {
                skipped++
                continue
            }
            // 公交/地铁段要城市名（transit API 硬性要求）：从站→天反查
            val geometry = measureLeg(from, to, leg.mode, dayById[fromStop.dayId]?.city, dayById[toStop.dayId]?.city)
            when (geometry?.source) {
                null -> failed++
                RouteSource.Planned -> planned++
                else -> estimated++
            }
            if (geometry != null) onMeasured(leg.copy(planned = geometry))
        }
        return MeasureSummary(planned, estimated, skipped, failed)
    }

    /** 单段实测（"改一处重测一段"的入口）。失败返回 null，调用方保留旧值并告警。city1/city2 供公交段用（缺失则回落估算/驾车）。 */
    suspend fun measureLeg(
        from: LatLng,
        to: LatLng,
        mode: TransportMode,
        city1: String? = null,
        city2: String? = null,
    ): RouteGeometry? = try {
        when {
            mode == TransportMode.Walk -> {
                val r = amap.routeWalking(from, to)
                RouteGeometry(RouteSource.Planned, r.polyline, r.distanceKm, r.durationMin, prov("amap-v3-walking"))
            }
            mode == TransportMode.Bicycle -> {
                // v1 不接骑行 API（v3 bicycling 配额另算），先用估算标注，v1.5 升级实测
                estimate(from, to, detour = 1.25, avgKmh = 15.0, label = "bicycle")
            }
            // 市内公交/地铁/市域铁路：有城市名先走高德换乘实测；失败回落（公交≈驾车，轨交≈45km/h 估算）
            mode == TransportMode.Bus || mode == TransportMode.Subway || mode == TransportMode.Train -> {
                val c = city1?.takeIf { it.isNotBlank() }
                val r = c?.let {
                    softly { amap.routeTransit(from, to, it, city2?.takeIf { c2 -> c2.isNotBlank() } ?: it) }
                }
                when {
                    r != null -> RouteGeometry(RouteSource.Planned, r.polyline, r.distanceKm, r.durationMin, prov("amap-v3-transit"))
                    mode == TransportMode.Bus -> {
                        val rr = amap.routeDriving(from, to)
                        RouteGeometry(RouteSource.Planned, rr.polyline, rr.distanceKm, rr.durationMin, prov("amap-v3-driving"))
                    }
                    else -> estimate(from, to, detour = 1.3, avgKmh = 45.0, label = "transit")
                }
            }
            mode.kind == TransportKind.Road -> {
                val r = amap.routeDriving(from, to)
                RouteGeometry(RouteSource.Planned, r.polyline, r.distanceKm, r.durationMin, prov("amap-v3-driving"))
            }
            mode.kind == TransportKind.Rail -> estimate(from, to, detour = 1.33, avgKmh = railAvgSpeed(mode), label = "rail")
            mode.kind == TransportKind.Air -> estimate(from, to, detour = 1.15, avgKmh = 750.0, label = "air", fixedMin = 90.0)
            mode.kind == TransportKind.Water -> estimate(from, to, detour = 1.2, avgKmh = 30.0, label = "water")
            else -> estimate(from, to, detour = 1.3, avgKmh = 60.0, label = "other")
        }
    } catch (e: CancellationException) {
        throw e // 用户点了取消：继续往外传，否则剩下的段还会逐个请求下去
    } catch (e: Exception) {
        null
    }

    /** 铁路平均时速（经验值，含停站损耗）：高铁 190 / 普铁 90。 */
    private fun railAvgSpeed(mode: TransportMode) = when (mode) {
        TransportMode.HighspeedRail -> 190.0
        else -> 90.0
    }

    private fun estimate(
        from: LatLng,
        to: LatLng,
        detour: Double,
        avgKmh: Double,
        label: String,
        fixedMin: Double = 0.0,
    ): RouteGeometry {
        val km = Geo.haversineKm(from, to) * detour
        val min = km / avgKmh * 60 + fixedMin
        return RouteGeometry(
            source = RouteSource.StraightLine,
            points = listOf(from, to),
            distanceKm = km,
            durationMin = min,
            provenance = Provenance("estimate:great-circle×$detour($label)", queriedAt = today(), note = "非路径实测，UI需标\"约\""),
        )
    }

    private fun prov(endpoint: String) = Provenance(endpoint, queriedAt = today())
}

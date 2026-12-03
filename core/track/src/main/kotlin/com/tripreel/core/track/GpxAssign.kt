package com.tripreel.core.track

import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.Leg
import com.tripreel.core.model.Provenance
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.Stop

/**
 * GPX → Leg.actual 分配：把一条轨迹按行程顺序拆给各段。
 *
 * 纯函数：orderedLegs 必须是行程顺序的段链（调用方从聚合根按天/站序推出）。
 * 占比按各段"当前最优几何里程"（actual 优先 planned，再退两站直线）分配；
 * 有 GPS 时间戳则时长按 track.durationHours 分配，否则按同距离占比。
 */
object GpxAssign {

    /** 按行程时间序拼段链：日内相邻段 → 跨天段 → 下一天日内段（保证与轨迹时间同序）。 */
    fun orderedLegs(legs: List<Leg>, stops: List<Stop>, dayOrder: Map<String, Int>): List<Leg> {
        val stopsByDay = stops.groupBy { it.dayId }
            .mapValues { (_, v) -> v.sortedBy { it.order } }
        val dayIds = stopsByDay.keys.sortedBy { dayOrder[it] ?: Int.MAX_VALUE }
        val legFrom = legs.associateBy { it.fromStopId }
        val out = ArrayList<Leg>()
        for ((di, dayId) in dayIds.withIndex()) {
            val ds = stopsByDay[dayId].orEmpty()
            for (i in 0 until ds.size - 1) {
                legFrom[ds[i].id]?.take { it.toStopId == ds[i + 1].id }?.let { out += it }
            }
            if (di < dayIds.lastIndex) {
                // 跨天段：本天末站 → 下一天首站
                val a = ds.lastOrNull()
                val b = stopsByDay[dayIds[di + 1]]?.firstOrNull()
                if (a != null && b != null) {
                    legFrom[a.id]?.take { it.toStopId == b.id }?.let { out += it }
                }
            }
        }
        return out
    }

    /** 把 track 拆给 orderedLegs，返回带 actual 的段（原段其余字段不动）。 */
    fun applyTrack(track: Track, orderedLegs: List<Leg>, stopsById: Map<String, Stop>, queriedAt: String): List<Leg> {
        if (track.points.size < 2 || orderedLegs.isEmpty()) return emptyList()
        val fractions = orderedLegs.map { leg ->
            bestKm(leg, stopsById)?.coerceAtLeast(0.1) ?: 1.0
        }
        val parts = PolylineOps.splitByFractions(track.points.map { it.coord }, fractions)
        val totalMin = track.durationHours?.let { it * 60.0 }
        val fracSum = fractions.sum().coerceAtLeast(1e-9)
        return orderedLegs.mapIndexed { i, leg ->
            val frac = fractions[i] / fracSum
            val subKm = pathKm(parts[i])
            leg.copy(
                actual = RouteGeometry(
                    source = RouteSource.Gps,
                    points = parts[i],
                    distanceKm = subKm,
                    durationMin = totalMin?.let { it * frac },
                    provenance = Provenance(source = "GPX导入", queriedAt = queriedAt),
                ),
            )
        }
    }

    private fun bestKm(leg: Leg, stopsById: Map<String, Stop>): Double? {
        leg.actual?.distanceKm?.let { return it }
        leg.planned?.distanceKm?.let { return it }
        val a = stopsById[leg.fromStopId]?.coord ?: return null
        val b = stopsById[leg.toStopId]?.coord ?: return null
        return Geo.haversineKm(a, b)
    }

    private fun pathKm(path: List<com.tripreel.core.model.LatLng>): Double {
        var km = 0.0
        for (i in 1 until path.size) km += Geo.haversineKm(path[i - 1], path[i])
        return km
    }

    private inline fun <T> T.take(predicate: (T) -> Boolean): T? = if (predicate(this)) this else null
}

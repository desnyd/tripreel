package com.tripreel.app.film

import com.tripreel.app.data.SampleTrip
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.Day
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * 年度总结：把某一年所有行程合成一份"合成行程"（每段行程 = 一天，DAY 卡显示行程名），
 * 直接喂给 FilmTimelineFactory 复用整条影片管线（时间轴/运镜/导出全免费）。
 * 纯函数，JVM 可测。
 */
object YearFilmFactory {

    data class Input(val agg: TripAggregate, val media: List<MediaRef>)

    /** @return 合成聚合 + 合并媒体；该年无可拍内容时 null。 */
    fun build(year: Int, inputs: List<Input>): Pair<TripAggregate, List<MediaRef>>? {
        val valid = inputs
            .filter { it.agg.trip.id != SampleTrip.ID && it.agg.trip.startDate?.take(4) == year.toString() }
            .sortedBy { it.agg.trip.startDate }
        if (valid.isEmpty()) return null

        val yearTripId = "year-$year"
        val days = ArrayList<Day>()
        val stops = ArrayList<Stop>()
        var idx = 0
        for (input in valid) {
            val agg = input.agg
            val dayIndexById = agg.days.associate { it.id to it.index }
            // 优先"有坐标且有媒体"的站；整段行程都没媒体则退全部有坐标站（纯路线回放）
            val coordStops = agg.stops.filter { it.coord != null }
            val chosen = coordStops
                .filter { s -> input.media.any { it.stopId == s.id } }
                .ifEmpty { coordStops }
                .sortedBy { s -> (dayIndexById[s.dayId] ?: 0) * 1000 + s.order }
            if (chosen.isEmpty()) continue
            idx++
            val dayId = "yd-${agg.trip.id}"
            days += Day(dayId, yearTripId, idx, date = agg.trip.startDate, city = agg.trip.name)
            chosen.forEachIndexed { i, s -> stops += s.copy(dayId = dayId, order = i + 1) }
        }
        if (days.isEmpty()) return null

        val cities = valid
            .flatMap { i -> i.agg.days.mapNotNull { it.city?.takeIf { c -> c.isNotBlank() } } }
            .distinct().size
        val km = valid.flatMap { it.agg.legs }
            .sumOf { (it.actual ?: it.planned)?.distanceKm ?: 0.0 }
        val firstDate = valid.minOf { it.agg.trip.startDate ?: "" }
        val sub = buildString {
            if (cities > 0) append("$cities 城")
            if (km >= 1) {
                if (isNotEmpty()) append(" · ")
                append("${km.roundToInt()} 公里")
            }
        }
        val trip = Trip(
            id = yearTripId,
            name = "$year · 年度回顾",
            origin = sub.takeIf { it.isNotBlank() },
            startDate = firstDate,
            days = days.size,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        // legs 传空：FilmTimelineFactory 对缺腿自动补两点直线（合成聚合没有真实路线）
        return TripAggregate(trip, days, stops, emptyList()) to valid.flatMap { it.media }
    }

    /** 有该年行程的年份列表（降序），供入口选择。 */
    fun yearsOf(trips: List<Trip>): List<Int> =
        trips.filter { it.id != SampleTrip.ID }.mapNotNull { t -> t.startDate?.take(4)?.toIntOrNull() }.distinct().sortedDescending()

    /** 该年最后一天（startDate+days-1），仅用于展示。 */
    fun lastDateOf(t: Trip): String? = runCatching {
        val sd = t.startDate ?: return null
        LocalDate.parse(sd).plusDays((t.days - 1).coerceAtLeast(0).toLong()).toString()
    }.getOrNull()
}

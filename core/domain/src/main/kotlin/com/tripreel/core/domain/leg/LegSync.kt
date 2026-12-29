package com.tripreel.core.domain.leg

import com.tripreel.core.domain.checkup.ChinaHolidays
import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.DEFAULT_DAY_START
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportKind
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import kotlin.math.roundToInt

/**
 * 路段随站序走（拖拽重排 / 增删站 / 跨天移动 / 改类型之后统一调用）。
 *
 * 为什么需要它：路段按 (from,to) 存，站点一改，旧路段就指向「不再相邻」的两站，
 * 里程、地图折线、路书会整体错位；而新加的站又永远没有路段，实测够不着它。
 *
 * 口径：路段 = 「游览链」上相邻两站之间的一次位移。链上的站 = 有坐标的站，或没坐标的景点/交通枢纽。
 * 有坐标的住宿进链，于是「当天末站→住宿」和「住宿→次日首站」都算得到；最后一晚的住宿不进链
 * （之后是返程，不一定再回去）。没坐标的住宿、餐饮轻槽位不进链——否则会往体检里程里掺不存在的位移。
 * 同一对 (from,to) 已有路段 → 原样保留（实测几何、GPS 轨迹、交通方式都不丢）；
 * 新相邻的对 → 新建待实测；不再相邻的旧路段 → 丢弃。
 */
object LegSync {

    private const val ARRIVAL_PREFIX = "抵达"

    /** 游览链：按天序+日内序排列，跨天自动衔接（中间的空天直接跳过）。 */
    fun chain(days: List<Day>, stops: List<Stop>): List<Stop> {
        val byDay = stops.groupBy { it.dayId }
        val sorted = days.sortedBy { it.index }
        return sorted.flatMap { d ->
            byDay[d.id].orEmpty().sortedBy { it.order }.filter(::inChain).filterNot { d == sorted.last() && it.type == StayType.Hotel }
        }
    }

    fun inChain(s: Stop): Boolean = when {
        s.coord != null -> true
        else -> s.type == StayType.Attraction || s.type == StayType.TransitHub
    }

    /** 「抵达终点城市」这一站。 */
    fun isArrival(s: Stop): Boolean = s.type == StayType.TransitHub && s.name.startsWith(ARRIVAL_PREFIX)

    fun arrivalStop(id: String, dayId: String, order: Int, city: String, coord: LatLng?) = Stop(
        id = id, dayId = dayId, order = order, name = ARRIVAL_PREFIX + city, type = StayType.TransitHub, coord = coord,
    )

    /** 「从出发地出发」这一站。 */
    fun isDeparture(s: Stop): Boolean = s.type == StayType.TransitHub && s.name.startsWith("从") && s.name.endsWith("出发")

    /** 离城市中心这么远以内，就当作已经在这个城市了。 */
    private const val IN_CITY_KM = 30.0

    /**
     * 给了出发地/终点，行程就必须从那儿出发、最后一天到得了那儿：缺了就补，位置不对就挪回首尾。
     * 起点/终点城市本身安排景点时，只有首末站离城市较远才需要补终点（起点不补）。返回完整的站列表。
     */
    fun withEndpoints(trip: Trip, days: List<Day>, stops: List<Stop>, originCoord: LatLng?, destCoord: LatLng?): List<Stop> {
        if (days.isEmpty() || stops.isEmpty()) return stops
        val sorted = days.sortedBy { it.index }
        val first = sorted.first()
        val last = sorted.last()
        fun ordered(dayId: String) = stops.filter { it.dayId == dayId && !isArrival(it) && !isDeparture(it) && it.type != StayType.Hotel }.sortedBy { it.order }
        fun far(a: LatLng?, b: LatLng?, unknown: Boolean) = if (a != null && b != null) Geo.haversineKm(a, b) > IN_CITY_KM else unknown

        val origin = trip.origin?.takeIf { it.isNotBlank() }
        val dest = trip.destination?.takeIf { it.isNotBlank() }
        var departure = stops.firstOrNull(::isDeparture)
        if (departure == null && origin != null && !trip.meta.originHasStops && far(ordered(first.id).firstOrNull()?.coord, originCoord, true)) {
            departure = Stop(id = "${trip.id}-depart", dayId = first.id, order = 0, name = "从${origin}出发", type = StayType.TransitHub, coord = originCoord)
        }
        var arrival = stops.firstOrNull(::isArrival)
        val lastStop = sorted.asReversed().firstNotNullOfOrNull { ordered(it.id).lastOrNull() }
        if (arrival == null && dest != null && far(lastStop?.coord, destCoord, !trip.meta.destinationHasStops)) {
            arrival = arrivalStop("${trip.id}-arrive", last.id, 0, dest, destCoord)
        }

        val rest = stops.filterNot { isArrival(it) || isDeparture(it) }
            // 当天要回终点，末晚住宿就不需要了
            .filterNot { arrival != null && it.dayId == last.id && it.type == StayType.Hotel }
        val result = sorted.flatMap { d ->
            val before = stops.filter { it.dayId == d.id }.sortedBy { it.order }
            val after = listOfNotNull(departure.takeIf { d == first }) + rest.filter { it.dayId == d.id }.sortedBy { it.order } +
                listOfNotNull(arrival.takeIf { d == last })
            val moved = after.map { if (it.dayId == d.id) it else it.copy(dayId = d.id) }
            if (moved.map { it.id } == before.map { it.id }) before else moved.mapIndexed { i, s -> s.copy(order = i + 1) }
        }
        return result
    }

    /** 把新地点接到某天的游览安排末尾：当晚住宿和「抵达终点」仍排在最后。返回需要写库的站。 */
    fun appendToDay(dayStops: List<Stop>, new: Stop): List<Stop> {
        val ds = dayStops.sortedBy { it.order }
        fun closing(s: Stop) = s.type == StayType.Hotel || isArrival(s)
        val at = if (closing(new)) ds.size else ds.indexOfLast { !closing(it) } + 1
        val old = ds.associateBy { it.id }
        return (ds.take(at) + new + ds.drop(at)).mapIndexed { i, s -> s.copy(order = i + 1) }.filter { it != old[it.id] }
    }

    /**
     * 出发时间 = 最早出发时间；
     * 到终点时间 = 末站离开时间 + 路上耗时。都随路线核对和改行程自动变。
     */
    fun timedArrivals(stops: List<Stop>, legs: List<Leg>, days: List<Day> = emptyList(), earliest: Int = DEFAULT_DAY_START): List<Stop> {
        val timed = timedDeparture(stops, legs, days, earliest)
        val byId = timed.associateBy { it.id }
        return timed.map { s ->
            if (!isArrival(s)) return@map s
            val leg = legs.firstOrNull { it.toStopId == s.id } ?: return@map s
            val from = byId[leg.fromStopId] ?: return@map s
            val minutes = (leg.actual ?: leg.planned)?.durationMin ?: return@map s
            // 从昨晚住宿地出发按 9 点算
            val depart = if (from.dayId != s.dayId) 9 * 60 else from.endMinutes ?: from.startMinutes?.plus(90) ?: return@map s
            val factor = if (leg.mode.kind == TransportKind.Road) ChinaHolidays.trafficFactor(days.firstOrNull { it.id == s.dayId }?.date) else 1.0
            s.copy(startMinutes = depart + (minutes * factor).roundToInt())
        }
    }

    /** 按最早出发时间发车；首站排得比路上还早，就把首日整体顺延。 */
    private fun timedDeparture(stops: List<Stop>, legs: List<Leg>, days: List<Day>, earliest: Int): List<Stop> {
        val start = stops.firstOrNull(::isDeparture) ?: return stops
        val leg = legs.firstOrNull { it.fromStopId == start.id }
        val next = stops.firstOrNull { it.id == leg?.toStopId && it.dayId == start.dayId }
        val minutes = (leg?.actual ?: leg?.planned)?.durationMin
        val factor = if (leg?.mode?.kind == TransportKind.Road) ChinaHolidays.trafficFactor(days.firstOrNull { it.id == start.dayId }?.date) else 1.0
        val arrive = next?.startMinutes
        val delay = if (minutes == null || arrive == null) 0 else (earliest + (minutes * factor).roundToInt() - arrive).coerceAtLeast(0)
        return stops.map { s ->
            when {
                s.id == start.id -> s.copy(startMinutes = earliest, endMinutes = null)
                delay > 0 && s.dayId == start.dayId && !isArrival(s) ->
                    s.copy(startMinutes = s.startMinutes?.plus(delay), endMinutes = s.endMinutes?.plus(delay))
                else -> s
            }
        }
    }

    fun resync(days: List<Day>, stops: List<Stop>, legs: List<Leg>): List<Leg> {
        val existing = legs.associateBy { it.fromStopId to it.toStopId }
        val dayOf = stops.associate { it.id to it.dayId }
        // 插进住宿或终点后产生的新段沿用原来到达方式；全程走公路的行程不因为远就默认成高铁
        val incoming = legs.associateBy { it.toStopId }
        val roadOnly = legs.isNotEmpty() && legs.all { it.mode.kind == TransportKind.Road }
        return chain(days, stops).zipWithNext { a, b ->
            existing[a.id to b.id] ?: Leg(
                id = "leg-${a.id}-${b.id}",
                fromStopId = a.id,
                toStopId = b.id,
                mode = if (a.type == StayType.Hotel || isDeparture(a) || isArrival(b)) {
                    incoming[b.id]?.mode ?: if (roadOnly) TransportMode.Car else defaultMode(a, b)
                } else {
                    defaultMode(a, b)
                },
                note = if (dayOf[a.id] != dayOf[b.id]) "跨天，待实测" else "待实测",
            )
        }
    }

    /** 这些站换了位置：两侧的规划路线是按旧坐标算的，作废待重测；实拍轨迹是真走过的路，保留。 */
    fun relocated(legs: List<Leg>, stopIds: Set<String>): List<Leg> = legs.map {
        if (it.planned != null && (it.fromStopId in stopIds || it.toStopId in stopIds)) it.copy(planned = null, note = "位置已改，待核对") else it
    }

    /**
     * 新路段的默认交通方式：远到不可能开车的默认高铁/飞机，其余自驾。
     * 只是起点——用户点路段可随时切换；缺坐标时无从判断，回落自驾。
     */
    fun defaultMode(a: Stop, b: Stop): TransportMode {
        val ca = a.coord
        val cb = b.coord
        if (ca == null || cb == null) return TransportMode.Car
        val km = Geo.haversineKm(ca, cb)
        return when {
            km > 1500 -> TransportMode.Flight
            km > 350 -> TransportMode.HighspeedRail
            else -> TransportMode.Car
        }
    }
}

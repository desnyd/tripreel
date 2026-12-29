package com.tripreel.core.domain.leg

import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode

/**
 * 路段随站序走（拖拽重排 / 增删站 / 跨天移动 / 改类型之后统一调用）。
 *
 * 为什么需要它：路段按 (from,to) 存，站点一改，旧路段就指向「不再相邻」的两站，
 * 里程、地图折线、路书会整体错位；而新加的站又永远没有路段，实测够不着它。
 *
 * 口径：路段 = 「游览链」上相邻两站之间的一次位移。链上的站 = 非住宿，且（有坐标，或景点/交通枢纽）。
 * 住宿、没坐标的餐饮轻槽位不进链——否则会往体检里程里掺不存在的位移。
 * 同一对 (from,to) 已有路段 → 原样保留（实测几何、GPS 轨迹、交通方式都不丢）；
 * 新相邻的对 → 新建待实测；不再相邻的旧路段 → 丢弃。
 */
object LegSync {

    /** 游览链：按天序+日内序排列，跨天自动衔接（中间的空天直接跳过）。 */
    fun chain(days: List<Day>, stops: List<Stop>): List<Stop> {
        val byDay = stops.groupBy { it.dayId }
        return days.sortedBy { it.index }.flatMap { d ->
            byDay[d.id].orEmpty().sortedBy { it.order }.filter(::inChain)
        }
    }

    fun inChain(s: Stop): Boolean = when {
        s.type == StayType.Hotel -> false
        s.coord != null -> true
        else -> s.type == StayType.Attraction || s.type == StayType.TransitHub
    }

    fun resync(days: List<Day>, stops: List<Stop>, legs: List<Leg>): List<Leg> {
        val existing = legs.associateBy { it.fromStopId to it.toStopId }
        val dayOf = stops.associate { it.id to it.dayId }
        return chain(days, stops).zipWithNext { a, b ->
            existing[a.id to b.id] ?: Leg(
                id = "leg-${a.id}-${b.id}",
                fromStopId = a.id,
                toStopId = b.id,
                mode = defaultMode(a, b),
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

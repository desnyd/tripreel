package com.tripreel.core.ai.draft

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Trip
import com.tripreel.core.model.Leg
import com.tripreel.core.model.PaceMode
import com.tripreel.core.model.TransportMode

/**
 * 草稿 → 领域模型转换 + POI 校验硬闸。
 * 铁律（ADR-0004）：AI 给的里程/时长只作 note 展示，绝不写入 planned —— 必须由路径 API 实测覆盖。
 */
fun interface PoiResolver {
    /** 返回高德确认存在的 POI；查不到返回 null（该站 verified=false，进入待修复清单）。 */
    suspend fun resolve(query: String, city: String?): ResolvedPoi?
}

data class ResolvedPoi(
    val poiId: String,
    val name: String,
    val coord: LatLng,
    val cityName: String?,
)

data class UnresolvedStop(
    val dayNumber: Int,
    val name: String,
)

data class ConversionResult(
    val tripSkeleton: TripSkeleton,
    /** 未过高德校验的站点，UI 必须逐条让用户改名重试或手动选点。 */
    val unresolved: List<UnresolvedStop>,
)

data class TripSkeleton(
    val name: String,
    val days: List<SkeletonDay>,
    /** 跨天/市内全部路段（planned=null，等待实测）。 */
    val legs: List<Leg>,
)

data class SkeletonDay(
    val index: Int,
    val title: String?,
    val city: String?,
    val stops: List<SkeletonStop>,
)

data class SkeletonStop(
    val localId: String,
    val order: Int,
    val name: String,
    val type: StayType,
    val coord: LatLng?,
    val amapPoiId: String?,
    val verified: Boolean,
    val startMinutes: Int?,
    val endMinutes: Int?,
    val intro: String?,
    val ticketYuan: Double?,
    val notes: String?,
)

fun parseClock(s: String?): Int? {
    if (s.isNullOrBlank()) return null
    val m = CLOCK_REGEX.matchEntire(s.trim()) ?: return null
    return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
}

private val CLOCK_REGEX = Regex("^(\\d{1,2}):(\\d{2})$")

fun mapTravelMode(raw: String?): TransportMode = when (raw?.lowercase()?.trim()) {
    "car", "drive", "driving", "self_drive", "selfdrive" -> TransportMode.Car
    "bus", "coach" -> TransportMode.Bus
    "taxi", "cab", "ride" -> TransportMode.Taxi
    "train" -> TransportMode.Train
    "highspeed", "high_speed", "highspeed_rail", "hsr", "gaotie", "高铁" -> TransportMode.HighspeedRail
    "subway", "metro", "地下铁" -> TransportMode.Subway
    "flight", "plane", "air" -> TransportMode.Flight
    "ferry", "boat", "ship" -> TransportMode.Ferry
    "cruise" -> TransportMode.Cruise
    "walk", "foot", "on_foot", "步行" -> TransportMode.Walk
    "bicycle", "bike", "cycling" -> TransportMode.Bicycle
    "rv", "campervan" -> TransportMode.Rv
    else -> TransportMode.Other
}

/**
 * 转换：每天 attractions → 已校验/未校验 Stop；travel_to_next → Leg（planned 留空等实测）。
 * 住宿/餐饮作为轻量 Stop 挂在当天尾部（地图有落点、时间轴有槽位，坐标解析失败不阻塞）。
 */
suspend fun convertDraft(
    draft: ItineraryDraft,
    tripId: String,
    resolver: PoiResolver,
): ConversionResult {
    val unresolved = mutableListOf<UnresolvedStop>()
    val days = draft.days.map { dd ->
        val stops = mutableListOf<SkeletonStop>()
        var order = 0
        dd.attractions.forEachIndexed { idx, a ->
            val resolved = resolver.resolve(a.name, dd.let { draft.destination })
            if (resolved == null) unresolved += UnresolvedStop(dd.day, a.name)
            stops += SkeletonStop(
                localId = a.id.ifBlank { "d${dd.day}a${idx + 1}" },
                order = order++,
                name = resolved?.name ?: a.name,
                type = StayType.Attraction,
                coord = resolved?.coord,
                amapPoiId = resolved?.poiId,
                verified = resolved != null,
                startMinutes = parseClock(a.startTime),
                endMinutes = parseClock(a.endTime),
                intro = a.intro.ifBlank { null },
                ticketYuan = a.ticket?.adult,
                notes = buildString {
                    a.highlightsRoute?.let { append("走法：$it；") }
                    a.parking?.let { append("停车：$it；") }
                    a.transit?.let { append("公交：$it；") }
                    a.annualPass?.let { append(if (it) "可用年卡；" else "不用年卡；") }
                }.ifBlank { null },
            )
        }
        // 餐饮轻槽位（默认不校验，用户点开可升级为已验证餐馆）
        if (dd.lunch.isNotBlank()) {
            stops += SkeletonStop("d${dd.day}lunch", order++, "午餐：${dd.lunch}", StayType.Restaurant, null, null, false, null, null, null, null,
                dd.lunchOptions.joinToString("；") { "${it.name}（${it.cuisine}${it.avgPrice?.let { p -> "，人均约${p.toInt()}元（AI估）" } ?: ""}）" }.ifBlank { null })
        }
        if (dd.dinner.isNotBlank()) {
            stops += SkeletonStop("d${dd.day}dinner", order++, "晚餐：${dd.dinner}", StayType.Restaurant, null, null, false, null, null, null, null,
                dd.dinnerOptions.joinToString("；") { "${it.name}（${it.cuisine}${it.avgPrice?.let { p -> "，人均约${p.toInt()}元（AI估）" } ?: ""}）" }.ifBlank { null })
        }
        dd.accommodation?.let { acc ->
            if (acc.area.isNotBlank()) {
                val acc0 = resolver.resolve("${draft.destination}${acc.area}", null)
                stops += SkeletonStop("d${dd.day}hotel", order++, "住：${acc.area}", StayType.Hotel, acc0?.coord, acc0?.poiId, acc0 != null, null, null, null, null, acc.type.ifBlank { null })
            }
        }
        SkeletonDay(dd.day, dd.title.ifBlank { null }, draft.destination, stops)
    }

    // Leg：同日相邻 attractions 之间（餐饮/住宿不产生实测段，避免污染体检里程）
    val legs = mutableListOf<Leg>()
    draft.days.forEachIndexed { di, dd ->
        dd.attractions.forEachIndexed { idx, a ->
            val t = a.travelToNext ?: return@forEachIndexed
            val next = dd.attractions.getOrNull(idx + 1) ?: return@forEachIndexed
            legs += Leg(
                id = "leg-$tripId-d${dd.day}-$idx",
                fromStopId = a.id.ifBlank { "d${dd.day}a${idx + 1}" },
                toStopId = next.id.ifBlank { "d${dd.day}a${idx + 2}" },
                mode = mapTravelMode(t.mode),
                planned = null,
                note = if (t.distanceKm != null || t.minutes != null) {
                    "AI预估 ${t.distanceKm?.toInt() ?: "?"}km·${t.minutes?.toInt() ?: "?"}min（待实测）"
                } else {
                    null
                },
            )
        }
        // 跨天段：本日末景点 → 次日首景点（AI 草稿没给，按 Car 兜底待实测覆盖）
        val nextDay = draft.days.getOrNull(di + 1)
        if (nextDay != null && dd.attractions.isNotEmpty() && nextDay.attractions.isNotEmpty()) {
            val last = dd.attractions.last()
            legs += Leg(
                id = "leg-$tripId-cross-${dd.day}",
                fromStopId = last.id.ifBlank { "d${dd.day}a${dd.attractions.size}" },
                toStopId = nextDay.attractions.first().id.ifBlank { "d${nextDay.day}a1" },
                mode = TransportMode.Car,
                planned = null,
                note = "跨天段，待实测",
            )
        }
    }

    val skeleton = TripSkeleton(
        name = draft.destination.ifBlank { "未命名行程" },
        days = days,
        legs = legs,
    )
    return ConversionResult(skeleton, unresolved)
}

fun TripSkeleton.toTrip(tripId: String, origin: String?, startDate: String?, pace: PaceMode, travelers: Int): Trip =
    Trip(
        id = tripId,
        name = name,
        origin = origin,
        destination = name,
        startDate = startDate,
        days = days.size,
        paceMode = pace,
        travelers = travelers,
    )

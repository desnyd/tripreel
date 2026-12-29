package com.tripreel.core.ai.draft

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Trip
import com.tripreel.core.model.TripMeta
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
    /** false = 高德有结果但名称/城市对不上：保留坐标供用户确认，不算已校验。 */
    val confident: Boolean = true,
    val openTime: String? = null,
) {
    /** 给用户看的命中名：「中山公园 · 青岛市」。 */
    val label: String get() = listOfNotNull(name, cityName?.takeIf { it.isNotBlank() }).joinToString(" · ")
}

data class UnresolvedStop(
    val dayNumber: Int,
    val name: String,
    /** 非空 = 疑似：高德找到的是这个，要用户确认；空 = 完全没找到。 */
    val foundAs: String? = null,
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
    /** 注意事项：模型 tips + 去/返程交通提示（AI 估算，以实测/购票为准）。 */
    val tips: List<String> = emptyList(),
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
    val openTime: String? = null,
    val matchedName: String? = null,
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
    selfDriving: Boolean = false,
): ConversionResult {
    @Suppress("NAME_SHADOWING")
    val draft = if (selfDriving) draft.driveOnly() else draft
    val unresolved = mutableListOf<UnresolvedStop>()
    val days = draft.days.map { dd ->
        val stops = mutableListOf<SkeletonStop>()
        var order = 0
        // 多城市：POI 在哪个城市检索由「当天所在城市」决定；沿途顺路景点可带自己的城市，
        // 否则会在当天城市里搜到同名的外地景点（或搜不到而误报未校验）
        val dayCity = dd.city.ifBlank { draft.destination }
        dd.attractions.forEachIndexed { idx, a ->
            val resolved = resolver.resolve(a.name, a.city?.takeIf { it.isNotBlank() } ?: dayCity)
            if (resolved?.confident != true) unresolved += UnresolvedStop(dd.day, a.name, resolved?.label)
            stops += SkeletonStop(
                localId = a.id.ifBlank { "d${dd.day}a${idx + 1}" },
                order = order++,
                name = a.name, // 不用高德的名字顶替：找错了地方用户也看不出来
                type = StayType.Attraction,
                coord = resolved?.coord,
                amapPoiId = resolved?.poiId,
                verified = resolved?.confident == true,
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
                openTime = resolved?.takeIf { it.confident }?.openTime,
                matchedName = resolved?.label,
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
                val acc0 = resolver.resolve("$dayCity${acc.area}", null)
                stops += SkeletonStop("d${dd.day}hotel", order++, "住：${acc.area}", StayType.Hotel, acc0?.coord, acc0?.poiId, acc0?.confident == true, null, null, null, null, acc.type.ifBlank { null }, matchedName = acc0?.label)
            }
        }
        SkeletonDay(dd.day, dd.title.ifBlank { null }, dayCity, stops)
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
        // 跨天段：本日末景点 → 次日首景点。换城当天模型会给 arrive_from_prev：
        // 用它的交通方式（高铁/飞机），否则兜底 Car；里程数字只进备注，仍待实测覆盖
        val nextDay = draft.days.getOrNull(di + 1)
        if (nextDay != null && dd.attractions.isNotEmpty() && nextDay.attractions.isNotEmpty()) {
            val last = dd.attractions.last()
            val inter = nextDay.arriveFromPrev
            legs += Leg(
                id = "leg-$tripId-cross-${dd.day}",
                fromStopId = last.id.ifBlank { "d${dd.day}a${dd.attractions.size}" },
                toStopId = nextDay.attractions.first().id.ifBlank { "d${nextDay.day}a1" },
                mode = inter?.mode?.let(::mapTravelMode)?.takeIf { it != TransportMode.Other } ?: TransportMode.Car,
                planned = null,
                note = if (inter != null && (inter.distanceKm != null || inter.minutes != null)) {
                    "城际 AI预估 ${inter.distanceKm?.toInt() ?: "?"}km·${inter.minutes?.toInt() ?: "?"}min（待实测）"
                } else {
                    "跨天段，待实测"
                },
            )
        }
    }

    val skeleton = TripSkeleton(
        name = draft.title.ifBlank { draft.destination }.ifBlank { "未命名行程" },
        days = days,
        legs = legs,
        tips = buildTips(draft),
    )
    return ConversionResult(skeleton, unresolved)
}

/** 自驾行程：模型仍写成高铁/火车/大巴的段改为自驾，其里程时长是按公共交通估的，一并丢弃。 */
private fun ItineraryDraft.driveOnly(): ItineraryDraft {
    val transit = setOf(TransportMode.HighspeedRail, TransportMode.Train, TransportMode.Bus, TransportMode.Subway)
    fun DraftTravel.drive() =
        if (mapTravelMode(mode) in transit) copy(mode = "car", distanceKm = null, minutes = null, depart = "", arrive = "") else this
    return copy(
        days = days.map { d ->
            d.copy(
                arriveFromPrev = d.arriveFromPrev?.drive(),
                attractions = d.attractions.map { a -> a.copy(travelToNext = a.travelToNext?.drive()) },
            )
        },
        originTravel = originTravel?.let { OriginTravel(it.toFirst?.drive(), it.fromLast?.drive()) },
        tips = tips.filterNot { "高铁" in it || "动车" in it || "12306" in it },
    )
}

/**
 * 注意事项 = 去程/返程交通提示 + 模型 tips（去重，限 10 条）。
 * 去/返程的数字是 AI 估算，必须明说「以实测/购票为准」，不能让用户当真。
 */
internal fun buildTips(draft: ItineraryDraft): List<String> {
    fun travelLine(prefix: String, t: DraftTravel?): String? {
        if (t == null || (t.distanceKm == null && t.minutes == null)) return null
        val figures = listOfNotNull(t.distanceKm?.let { "约${it.toInt()}公里" }, t.minutes?.let { "约${it.toInt()}分钟" })
        val clock = if (t.depart.isNotBlank() && t.arrive.isNotBlank()) "，${t.depart}→${t.arrive}" else ""
        return "$prefix：${mapTravelMode(t.mode).label} ${figures.joinToString("·")}$clock（AI估算，以实测/购票为准）"
    }
    return buildList {
        travelLine("去程", draft.originTravel?.toFirst)?.let(::add)
        travelLine("返程", draft.originTravel?.fromLast)?.let(::add)
        draft.tips.map { it.trim() }.filter { it.isNotEmpty() }.forEach(::add)
    }.distinct().take(10)
}

/**
 * @param destination 用户确认的终点；缺省沿用骨架名（兼容旧调用方）
 * @param meta 规划范围；tips 以骨架里的为准
 */
fun TripSkeleton.toTrip(
    tripId: String,
    origin: String?,
    startDate: String?,
    pace: PaceMode,
    travelers: Int,
    destination: String? = null,
    meta: TripMeta = TripMeta(),
): Trip =
    Trip(
        id = tripId,
        name = name,
        origin = origin,
        destination = destination ?: name,
        startDate = startDate,
        days = days.size,
        paceMode = pace,
        travelers = travelers,
        meta = meta.copy(tips = tips),
    )

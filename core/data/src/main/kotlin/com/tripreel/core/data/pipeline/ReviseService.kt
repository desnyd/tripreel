package com.tripreel.core.data.pipeline

import com.tripreel.core.model.formatClock
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.draft.ResolvedPoi
import com.tripreel.core.ai.draft.parseClock
import com.tripreel.core.ai.sanitizeToJson
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.checkup.ChinaHolidays
import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.domain.guide.OnTrip
import com.tripreel.core.domain.leg.LegSync
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.newId
import java.time.LocalDateTime
import kotlinx.serialization.Serializable

@Serializable
data class ReviseReply(val reply: String = "", val ops: List<ReviseOp> = emptyList(), val search: NearbyAsk? = null)

/** 模型要先查附近才能回答：what 搜什么；near = "me" 或行程里的 s 编号。 */
@Serializable
data class NearbyAsk(val what: String? = null, val near: String? = null)

/** 提问时的处境。here = 用户同意提供的当前位置；只用来在本机算距离、查高德，不把坐标发给模型。 */
class AskContext(val now: LocalDateTime, val here: LatLng? = null)

@Serializable
data class ReviseOp(
    /** add / delete / update */
    val op: String = "",
    val id: String? = null,
    val day: Int? = null,
    /** 放在哪个地点之后；"start" = 当天最前；null = 不动（新增时放末尾）。 */
    val after: String? = null,
    val name: String? = null,
    val type: String? = null,
    val start: String? = null,
    val end: String? = null,
    val intro: String? = null,
)

/** 一份待确认的修改：refs 是给模型看的短编号 → Stop.id。 */
class Revision(
    val reply: String,
    val ops: List<ReviseOp>,
    private val refs: Map<String, String>,
    private val pois: Map<Int, ResolvedPoi?>,
    private val names: Map<String, String>,
) {
    data class Change(val upserts: List<Stop>, val deleteIds: Set<String>)

    /** 给用户看的改动清单。 */
    val summary: List<String> = ops.mapNotNull { o ->
        val old = names[refs[o.id]]
        when (o.op) {
            "add" -> o.name?.let { "新增 Day ${o.day ?: "?"}：$it" + (o.start?.let { s -> " $s" } ?: "") }
            "delete" -> old?.let { "删除：$it" }
            "update" -> old?.let {
                val parts = listOfNotNull(
                    o.name?.let { n -> "改为 $n" }, o.day?.let { d -> "移到 Day $d" },
                    o.after?.takeIf { _ -> o.day == null }?.let { "调整顺序" },
                    o.start?.let { s -> "开始 $s" }, o.end?.let { e -> "结束 $e" },
                )
                if (parts.isEmpty()) null else "$it → ${parts.joinToString("，")}"
            }
            else -> null
        }
    }

    /** 按最新行程套用；指向已不存在的地点或天的操作直接忽略。 */
    fun apply(agg: TripAggregate): Change {
        val days = agg.days.associateBy { it.index }
        val lists = agg.days.associate { d -> d.id to agg.stops.filter { it.dayId == d.id }.sortedBy { it.order }.toMutableList() }
        val deleted = mutableSetOf<String>()
        fun find(id: String?) = lists.values.firstNotNullOfOrNull { l -> l.firstOrNull { it.id == id } }
        fun insert(s: Stop, after: String?) {
            val list = lists[s.dayId] ?: return
            val at = when (after) {
                // 当晚住宿和「抵达终点」仍排在最后
                null -> list.indexOfLast { it.type != StayType.Hotel && !LegSync.isArrival(it) } + 1
                "start" -> 0
                else -> list.indexOfFirst { it.id == (refs[after] ?: after) }.let { if (it < 0) list.size else it + 1 }
            }
            list.add(at, s)
        }
        ops.forEachIndexed { i, o ->
            val poi = pois[i]
            when (o.op) {
                "add" -> {
                    val day = days[o.day] ?: return@forEachIndexed
                    val name = o.name?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
                    insert(
                        Stop(
                            id = newId("${agg.trip.id}-s"), dayId = day.id, order = 0, name = name, type = stayType(o.type),
                            coord = poi?.coord, amapPoiId = poi?.poiId, verified = poi?.confident == true,
                            startMinutes = parseClock(o.start), endMinutes = parseClock(o.end), intro = o.intro,
                            openTime = poi?.takeIf { it.confident }?.openTime, matchedName = poi?.label,
                        ),
                        o.after,
                    )
                }
                "delete" -> find(refs[o.id])?.let { s -> lists[s.dayId]?.remove(s); deleted += s.id }
                "update" -> {
                    var s = find(refs[o.id]) ?: return@forEachIndexed
                    val from = lists.getValue(s.dayId)
                    val pos = from.indexOf(s)
                    val toDay = days[o.day]?.id ?: s.dayId
                    s = s.copy(
                        startMinutes = parseClock(o.start) ?: s.startMinutes,
                        endMinutes = parseClock(o.end) ?: s.endMinutes,
                        intro = o.intro ?: s.intro,
                    )
                    if (!o.name.isNullOrBlank() && o.name != s.name) {
                        s = s.copy(
                            name = o.name, coord = poi?.coord, amapPoiId = poi?.poiId, verified = poi?.confident == true,
                            openTime = poi?.takeIf { it.confident }?.openTime, matchedName = poi?.label,
                            intro = o.intro, ticketYuan = null, ticketProvenance = null, notes = null,
                        )
                    }
                    if (toDay != s.dayId || o.after != null) {
                        from.removeAt(pos)
                        insert(s.copy(dayId = toDay), o.after)
                    } else {
                        from[pos] = s
                    }
                }
            }
        }
        val old = agg.stops.associateBy { it.id }
        val upserts = lists.values.flatMap { l -> l.mapIndexed { n, s -> s.copy(order = n + 1) } }.filter { it != old[it.id] }
        return Change(upserts, deleted)
    }

    private fun stayType(raw: String?): StayType = when (raw) {
        "restaurant" -> StayType.Restaurant
        "hotel" -> StayType.Hotel
        else -> StayType.Attraction
    }
}

/** 随身问 + 改行程：模型只回增删改指令，没提到的地点（坐标、照片、手动修改）原样保留。 */
class ReviseService(private val llm: LlmProvider, private val amap: AMapClient) {

    suspend fun propose(agg: TripAggregate, history: List<String>, instruction: String, ctx: AskContext): Revision {
        val refs = LinkedHashMap<String, String>()
        val outline = buildString {
            append("行程：${agg.trip.name}，${agg.trip.travelers} 人，${agg.trip.meta.transportNote?.let { "混合交通（${it.ifBlank { "部分自驾、部分飞机高铁" }}），按段保持原方式，不要统一改成一种" } ?: "主要交通：${agg.trip.transportMode.label}"}\n")
            for (d in agg.days.sortedBy { it.index }) {
                append("Day ${d.index} ${d.date.orEmpty()} ${d.city.orEmpty()}")
                d.weather?.let { w -> append(" ${w.text} ${listOfNotNull(w.lowC, w.highC).joinToString("~")}℃" + if (w.isClimateReference) "（往年气候，非预报）" else "") }
                ChinaHolidays.trafficFactor(d.date).let { f -> if (f > 1.0) append("（节假日易堵，公路车程×$f）") }
                append("\n")
                for (s in agg.stops.filter { it.dayId == d.id }.sortedBy { it.order }) {
                    val ref = "s${refs.size + 1}"
                    refs[ref] = s.id
                    agg.legs.firstOrNull { it.toStopId == s.id }?.let { leg ->
                        val g = leg.actual ?: leg.planned
                        val min = g?.durationMin
                        val km = g?.distanceKm
                        if (min != null && km != null) append("    ↓${leg.mode.label} ${"%.1f".format(min / 60)}小时 ${km.toInt()}公里\n")
                    }
                    append("  $ref ${clock(s.startMinutes)}-${clock(s.endMinutes)} ${s.name}\n")
                }
            }
        }
        val user = buildString {
            append(outline)
            append("出发地：${agg.trip.origin.orEmpty()}；终点：${agg.trip.destination.orEmpty()}（最后一天必须到达）\n")
            append("作息：每天最早 ${formatClock(agg.trip.meta.dayStart)} 出发")
            agg.trip.meta.dayEnd?.let { append("，最晚 ${formatClock(it)} 到达住宿或终点（硬性要求）") }
            append("\n")
            agg.trip.meta.requirement?.toString()?.takeIf { it.isNotBlank() }?.let { append("用户最初的要求：$it\n") }
            append(situation(agg, refs, ctx))
            if (history.isNotEmpty()) append("之前的对话（已应用的修改已反映在上面的行程里）：\n${history.takeLast(10).joinToString("\n")}\n")
            append("用户现在说：$instruction\n请按 JSON 格式输出。")
        }
        val found = mutableListOf<AmapPoi>()
        var lookups = ""
        var parsed = ask(user)
        repeat(MAX_LOOKUPS) { n ->
            val q = parsed.search?.takeIf { !it.what.isNullOrBlank() } ?: return@repeat
            lookups += lookup(q, agg, refs, ctx, found)
            parsed = ask(user + lookups + if (n == MAX_LOOKUPS - 1) "\n不能再查了，search 填 null，直接回答。" else "\n请据此回答。")
        }
        val cityOfDay = agg.days.associate { it.index to (it.city ?: agg.trip.destination) }
        val dayIndexOfStop = agg.stops.associate { s -> s.id to agg.days.firstOrNull { it.id == s.dayId }?.index }
        val pois = parsed.ops.mapIndexed { i, o ->
            val name = o.name?.takeIf { it.isNotBlank() }
            // 刚查到的店直接用查到的位置，重新按名字搜可能搜到别的分店
            val near = found.firstOrNull { it.name == name }?.let { ResolvedPoi(it.id, it.name, it.location, it.cityName, openTime = it.openTime) }
            i to (near ?: name?.let { n -> softly { amap.findPoi(n, cityOfDay[o.day ?: dayIndexOfStop[refs[o.id]]]) } })
        }.toMap()
        return Revision(parsed.reply, parsed.ops, refs, pois, agg.stops.associate { it.id to it.name })
    }

    private suspend fun ask(user: String): ReviseReply =
        ItineraryDraftService.JSON.decodeFromString(sanitizeToJson(llm.completeJson(system = SYSTEM, user = user)))

    /** 现在几点、行程走到第几天、离哪些地点多远。 */
    private fun situation(agg: TripAggregate, refs: Map<String, String>, ctx: AskContext): String = buildString {
        append("现在：${ctx.now.toLocalDate()} ${clock(ctx.now.hour * 60 + ctx.now.minute)}")
        val today = OnTrip.today(agg.trip, agg.days, ctx.now.toLocalDate())
        append(if (today != null) "，今天是 Day ${today.index}\n" else "，不在行程日期内\n")
        if (ctx.here == null) {
            append("用户位置：未知\n")
        } else {
            val byId = agg.stops.associateBy { it.id }
            val near = refs.mapNotNull { (ref, id) -> byId[id]?.let { s -> s.coord?.let { Triple(ref, s.name, Geo.haversineKm(ctx.here, it)) } } }
                .sortedBy { it.third }.take(3)
            append("用户位置：已知（可用 near=me 查附近）")
            if (near.isNotEmpty()) append("，直线距离 " + near.joinToString("、") { "${it.first} ${it.second} ${"%.1f".format(it.third)}km" })
            append("\n")
        }
    }

    private suspend fun lookup(q: NearbyAsk, agg: TripAggregate, refs: Map<String, String>, ctx: AskContext, found: MutableList<AmapPoi>): String {
        val stop = agg.stops.firstOrNull { it.id == refs[q.near] }
        val center = if (stop != null) stop.coord else ctx.here
        val head = "\n查「${stop?.name ?: "用户当前位置"}」附近的「${q.what}」："
        if (center == null) return head + "不知道位置，没法查。"
        val hits = softly { amap.searchNearby(center, keywords = q.what, limit = 10) } ?: return head + "查询失败（没网或没配高德 Key）。"
        found += hits
        if (hits.isEmpty()) return head + "3 公里内没有。"
        return head + hits.joinToString("") { p ->
            "\n- " + listOfNotNull(
                p.name, p.distanceM?.let { "${it}米" }, p.rating?.let { "评分$it" }, p.avgPrice?.let { "人均${it.toInt()}元" },
                p.openTime?.let { "营业$it" }, p.address,
            ).joinToString("，")
        }
    }

    private fun clock(m: Int?) = m?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "?"

    private companion object {
        const val MAX_LOOKUPS = 2

        const val SYSTEM = "你是用户的随身旅行助手：回答路上的问题，也能直接修改行程。只输出纯JSON，不要代码围栏。\n" +
            """结构：{"reply":"","ops":[{"op":"add","day":1,"after":null,"name":"","type":"attraction","start":"HH:MM","end":"HH:MM","intro":""},{"op":"delete","id":"s2"},{"op":"update","id":"s3","day":null,"after":null,"name":null,"start":null,"end":null}],"search":null}""" + "\n" +
            "需要知道附近有什么（吃饭、厕所、停车、室内去处等）时，先只填 search：{\"what\":\"搜索词，如 云南菜\",\"near\":\"me 或 s 编号\"}，系统查到后会再问你一次；" +
            "用户位置未知就用最相关地点的 s 编号。推荐附近的店只能从查询结果里选，不许凭记忆编店名、距离、价格。\n" +
            "规则：只输出需要改动的操作；id 用行程里的 s 编号；after 填某个 s 编号表示放在它后面，填 start 表示当天最前，null 表示不调整位置（add 时放当天末尾）；" +
            "update 里不改的字段填 null；name 用可地图检索的正式地名；改动后注意顺延同一天其他地点的时间。" +
            "改行程时要通盘考虑全部天数，不要只改一天：增删一个地点后，按地理顺路重新分配后面各天的地点（用 update 的 day/after 跨天移动）并调整时间；" +
            "优先保住各地的精华景点，实在排不下才删次要的并在 reply 里说明；每天车程尽量均衡、不超过5小时；尽量不在天黑后开车（19:30 前结束路程），夜景类景点除外；" +
            "「从…出发」「抵达…」是起终点，不要删改。" +
            "reply 用简短中文回答或说明你做了什么，可结合现在时间、天气和距离，拿不准就直说；用户只是提问时 ops 为空数组，但如果建议去某个新地方，可以同时给出 ops 让用户一键采纳；要求增减天数/改交通方式时，ops 为空并说明需手动操作。"
    }
}

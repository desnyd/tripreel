package com.tripreel.core.ai.brief

import com.tripreel.core.model.parseClock
import com.tripreel.core.model.formatClock
import com.tripreel.core.model.DEFAULT_DAY_START
import com.tripreel.core.model.PaceMode
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 要游览的城市；days=null 表示由 AI 按顺路与景点密度分配天数。 */
@Serializable
data class CityVisit(val name: String, val days: Int? = null)

/**
 * 出行需求简报——「一句话 / 对话修改 / 手填卡片」三个入口的唯一汇合点，用户确认后才进起草管线。
 *
 * 路线语义：origin 出发点 →（via 途经/想玩的城市，按游览顺序）→ destination 终点。
 * originHasStops / destinationHasStops 决定起终点城市里是否真的排景点：
 * 上海→北京，上海只是出发点；「玩完回上海」，终点上海只是返程。
 */
@Serializable
data class TripBrief(
    val origin: String = "",
    val destination: String = "",
    val via: List<CityVisit> = emptyList(),
    val originHasStops: Boolean = false,
    val destinationHasStops: Boolean = true,
    /** 城市之间的路上顺路安排景点（「包括沿途」）。 */
    val alongRoute: Boolean = false,
    val days: Int = 0,
    /** yyyy-MM-dd；null = 日期未定。 */
    val startDate: String? = null,
    val travelers: Int = 2,
    val pace: PaceMode = PaceMode.Normal,
    val foodie: Boolean = false,
    val selfDriving: Boolean = false,
    /** 混合交通：一部分飞机/高铁，一部分租车自驾；此时 selfDriving=false。 */
    val mixedTransport: Boolean = false,
    /** 混合交通怎么组合，用户原话。 */
    val transportNote: String = "",
    /** 每天最早出发时间 HH:mm。 */
    val departTime: String = "08:00",
    /** 每天最晚到达时间 HH:mm；空 = 不限。 */
    val arriveBy: String = "",
    val preferences: String = "",
    val avoid: List<String> = emptyList(),
    /** 用户第一句原话，行程里留档。 */
    val requirement: String? = null,
)

/** 界面被系统回收时把简报存成文字。旧版本存的看不懂就从空简报开始。 */
object TripBriefJson {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(b: TripBrief): String = json.encodeToString(b)
    fun decode(s: String): TripBrief = runCatching { json.decodeFromString<TripBrief>(s) }.getOrDefault(TripBrief())
}

/** 一轮对话的产出：给用户看的回复、更新后的简报、规范化时发现的问题（要让用户看见，不静默改）。 */
data class BriefTurn(val brief: TripBrief, val reply: String, val warnings: List<String>)

object BriefRules {

    private const val MAX_VIA = 8
    private const val MAX_DAYS = 30
    private const val MAX_NAME = 30

    /** 真正要安排景点的城市，按游览顺序：[起点] + 途经 + [终点]；相邻同名合并（保留带天数的那个）。 */
    fun visitPlan(b: TripBrief): List<CityVisit> {
        val out = ArrayList<CityVisit>()
        fun add(v: CityVisit) {
            if (v.name.isBlank()) return
            val last = out.lastOrNull()
            when {
                last == null || last.name != v.name -> out += v
                last.days == null && v.days != null -> out[out.lastIndex] = v
            }
        }
        if (b.originHasStops) add(CityVisit(b.origin))
        b.via.forEach(::add)
        if (b.destinationHasStops) add(CityVisit(b.destination))
        return out
    }

    /** 能否生成：null = 可以；否则是要给用户看的原因。 */
    fun blocker(b: TripBrief): String? = when {
        b.destination.isBlank() && b.via.isEmpty() -> "还没有目的地"
        b.days < 1 -> "还没有天数"
        b.travelers < 1 -> "还没有人数"
        visitPlan(b).isEmpty() -> "起点、终点都设为「不安排景点」且没有途经城市，没有可规划的地方"
        else -> null
    }

    /**
     * 确定性摘要：用户确认的是这份由代码按真实参数写出的文字，而不是模型的复述，
     * 这样「确认」和「实际发给起草管线的参数」不会出现偏差。
     */
    fun summary(b: TripBrief): String = buildString {
        val route = buildString {
            if (b.origin.isNotBlank()) append(b.origin).append(if (b.originHasStops) "（出发并游玩）" else "（仅出发）")
            for (v in b.via) {
                if (isNotEmpty()) append(" → ")
                append(v.name)
                v.days?.let { append("（${it}天）") }
            }
            if (b.destination.isNotBlank()) {
                if (isNotEmpty()) append(" → ")
                append(b.destination)
                if (!b.destinationHasStops) append("（仅到达，不安排景点）")
            }
        }
        append("路线：").append(route.ifBlank { "未定" })
        append("\n时间：").append(if (b.days > 0) "${b.days} 天" else "天数未定")
        append(if (b.startDate != null) "，${b.startDate} 出发" else "，出发日期未定")
        val pace = when (b.pace) {
            PaceMode.Leisure -> "休闲"
            PaceMode.Normal -> "正常"
            PaceMode.Blitz -> "特种兵"
        }
        append("\n同行：").append(if (b.travelers > 0) "${b.travelers} 人" else "人数未定").append(" · 节奏$pace")
        if (b.selfDriving) append(" · 自驾")
        if (b.mixedTransport) append(" · 混合交通")
        if (b.mixedTransport && b.transportNote.isNotBlank()) append("（${b.transportNote}）")
        if (b.foodie) append(" · 美食优先")
        append("\n作息：${b.departTime} 出发").append(if (b.arriveBy.isBlank()) "" else "，每天 ${b.arriveBy} 前到达")
        if (b.alongRoute) append("\n沿途：顺路安排景点")
        if (b.preferences.isNotBlank()) append("\n偏好：${b.preferences}")
        if (b.avoid.isNotEmpty()) append("\n不想去：${b.avoid.joinToString("、")}")
    }

    /**
     * 规范化：裁掉脏值，并把「改了什么、为什么」收进 warnings（不静默改）。
     * 过去的日期按「用户/模型写错年份」处理：清空并提示，不原样带进行程。
     */
    fun normalize(raw: TripBrief, today: LocalDate): Pair<TripBrief, List<String>> {
        val warnings = ArrayList<String>()
        val origin = raw.origin.trim().take(MAX_NAME)
        val destination = raw.destination.trim().take(MAX_NAME)

        val seen = HashSet<String>()
        val via = ArrayList<CityVisit>()
        for (v in raw.via) {
            val name = v.name.trim().take(MAX_NAME)
            when {
                name.isBlank() -> Unit
                name == origin || name == destination ->
                    warnings += "「$name」是起点/终点，已从途经城市里移除（用开关决定起终点是否安排景点）"
                !seen.add(name) -> warnings += "途经城市「$name」重复了，已合并"
                else -> via += CityVisit(name, v.days?.takeIf { it in 1..MAX_DAYS })
            }
        }
        if (via.size > MAX_VIA) {
            warnings += "途经城市最多 $MAX_VIA 个，已保留前 $MAX_VIA 个"
            while (via.size > MAX_VIA) via.removeAt(via.lastIndex)
        }

        var days = raw.days
        if (days > MAX_DAYS) {
            warnings += "天数最多 $MAX_DAYS 天，已按 $MAX_DAYS 天处理"
            days = MAX_DAYS
        }
        val fixed = via.sumOf { it.days ?: 0 }
        if (via.isNotEmpty() && via.all { it.days != null } && fixed > days) {
            warnings += "各城市天数合计 $fixed 天，超过总天数 $days，已把总天数调为 $fixed"
            days = fixed
        }

        val date = raw.startDate?.trim()?.takeIf { it.isNotEmpty() }?.let { s ->
            val d = runCatching { LocalDate.parse(s) }.getOrNull()
            when {
                d == null -> { warnings += "出发日期「$s」格式无法识别，已留空"; null }
                d.isBefore(today) -> { warnings += "出发日期 $s 已经过去，已留空（请重新选择）"; null }
                else -> d.toString()
            }
        }

        fun clock(s: String, label: String): String? {
            if (s.isBlank()) return null
            val m = parseClock(s)
            if (m == null) warnings += "$label「$s」格式无法识别，已忽略"
            return m?.let(::formatClock)
        }
        val departTime = clock(raw.departTime, "出发时间") ?: formatClock(DEFAULT_DAY_START)
        var arriveBy = clock(raw.arriveBy, "最晚到达时间").orEmpty()
        if (arriveBy.isNotEmpty() && arriveBy <= departTime) {
            warnings += "最晚到达 $arriveBy 不晚于出发时间 $departTime，已忽略"
            arriveBy = ""
        }

        val brief = raw.copy(
            departTime = departTime,
            arriveBy = arriveBy,
            origin = origin,
            destination = destination,
            via = via,
            days = days.coerceAtLeast(0),
            startDate = date,
            travelers = raw.travelers.coerceIn(0, 20), // 0 = 未填（blocker 拦下，不偷偷补 1）
            preferences = raw.preferences.trim().take(300),
            selfDriving = raw.selfDriving && !raw.mixedTransport,
            transportNote = raw.transportNote.take(200),
            avoid = raw.avoid.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(10),
        )
        return brief to warnings
    }
}

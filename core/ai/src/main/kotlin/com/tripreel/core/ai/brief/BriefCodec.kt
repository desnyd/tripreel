package com.tripreel.core.ai.brief

import com.tripreel.core.ai.AiParseException
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.sanitizeToJson
import com.tripreel.core.model.PaceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.time.LocalDate

/**
 * 简报 ↔ 模型 JSON（snake_case）。
 * 解析刻意宽容：小模型常把数字写成字符串、via 写成字符串数组、布尔写成「是」。
 * 约定：字段缺失或 null = 保持当前值；字符串字段给空串 = 清空（用于「日期还没定」）。
 */
object BriefCodec {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 发给模型的「当前需求」：必须和模型输出用同一套键，否则它会困惑并丢字段。 */
    fun toWire(b: TripBrief): JsonObject = buildJsonObject {
        put("origin", b.origin)
        put("destination", b.destination)
        put("via", buildJsonArray {
            for (v in b.via) add(buildJsonObject {
                put("name", v.name)
                if (v.days != null) put("days", v.days) else put("days", JsonNull)
            })
        })
        put("origin_has_stops", b.originHasStops)
        put("destination_has_stops", b.destinationHasStops)
        put("along_route", b.alongRoute)
        put("days", b.days)
        put("start_date", b.startDate ?: "")
        put("travelers", b.travelers)
        put("pace", b.pace.name.lowercase())
        put("foodie", b.foodie)
        put("self_driving", b.selfDriving)
        put("mixed_transport", b.mixedTransport)
        put("transport_note", b.transportNote)
        put("depart_time", b.departTime)
        put("arrive_by", b.arriveBy)
        put("preferences", b.preferences)
        put("avoid", buildJsonArray { b.avoid.forEach { add(JsonPrimitive(it)) } })
    }

    /** 返回 (reply, 新简报)。输出根本不是 JSON 对象时抛 AiParseException。 */
    fun parseTurn(raw: String, base: TripBrief): Pair<String, TripBrief> {
        val parsed: JsonElement = try {
            json.parseToJsonElement(sanitizeToJson(raw))
        } catch (e: Exception) {
            throw AiParseException("需求解析失败：${e.message?.take(80)}")
        }
        val root = parsed as? JsonObject ?: throw AiParseException("需求解析失败：不是 JSON 对象")
        val reply = text(root, "reply").orEmpty()
        // 容错：有的模型把字段直接铺在顶层，不包 "brief"
        val fields = root["brief"] as? JsonObject ?: root
        return reply to merge(fields, base)
    }

    private fun text(o: JsonObject, key: String): String? {
        val p = o[key] as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return p.contentOrNull?.trim()
    }

    private fun int(o: JsonObject, key: String): Int? {
        val s = text(o, key) ?: return null
        return s.toIntOrNull() ?: s.toDoubleOrNull()?.toInt()
    }

    private fun bool(o: JsonObject, key: String): Boolean? = when (text(o, key)?.lowercase()) {
        "true", "是", "yes" -> true
        "false", "否", "no" -> false
        else -> null
    }

    private fun merge(o: JsonObject, base: TripBrief): TripBrief {
        val via = (o["via"] as? JsonArray)?.mapNotNull(::visit) ?: base.via
        val avoid = when (val a = o["avoid"]) {
            is JsonArray -> a.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            is JsonPrimitive -> a.contentOrNull?.split('，', ',', '、')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: base.avoid
            else -> base.avoid
        }
        return base.copy(
            origin = text(o, "origin") ?: base.origin,
            destination = text(o, "destination") ?: base.destination,
            via = via,
            originHasStops = bool(o, "origin_has_stops") ?: base.originHasStops,
            destinationHasStops = bool(o, "destination_has_stops") ?: base.destinationHasStops,
            alongRoute = bool(o, "along_route") ?: base.alongRoute,
            days = int(o, "days") ?: base.days,
            startDate = startDate(o, base),
            travelers = int(o, "travelers") ?: base.travelers,
            pace = text(o, "pace")?.let(::pace) ?: base.pace,
            foodie = bool(o, "foodie") ?: base.foodie,
            selfDriving = bool(o, "self_driving") ?: base.selfDriving,
            mixedTransport = bool(o, "mixed_transport") ?: base.mixedTransport,
            transportNote = text(o, "transport_note") ?: base.transportNote,
            departTime = text(o, "depart_time") ?: base.departTime,
            arriveBy = text(o, "arrive_by") ?: base.arriveBy,
            preferences = text(o, "preferences") ?: base.preferences,
            avoid = avoid,
        )
    }

    /** 键缺失或 null → 保持；空串 → 清空（用户说「日期还没定」）；其余原样交给规范化去校验。 */
    private fun startDate(o: JsonObject, base: TripBrief): String? {
        if (!o.containsKey("start_date")) return base.startDate
        val s = text(o, "start_date") ?: return base.startDate
        return s.ifEmpty { null }
    }

    private fun visit(e: JsonElement): CityVisit? = when (e) {
        is JsonPrimitive -> e.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { CityVisit(it) }
        is JsonObject -> text(e, "name")?.takeIf { it.isNotEmpty() }?.let { CityVisit(it, int(e, "days")) }
        else -> null
    }

    private fun pace(s: String): PaceMode? = when (s.lowercase()) {
        "leisure", "relaxed", "休闲", "悠闲" -> PaceMode.Leisure
        "normal", "正常", "适中" -> PaceMode.Normal
        "blitz", "特种兵", "紧凑" -> PaceMode.Blitz
        else -> null
    }
}

object BriefPrompts {

    fun system(today: LocalDate): String = buildString {
        append("你是资深中文旅行规划助手，正在和用户确认出行需求。只输出纯JSON，不要markdown围栏；字符串里禁止ASCII双引号，需要引用时用「」。\n")
        append("今天是${today}。任务：结合「当前需求」与用户这句话，输出更新后的完整需求，以及给用户的回复。\n")
        append("规则：\n")
        append("1. 只改用户这次提到的内容，其余字段原样保留当前值；用户没说的信息绝不编造（出发日期未知就填空串）。\n")
        append("2. origin 默认只是出发点，origin_has_stops=false；只有用户明确要在起点城市玩（如「先在上海玩一天再去…」）才为true。\n")
        append("3. destination 是终点。要去玩的目的地 destination_has_stops=true；终点只是返程/回家/中转（「最后回上海」「玩完飞回北京」）时为false。\n")
        append("4. via 是用户想去的途经/游览城市，按合理游览顺序排：用户给了顺序就照用户的，没给就按地理顺路排、避免走回头路。")
        append("每项{\"name\":城市,\"days\":用户指定的天数或null}。起点终点不要重复放进via。\n")
        append("5. 说了「沿途」「顺路」「路上」要玩 → along_route=true。\n")
        append("6. 「N天」→days；「周末」=2天；「五一」「国庆」「春节」等按常识推出start_date（YYYY-MM-DD，必须晚于今天）。\n")
        append("7. pace 只能是 leisure（悠闲/带老人小孩/不赶）| normal | blitz（特种兵/打卡/赶）。\n")
        append("8. reply：2-4句中文。先用一句话复述你对路线和重点的理解；再列出真正影响行程且还没确定的点（最多3个，用问句，如出发日期、几个人、是否自驾）；")
        append("全都清楚就说「需求清楚了，确认后我就开始规划」。不要寒暄，不要把整张表再念一遍。\n")
        append("9. 全程自驾→self_driving=true；全程公共交通→两个都false；部分路段自驾、部分飞机/高铁（如飞过去租车玩几天再高铁走）→mixed_transport=true、self_driving=false，并把组合方式写进transport_note。\n")
        append("10. 用户说美食是重点/爱吃/想吃遍当地 → foodie=true。\n")
        append("11. depart_time=每天最早出发时间（HH:MM，默认08:00）；arrive_by=每天最晚到达时间（HH:MM，没说填空串）。用户说「早上9点出发」「晚上8点前到」就填。\n")
        append("JSON结构：")
        append("""{"reply":"","brief":{"origin":"","destination":"","via":[{"name":"","days":null}],"origin_has_stops":false,"destination_has_stops":true,"along_route":false,"days":3,"start_date":"","travelers":2,"pace":"normal","foodie":false,"self_driving":false,"mixed_transport":false,"transport_note":"","depart_time":"08:00","arrive_by":"","preferences":"","avoid":[]}}""")
    }

    fun user(current: TripBrief, userText: String): String =
        "当前需求：${BriefCodec.toWire(current)}\n用户说：$userText"
}

/**
 * 对话一轮：用户一句话（首轮是完整描述，之后是修改意见）→ 新简报 + 回复。
 * 解析失败自动带修复指令重试一次（ADR-0004 规则3），再失败抛异常，简报保持不变由调用方处理。
 */
suspend fun reviseBrief(
    llm: LlmProvider,
    current: TripBrief,
    userText: String,
    today: LocalDate = LocalDate.now(),
): BriefTurn {
    val system = BriefPrompts.system(today)
    val user = BriefPrompts.user(current, userText)
    val first = llm.completeJson(system, user, maxTokens = 1500, temperature = 0.2)
    val (reply, merged) = try {
        BriefCodec.parseTurn(first, current)
    } catch (e: Exception) {
        val second = llm.completeJson(
            system,
            user + "\n\n【重要】你上一次的输出无法解析（${e.message?.take(80)}）。这次只输出符合结构的纯JSON。",
            maxTokens = 1500, temperature = 0.1,
        )
        BriefCodec.parseTurn(second, current)
    }
    // 原话只记第一句：后面的修改意见是「改」，不是需求本身
    val withOriginal = if (merged.requirement == null) merged.copy(requirement = userText.trim().take(500)) else merged
    val (brief, warnings) = BriefRules.normalize(withOriginal, today)
    return BriefTurn(brief, reply.ifBlank { "已更新需求，请核对下方卡片。" }, warnings)
}

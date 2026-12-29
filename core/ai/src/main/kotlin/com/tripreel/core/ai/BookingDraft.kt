package com.tripreel.core.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 订单截图识别结果；看不清的字段为 null，由用户核对后才保存。 */
@Serializable
data class BookingDraft(
    /** Hotel / Transport / Ticket / Other */
    val kind: String? = null,
    val title: String? = null,
    val date: String? = null,
    @SerialName("end_date") val endDate: String? = null,
    val time: String? = null,
    val code: String? = null,
    val note: String? = null,
)

private val bookingJson = Json { ignoreUnknownKeys = true }

private const val BOOKING_SYSTEM =
    "你是旅行订单录入助手。输入是酒店/车票/机票/门票的订单或预约截图。只输出纯JSON，看不清或没有的字段填 null，绝不编造。\n" +
        """结构：{"kind":"Hotel|Transport|Ticket|Other","title":"","date":"yyyy-MM-dd","end_date":"yyyy-MM-dd","time":"HH:MM","code":"","note":""}""" + "\n" +
        "规则：title 是酒店名、景点名，或「车次/航班 出发站→到达站」；date 是入住/出发/入园日期，截图没写年份时按给出的行程日期推断；" +
        "end_date 只在住宿时填退房日；time 是出发或入园时间，住宿填 null；code 是订单号、取票号或预约码；" +
        "note 放座位、房型、检票口、集合地点等到场要用的信息。不要输出姓名、身份证号、手机号。"

suspend fun generateBooking(llm: LlmProvider, imageBase64: String, tripStart: String?): BookingDraft {
    val raw = llm.completeJson(BOOKING_SYSTEM, "行程出发日期：${tripStart ?: "未知"}。识别这张订单。", imageBlocks = listOf(imageBase64), maxTokens = 512)
    return bookingJson.decodeFromString(sanitizeToJson(raw))
}

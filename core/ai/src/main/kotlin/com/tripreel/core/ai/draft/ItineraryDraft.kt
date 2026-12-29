package com.tripreel.core.ai.draft

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * AI 起草的严格 JSON 行程草稿 —— 移植自旧项目 prompt_builder_web.py 的实战 schema，
 * 字段名保持 snake_case（@SerialName），模型输出直接对上。
 */
@Serializable
data class ItineraryDraft(
    /** 行程标题，如「上海→苏州·3日」；空则回落 destination。 */
    @SerialName("title") val title: String = "",
    @SerialName("destination") val destination: String = "",
    @SerialName("days") val days: List<DraftDay> = emptyList(),
    @SerialName("origin_travel") val originTravel: OriginTravel? = null,
    @SerialName("tips") val tips: List<String> = emptyList(),
)

@Serializable
data class DraftDay(
    @SerialName("day") val day: Int = 0,
    /** 当天主要所在（过夜）城市；多城市行程必填，空则回落 destination。 */
    @SerialName("city") val city: String = "",
    /** 换城当天：从上一天所在城市到本天首站的城际交通，其交通方式决定跨天路段的载具。 */
    @SerialName("arrive_from_prev") val arriveFromPrev: DraftTravel? = null,
    @SerialName("title") val title: String = "",
    @SerialName("attractions") val attractions: List<DraftAttraction> = emptyList(),
    @SerialName("lunch") val lunch: String = "",
    @SerialName("lunch_options") val lunchOptions: List<RestaurantPick> = emptyList(),
    @SerialName("dinner") val dinner: String = "",
    @SerialName("dinner_options") val dinnerOptions: List<RestaurantPick> = emptyList(),
    @SerialName("accommodation") val accommodation: DraftAccommodation? = null,
)

@Serializable
data class DraftAttraction(
    @SerialName("id") val id: String = "",
    @SerialName("name") val name: String = "",
    /** 景点所在城市；仅当与当天城市不同（沿途顺路景点）时才有值，高德 citylimit 据此检索。 */
    @SerialName("city") val city: String? = null,
    /** "HH:MM"，当日 24h。 */
    @SerialName("start_time") val startTime: String = "",
    @SerialName("end_time") val endTime: String = "",
    @SerialName("intro") val intro: String = "",
    /** 亮点走法，如「东门进→木府→五一街」。 */
    @SerialName("highlights_route") val highlightsRoute: String? = null,
    @SerialName("ticket") val ticket: DraftTicket? = null,
    /** 是否可用城市年卡/通票；模型不确定时必须为 null，绝不猜测。 */
    @SerialName("annual_pass") val annualPass: Boolean? = null,
    /** 自驾提示（停车场），非自驾为 null。 */
    @SerialName("parking") val parking: String? = null,
    /** 公共交通提示。 */
    @SerialName("transit") val transit: String? = null,
    @SerialName("travel_to_next") val travelToNext: DraftTravel? = null,
)

@Serializable
data class DraftTicket(
    @SerialName("adult") val adult: Double? = null,
    /** null = 儿童免费；数值 = 儿童票价。 */
    @SerialName("child") val child: Double? = null,
)

@Serializable
data class DraftTravel(
    /** 下一站名（末景点为 null）。 */
    @SerialName("name") val name: String? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("minutes") val minutes: Double? = null,
    @SerialName("depart") val depart: String = "",
    @SerialName("arrive") val arrive: String = "",
    /** car/bus/train/highspeed/foot…，映射到 TransportMode。 */
    @SerialName("mode") val mode: String? = null,
)

@Serializable
data class DraftAccommodation(
    @SerialName("area") val area: String = "",
    @SerialName("type") val type: String = "",
)

@Serializable
data class RestaurantPick(
    @SerialName("name") val name: String = "",
    @SerialName("cuisine") val cuisine: String = "",
    @SerialName("avg_price") val avgPrice: Double? = null,
    /** 3.0–5.0；无把握必须 null。 */
    @SerialName("dianping_rating") val dianpingRating: Double? = null,
    @SerialName("distance_note") val distanceNote: String = "",
)

@Serializable
data class OriginTravel(
    @SerialName("to_first") val toFirst: DraftTravel? = null,
    @SerialName("from_last") val fromLast: DraftTravel? = null,
)

package com.tripreel.core.ai.draft

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 要查「气候参考」的 (城市, 日期)；调用方负责先按 (城市, 日期) 去重。 */
data class ClimateQuery(val city: String, val date: String)

/**
 * 模型给出的某地某日典型气候——是气候常态，不是天气预报。
 * 温度无把握时必须为 null：宁缺勿编，下游穿衣规则对 null 友好。
 */
@Serializable
data class ClimateEntry(
    @SerialName("city") val city: String = "",
    @SerialName("date") val date: String = "",
    @SerialName("text") val text: String = "",
    @SerialName("low") val low: Int? = null,
    @SerialName("high") val high: Int? = null,
)

@Serializable
data class ClimateDraft(
    @SerialName("days") val days: List<ClimateEntry> = emptyList(),
    /** 与这些地点/季节强相关的注意事项（雨季、台风、严寒、高原、雾雪路况…）。 */
    @SerialName("notes") val notes: List<String> = emptyList(),
)

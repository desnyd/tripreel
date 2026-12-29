package com.tripreel.core.ai

import com.tripreel.core.ai.prompt.ItineraryPrompts
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一个地点的介绍和简短攻略。模型不认识这个地方时 known=false，其余留空。 */
@Serializable
data class SpotGuide(
    val known: Boolean = true,
    val intro: String = "",
    val highlights: List<String> = emptyList(),
    /** 经典玩法，按先后顺序。 */
    val route: List<String> = emptyList(),
    val duration: String = "",
    @SerialName("best_time") val bestTime: String = "",
    val tips: List<String> = emptyList(),
) {
    val usable: Boolean get() = known && intro.isNotBlank()

    fun encode(): String = guideJson.encodeToString(this)

    companion object {
        fun decode(text: String): SpotGuide? = runCatching { guideJson.decodeFromString<SpotGuide>(text) }.getOrNull()
    }
}

// 模型常把没把握的字段写成 null：按默认值处理，不让整篇作废
private val guideJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

suspend fun generateSpotGuide(llm: LlmProvider, name: String, city: String?, kind: String): SpotGuide {
    val user = "地点：$name\n所在城市：${city?.takeIf { it.isNotBlank() } ?: "未知"}\n类型：$kind"
    val raw = llm.completeJson(ItineraryPrompts.SPOT_GUIDE_SYSTEM, user, maxTokens = 2048, temperature = 0.3)
    val guide = guideJson.decodeFromString<SpotGuide>(sanitizeToJson(raw))
    if (guide.known && guide.intro.isBlank()) throw AiParseException("AI 没有给出介绍")
    return guide
}

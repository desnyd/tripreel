package com.tripreel.core.ai

import com.tripreel.core.ai.draft.CaptionDraft
import com.tripreel.core.ai.draft.ClimateDraft
import com.tripreel.core.ai.draft.ClimateQuery
import com.tripreel.core.ai.draft.CopyPasteDraft
import com.tripreel.core.ai.draft.PackingDraft
import com.tripreel.core.ai.prompt.ItineraryPrompts
import kotlinx.serialization.json.Json

private val aiJson = Json { ignoreUnknownKeys = true }

/**
 * 薄用例（纯 LLM 侧，可 JVM 单测）：解析失败抛 AiParseException，持久化留给上层。
 */
class AiParseException(message: String) : Exception(message)

/** 抄作业：粘贴文本（可附截图 base64）→ POI 清单。 */
suspend fun generateCopyPaste(llm: LlmProvider, text: String, imageBase64: List<String> = emptyList()): CopyPasteDraft {
    val raw = llm.completeJson(ItineraryPrompts.COPY_PASTE_SYSTEM, text, imageBlocks = imageBase64)
    return aiJson.decodeFromString(sanitizeToJson(raw))
}

/**
 * 气候参考：高德预报窗口（约 4 天）之外的日期，让模型给「典型气温范围」。
 * 解析宽容（缺条目不报错，调用方按 city+date 对号入座）；整体不是 JSON 才抛异常。
 */
suspend fun generateClimate(llm: LlmProvider, queries: List<ClimateQuery>): ClimateDraft {
    require(queries.isNotEmpty()) { "没有要查询的日期" }
    val raw = llm.completeJson(
        ItineraryPrompts.CLIMATE_SYSTEM,
        queries.joinToString("\n") { "${it.city}｜${it.date}" },
        maxTokens = 2048,
        temperature = 0.1,
    )
    return aiJson.decodeFromString(sanitizeToJson(raw))
}

/** 打包清单：行程摘要文本 → 条目。 */
suspend fun generatePacking(llm: LlmProvider, tripSummary: String): PackingDraft {
    val raw = llm.completeJson(ItineraryPrompts.PACKING_SYSTEM, tripSummary)
    val draft = aiJson.decodeFromString<PackingDraft>(sanitizeToJson(raw))
    if (draft.items.isEmpty()) throw AiParseException("打包清单为空")
    return draft
}

/** M2：照片配文。 */
suspend fun generateCaption(llm: LlmProvider, placeName: String?, imageBase64: String): CaptionDraft {
    val raw = llm.completeJson(ItineraryPrompts.CAPTION_SYSTEM, placeName ?: "", imageBlocks = listOf(imageBase64), maxTokens = 512)
    return aiJson.decodeFromString(sanitizeToJson(raw))
}

/** 台账 v2：小票/账单截图 → 金额/币种/类别/日期/商家（识别不出的字段为 null）。 */
suspend fun generateReceipt(llm: LlmProvider, imageBase64: String): com.tripreel.core.ai.draft.ReceiptDraft {
    val raw = llm.completeJson(ItineraryPrompts.RECEIPT_SYSTEM, "识别这张账单", imageBlocks = listOf(imageBase64), maxTokens = 512)
    return aiJson.decodeFromString(sanitizeToJson(raw))
}

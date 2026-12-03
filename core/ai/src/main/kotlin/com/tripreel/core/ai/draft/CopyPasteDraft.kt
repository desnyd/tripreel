package com.tripreel.core.ai.draft

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 抄作业导入（Q16）：粘贴文本/截图 → AI 提取 POI 清单 → 高德逐个校验 → UI 勾选成程。
 */
@Serializable
data class CopyPasteDraft(
    val pois: List<CopyPoi> = emptyList(),
    @SerialName("suggested_days") val suggestedDays: Int? = null,
    val summary: String = "",
)

@Serializable
data class CopyPoi(
    val name: String = "",
    val city: String? = null,
    val why: String = "",
    @SerialName("suggest_minutes") val suggestMinutes: Int? = null,
    val category: String = "attraction",
)

/** 打包清单（Q19）。 */
@Serializable
data class PackingDraft(
    val items: List<PackingPick> = emptyList(),
)

@Serializable
data class PackingPick(
    val name: String = "",
    val reason: String = "",
    val category: String = "other",
    val essential: Boolean = false,
)

/** 行后照片配文（M2 / CAPTION_SYSTEM 对齐）。 */
@Serializable
data class CaptionDraft(
    val caption: String = "",
    val tags: List<String> = emptyList(),
)

/** 小票/账单识别（台账 v2 / RECEIPT_SYSTEM 对齐）；识别不出的字段保持 null。 */
@Serializable
data class ReceiptDraft(
    val amount: Double? = null,
    val currency: String? = null,
    val category: String? = null,
    val date: String? = null,
    val merchant: String? = null,
)

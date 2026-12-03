package com.tripreel.core.ai

/**
 * LLM 供应商抽象（ADR-0004：BYO Key，本地优先，无自建后端）。
 * 所有调用都要求 JSON 输出；上层负责 schema 校验与 POI 落地核验。
 */
interface LlmProvider {
    /** 供应商标识：deepseek / openai / anthropic / custom-*。 */
    val id: String

    /**
     * 一次性补全，要求返回纯 JSON 文本（不要 markdown 围栏）。
     * @param system 系统提示
     * @param user 用户内容；抄作业场景可含图片块（imageBlocks 传 base64 JPEG）
     * @param jsonMode 是否强制 JSON 输出（各家实现自行映射）
     * @param onEvent 连接阶段回调（DNS/连接/发送/等首字节/收流），供调试版 UI 显示卡在哪一步
     */
    suspend fun completeJson(
        system: String,
        user: String,
        imageBlocks: List<String> = emptyList(),
        maxTokens: Int = 8192,
        temperature: Double = 0.3,
        onEvent: (String) -> Unit = {},
    ): String

    /** 该 provider 是否支持图片输入（视觉能力，UI 据此隐藏截图入口）。 */
    val supportsVision: Boolean get() = false
}

class LlmException(
    val providerId: String,
    override val message: String,
    val statusCode: Int? = null,
    cause: Throwable? = null,
) : Exception("[$providerId] $message (http=$statusCode)", cause)

enum class LlmKind { DEEPSEEK, OPENAI, ANTHROPIC, OPENAI_COMPAT_CUSTOM }

data class LlmConfig(
    val kind: LlmKind,
    val apiKey: String,
    val model: String,
    /** 仅 OPENAI_COMPAT_CUSTOM：如 https://api.siliconflow.cn/v1 。 */
    val baseUrl: String? = null,
    /** 视觉模型（可选）；null = 该配置不具备视觉能力。 */
    val visionModel: String? = null,
)

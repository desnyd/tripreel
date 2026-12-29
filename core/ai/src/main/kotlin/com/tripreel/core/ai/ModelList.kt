package com.tripreel.core.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 拉取服务商的可用模型 ID（GET /models）。cfg.model 不参与请求。 */
suspend fun listModels(cfg: LlmConfig, http: OkHttpClient = defaultHttp()): List<String> {
    val id = cfg.kind.name.lowercase()
    val url = when (cfg.kind) {
        LlmKind.OPENAI -> "https://api.openai.com/v1/models"
        LlmKind.DEEPSEEK -> "https://api.deepseek.com/v1/models"
        LlmKind.ANTHROPIC -> "https://api.anthropic.com/v1/models?limit=1000"
        LlmKind.OPENAI_COMPAT_CUSTOM -> {
            val base = cfg.baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
                ?: throw LlmException(id, "先填 Base URL")
            "$base/models"
        }
    }
    return withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url).apply {
                if (cfg.kind == LlmKind.ANTHROPIC) {
                    header("x-api-key", cfg.apiKey)
                    header("anthropic-version", "2023-06-01")
                } else {
                    header("Authorization", "Bearer ${cfg.apiKey}")
                }
            }.build()
            // 只是列目录，不该像生成那样等几分钟
            val client = http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw LlmException(id, text.take(200), resp.code)
                parseModelIds(text).ifEmpty { throw LlmException(id, "返回里没有模型：${text.take(200)}", resp.code) }
            }
        } catch (e: IOException) {
            throw ioToLlm(id, e)
        } catch (e: IllegalArgumentException) {
            throw LlmException(id, "地址或 Key 格式不对：${e.message?.take(80)}", cause = e)
        }
    }
}

/** OpenAI / Anthropic 同为 {"data":[{"id":…}]}；解析不出返回空。 */
internal fun parseModelIds(body: String): List<String> {
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
    val data = root?.get("data") as? JsonArray ?: return emptyList()
    return data.mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull }
        .filter { it.isNotBlank() }
        .distinct()
        .sorted()
}

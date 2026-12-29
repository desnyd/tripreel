package com.tripreel.core.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

fun defaultHttp(): OkHttpClient =
    OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES) // 长行程 JSON 生成慢
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

/** 网络异常 → 用户可读提示（不许裸 IOException 冒到 UI 协程，会闪退）。 */
internal fun ioToLlm(id: String, e: IOException, reporter: StageReporter? = null): LlmException {
    val where = reporter?.describeLast()?.let { "｜$it" }.orEmpty()
    val hint = when {
        e is java.net.SocketTimeoutException ->
            "连接或读取超时：若卡在「等待首字节」= 模型生成过久（思考型模型换快模型或减少天数）；若卡在「连接」= 网络不通${where}"
        e is java.net.ConnectException -> "无法连接服务：检查 BaseURL 的 IP/端口、对方防火墙或局域网隔离${where}"
        e is java.net.UnknownHostException -> "域名解析失败：检查网络或 BaseURL${where}"
        e is java.net.SocketException && (e.message?.contains("abort", true) == true || e.message?.contains("reset", true) == true) ->
            "连接被中断（Software caused connection abort）：多半是网关/路由器/NAT 掐断了长时间静默的连接——非流式请求在模型生成期间链路上无数据，中间设备超时断开。对策：①换生成快的模型 ②减少行程天数 ③网关侧调大空闲超时${where}"
        else -> "网络错误：${e.javaClass.simpleName}: ${e.message}$where"
    }
    return LlmException(id, hint, cause = e)
}

/**
 * OkHttp 事件 → 人话阶段。自用调试版：把「连不上 / 等首字节太久 / 收流中断」区分开。
 * lastStage/lastStageAt 供失败时报告"死在哪一步、那步持续了多久"。
 */
internal class StageReporter(private val onEvent: (String) -> Unit) : okhttp3.EventListener() {
    @Volatile private var lastStage: String = "发起请求"
    @Volatile private var lastStageAt: Long = System.nanoTime()

    private fun mark(s: String) {
        lastStage = s
        lastStageAt = System.nanoTime()
        runCatching { onEvent(s) }
    }

    fun describeLast(): String {
        val secs = (System.nanoTime() - lastStageAt) / 1_000_000_000
        return "最后阶段「$lastStage」已持续 ${secs}s"
    }

    override fun dnsStart(call: Call, domainName: String) = mark("解析域名 $domainName…")
    override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) =
        mark("连接 ${inetSocketAddress.address.hostAddress}:${inetSocketAddress.port}…")

    override fun connectFailed(
        call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy,
        protocol: okhttp3.Protocol?, ioe: IOException,
    ) = mark("连接失败：${inetSocketAddress}（${ioe.message}）")

    override fun connectionAcquired(call: Call, connection: okhttp3.Connection) = mark("连接就绪，发送请求…")
    override fun requestBodyEnd(call: Call, byteCount: Long) =
        mark("请求已发出 ${(byteCount / 1024).coerceAtLeast(1)}KB，等模型首字节（思考型模型可能要几分钟）…")

    override fun responseHeadersStart(call: Call) = mark("模型首字节已到，读取响应中…")
    override fun responseBodyEnd(call: Call, byteCount: Long) = mark("响应读完 ${(byteCount / 1024).coerceAtLeast(1)}KB")
    override fun callFailed(call: Call, ioe: IOException) = mark("调用失败：${ioe.javaClass.simpleName}")
}

internal suspend fun OkHttpClient.postJson(
    url: String,
    headers: Map<String, String>,
    body: String,
    reporter: StageReporter? = null,
): Pair<Int, String> =
    suspendCancellableCoroutine { cont ->
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val client = if (reporter != null) newBuilder().eventListener(reporter).build() else this
        val call = client.newCall(request)
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isCancelled) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        try {
                            cont.resume(resp.code to (resp.body?.string() ?: ""))
                        } catch (e: Exception) {
                            cont.resumeWithException(e)
                        }
                    }
                }
            },
        )
        cont.invokeOnCancellation { call.cancel() }
    }

// ---------------- SSE 流式（OpenAI 兼容族专用） ----------------

@Serializable
internal class SseDelta(@SerialName("content") val content: String? = null)

@Serializable
internal class SseChoice(
    @SerialName("delta") val delta: SseDelta? = null,
    @SerialName("finish_reason") val finishReason: String? = null,
)

@Serializable
internal class SseChunk(
    @SerialName("choices") val choices: List<SseChoice> = emptyList(),
    @SerialName("error") val error: ErrObj? = null,
)

internal val SSE_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

/** 解析一条 SSE data 载荷；坏 JSON 返回 null（跳过 keepalive/注释行由调用方过滤）。 */
internal fun sseChunkParse(payload: String): SseChunk? =
    runCatching { SSE_JSON.decodeFromString(SseChunk.serializer(), payload) }.getOrNull()

/**
 * 流式 POST：模型生成期间连接上持续有字节流动，网关/NAT 不会再掐静默长连接；
 * finish_reason=length 转成人话（网关强制结构化输出时预算不足就报这个）。
 * 网关不支持 stream（回普通 JSON）时按 Content-Type 自动退回非流式。
 * 返回 (httpCode, 正文, 是否走了流式)。
 */
internal suspend fun OkHttpClient.postJsonSse(
    id: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    reporter: StageReporter? = null,
    onEvent: (String) -> Unit = {},
): Triple<Int, String, Boolean> {
    val self = this
    return withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val client = if (reporter != null) self.newBuilder().eventListener(reporter).build() else self
        val call = client.newCall(request)
        val cancelHook = coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { call.cancel() }
        }
        try {
            call.execute().use { resp ->
                val ct = resp.header("Content-Type").orEmpty()
                if (resp.code !in 200..299 || !ct.contains("event-stream")) {
                    Triple(resp.code, resp.body?.string() ?: "", false)
                } else {
                    val sb = StringBuilder()
                    var lastEmit = 0L
                    var truncated = false
                    val src = resp.body!!.source()
                    while (true) {
                        val line = src.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.substring(5).trim()
                        if (payload == "[DONE]") break
                        val chunk = sseChunkParse(payload) ?: continue
                        chunk.error?.message?.let { throw LlmException(id, it, resp.code) }
                        chunk.choices.firstOrNull()?.let { ch ->
                            ch.delta?.content?.let { d ->
                                sb.append(d)
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 2000) {
                                    lastEmit = now
                                    runCatching { onEvent("已流式生成 ${sb.length} 字符…") }
                                }
                            }
                            if (ch.finishReason == "length") truncated = true
                        }
                    }
                    if (truncated) {
                        throw LlmException(
                            id,
                            "模型输出被 max_tokens 截断（finish_reason=length）：输出预算不足——减少行程天数或让网关调大 max_tokens 上限",
                            resp.code,
                        )
                    }
                    Triple(200, sb.toString(), true)
                }
            }
        } finally {
            cancelHook?.dispose()
        }
    }
}

/** 剥掉 markdown 围栏与前后废话，抠出最外层 JSON 对象/数组（模型偶尔不守规矩）。 */
/** 供上层复用：从 LLM 原始输出中提取纯 JSON（剥围栏/前后废话）。 */
fun sanitizeToJson(raw: String): String = extractJson(raw)

internal fun extractJson(raw: String): String {
    val noFence = RAW_FENCE.replace(raw.trim(), "").trim()
    // 先做「带字符串状态的括号配平」找真正可解析的 JSON 值，修两个老问题：
    // ① 以 { 开头但尾部有「以上是结果…」之类废话，旧逻辑整段原样返回 → 解析必败；
    // ② 前置废话里出现 [1] 这类括号，旧逻辑从最早的括号起截 → 起点错。
    // 废话里的 [1] 本身也是合法 JSON，所以收集若干「互不嵌套」的合法候选，取最长的那个。
    var from = 0
    var best: String? = null
    for (attempt in 0 until MAX_JSON_CANDIDATES) {
        val start = noFence.indexOfAny(charArrayOf('{', '['), from)
        if (start < 0) break
        val end = balancedEnd(noFence, start)
        if (end > start) {
            val cand = noFence.substring(start, end + 1)
            if (runCatching { Json.parseToJsonElement(cand) }.isSuccess) {
                if (best == null || cand.length > best.length) best = cand
                from = end + 1 // 候选内部的括号不再当起点（嵌套值只是它的一部分）
                continue
            }
        }
        from = start + 1
    }
    if (best != null) return best
    // 兜底（输出被截断/本身非法）：保持旧行为，让上层的解析抛出准确的错误位置
    if (noFence.startsWith("{") || noFence.startsWith("[")) return noFence
    val objStart = noFence.indexOf('{')
    val arrStart = noFence.indexOf('[')
    val start = when {
        objStart < 0 && arrStart < 0 -> return noFence
        arrStart < 0 -> objStart
        objStart < 0 -> arrStart
        else -> minOf(objStart, arrStart)
    }
    val open = noFence[start]
    val close = if (open == '{') '}' else ']'
    val end = noFence.lastIndexOf(close)
    return if (end > start) noFence.substring(start, end + 1) else noFence
}

private const val MAX_JSON_CANDIDATES = 8

/** 从 [start]（必为 { 或 [）起配平括号：跳过字符串内的括号与转义；不配平返回 -1。 */
private fun balancedEnd(s: String, start: Int): Int {
    var depth = 0
    var inString = false
    var i = start
    while (i < s.length) {
        val c = s[i]
        if (inString) {
            if (c == '\\') i++ else if (c == '"') inString = false
        } else {
            when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> { depth--; if (depth == 0) return i }
            }
        }
        i++
    }
    return -1
}

private val RAW_FENCE = Regex("^```(?:json)?\\s*|\\s*```$", RegexOption.MULTILINE)

// ---------------- OpenAI 兼容族（openai / deepseek / 自定义 baseURL） ----------------

@Serializable
internal class ChatChoice(@SerialName("message") val message: ChatMsg? = null)

@Serializable
internal class ChatMsg(
    @SerialName("content") val content: String? = null,
    @SerialName("reasoning_content") val reasoning: String? = null,
)

@Serializable
internal class ChatResponse(
    @SerialName("choices") val choices: List<ChatChoice> = emptyList(),
    @SerialName("error") val error: ErrObj? = null,
)

@Serializable
internal class ErrObj(@SerialName("message") val message: String? = null)

class OpenAiCompatProvider(
    override val id: String,
    private val cfg: LlmConfig,
    private val http: OkHttpClient = defaultHttp(),
) : LlmProvider {
    override val supportsVision: Boolean get() = cfg.visionModel != null

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun completeJson(
        system: String,
        user: String,
        imageBlocks: List<String>,
        maxTokens: Int,
        temperature: Double,
        onEvent: (String) -> Unit,
    ): String {
        val base = when (cfg.kind) {
            LlmKind.OPENAI -> "https://api.openai.com/v1"
            LlmKind.DEEPSEEK -> "https://api.deepseek.com/v1"
            LlmKind.OPENAI_COMPAT_CUSTOM -> cfg.baseUrl?.trimEnd('/')
                ?: throw LlmException(id, "自定义渠道必须提供 baseUrl")
            LlmKind.ANTHROPIC -> throw LlmException(id, "Anthropic 不走 OpenAI 协议")
        }
        val useModel = if (imageBlocks.isNotEmpty()) cfg.visionModel ?: cfg.model else cfg.model

        val contentJson: JsonElement = if (imageBlocks.isEmpty()) {
            JsonPrimitive(user)
        } else {
            JsonArray(
                buildList {
                    add(
                        JsonObject(
                            mapOf(
                                "type" to JsonPrimitive("text"),
                                "text" to JsonPrimitive(user),
                            ),
                        ),
                    )
                    imageBlocks.forEach { b64 ->
                        add(
                            JsonObject(
                                mapOf(
                                    "type" to JsonPrimitive("image_url"),
                                    "image_url" to JsonObject(mapOf("url" to JsonPrimitive("data:image/jpeg;base64,$b64"))),
                                ),
                            ),
                        )
                    }
                },
            )
        }

        // DeepSeek 等在 response_format=json_object 时要求提示词里出现「json」字样，否则 400
        val sys = if (system.contains("json", true) || user.contains("json", true)) system else "$system\n以 JSON 格式输出。"

        val body = JsonObject(
            mapOf(
                "model" to JsonPrimitive(useModel),
                "temperature" to JsonPrimitive(temperature),
                "max_tokens" to JsonPrimitive(maxTokens),
                "stream" to JsonPrimitive(true),
                "messages" to JsonArray(
                    listOf(
                        JsonObject(mapOf("role" to JsonPrimitive("system"), "content" to JsonPrimitive(sys))),
                        JsonObject(mapOf("role" to JsonPrimitive("user"), "content" to contentJson)),
                    ),
                ),
                // DeepSeek 与 OpenAI 都认 response_format；自定义渠道大概率是 OpenAI 兼容网关
                "response_format" to JsonObject(mapOf("type" to JsonPrimitive("json_object"))),
            ),
        ).toString()

        val reporter = StageReporter(onEvent)
        val (code, text, streamed) = try {
            http.postJsonSse(
                id,
                "$base/chat/completions",
                mapOf("Authorization" to "Bearer ${cfg.apiKey}"),
                body,
                reporter,
                onEvent,
            )
        } catch (e: IOException) {
            throw ioToLlm(id, e, reporter)
        }
        if (code !in 200..299) {
            val parsed = runCatching { json.decodeFromString(ChatResponse.serializer(), text) }.getOrNull()
            throw LlmException(id, parsed?.error?.message ?: text.take(500), code)
        }
        if (streamed) {
            val content = text.takeIf { it.isNotBlank() }
                ?: throw LlmException(id, "流式响应为空（网关可能不支持 stream=true，可反馈适配）", code)
            return extractJson(content)
        }
        // 网关忽略 stream：按普通 JSON 解析
        val parsed = runCatching { json.decodeFromString(ChatResponse.serializer(), text) }.getOrNull()
        val content = parsed?.choices?.firstOrNull()?.message?.content
            ?: throw LlmException(id, "响应无 content：${text.take(300)}", code)
        return extractJson(content)
    }

    companion object { internal val JSON = Json { encodeDefaults = false } }
}

// ---------------- Anthropic (Claude) ----------------

@Serializable
internal class AnthropicContent(@SerialName("type") val type: String = "", @SerialName("text") val text: String? = null)

@Serializable
internal class AnthropicResponse(
    @SerialName("content") val content: List<AnthropicContent> = emptyList(),
    @SerialName("stop_reason") val stopReason: String? = null,
    @SerialName("error") val error: AnthErr? = null,
)

@Serializable
internal class AnthErr(@SerialName("message") val message: String? = null)

class AnthropicProvider(
    override val id: String = "anthropic",
    private val cfg: LlmConfig,
    private val http: OkHttpClient = defaultHttp(),
) : LlmProvider {
    override val supportsVision: Boolean get() = true

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun completeJson(
        system: String,
        user: String,
        imageBlocks: List<String>,
        maxTokens: Int,
        temperature: Double,
        onEvent: (String) -> Unit,
    ): String {
        val contentJson: JsonElement = if (imageBlocks.isEmpty()) {
            JsonPrimitive(user)
        } else {
            JsonArray(
                buildList {
                    imageBlocks.forEach { b64 ->
                        add(
                            JsonObject(
                                mapOf(
                                    "type" to JsonPrimitive("image"),
                                    "source" to JsonObject(
                                        mapOf(
                                            "type" to JsonPrimitive("base64"),
                                            "media_type" to JsonPrimitive("image/jpeg"),
                                            "data" to JsonPrimitive(b64),
                                        ),
                                    ),
                                ),
                            ),
                        )
                    }
                    add(
                        JsonObject(
                            mapOf(
                                "type" to JsonPrimitive("text"),
                                "text" to JsonPrimitive(user),
                            ),
                        ),
                    )
                },
            )
        }
        val body = JsonObject(
            mapOf(
                "model" to JsonPrimitive(cfg.model),
                "max_tokens" to JsonPrimitive(maxTokens), // Anthropic 必填
                // 不发 temperature：Claude 4.7 起对非默认采样参数直接返回 400
                "system" to JsonPrimitive(system), // system 是顶层字段，不在 messages 里
                "messages" to JsonArray(
                    listOf(
                        JsonObject(mapOf("role" to JsonPrimitive("user"), "content" to contentJson)),
                    ),
                ),
            ),
        ).toString()

        val reporter = StageReporter(onEvent)
        val (code, text) = try {
            http.postJson(
                "https://api.anthropic.com/v1/messages",
                mapOf(
                    "x-api-key" to cfg.apiKey,
                    "anthropic-version" to "2023-06-01",
                ),
                body,
                reporter,
            )
        } catch (e: IOException) {
            throw ioToLlm(id, e, reporter)
        }
        val parsed = runCatching { json.decodeFromString(AnthropicResponse.serializer(), text) }.getOrNull()
        if (code !in 200..299) {
            throw LlmException(id, parsed?.error?.message ?: text.take(500), code)
        }
        // 截断的 JSON 会在下游报成「格式不对」，这里直接说清原因
        if (parsed?.stopReason == "max_tokens") throw LlmException(id, "回答超出长度上限被截断，请减少天数或城市后重试", code)
        val content = parsed?.content?.filter { it.type == "text" }
            ?.joinToString("\n") { it.text ?: "" }
            ?.takeIf { it.isNotBlank() }
            ?: throw LlmException(id, "响应无文本：${text.take(300)}", code)
        return extractJson(content)
    }

    companion object { internal val JSON = Json { encodeDefaults = false } }
}

fun createProvider(cfg: LlmConfig, http: OkHttpClient = defaultHttp()): LlmProvider = when (cfg.kind) {
    LlmKind.ANTHROPIC -> AnthropicProvider(cfg = cfg, http = http)
    else -> OpenAiCompatProvider(
        id = when (cfg.kind) {
            LlmKind.OPENAI -> "openai"
            LlmKind.DEEPSEEK -> "deepseek"
            else -> "custom"
        },
        cfg = cfg,
        http = http,
    )
}

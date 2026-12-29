package com.tripreel.core.ai

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicProviderTest {

    private var sent = ""

    private fun provider(reply: String) = AnthropicProvider(
        cfg = LlmConfig(LlmKind.ANTHROPIC, "k", "claude-haiku-5-5"),
        http = OkHttpClient.Builder().addInterceptor { chain ->
            sent = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply.toResponseBody()).build()
        }.build(),
    )

    @Test
    fun `请求不带 temperature，新模型会因它直接 400`() = runBlocking {
        val out = provider("""{"content":[{"type":"text","text":"{\"a\":1}"}],"stop_reason":"end_turn"}""").completeJson("s", "u", temperature = 0.1)
        assertEquals("""{"a":1}""", out)
        assertFalse(sent.contains("temperature"))
        assertTrue(sent.contains("claude-haiku-5-5"))
    }

    @Test
    fun `被长度截断时说清原因，而不是报成格式错误`() = runBlocking {
        val e = runCatching {
            provider("""{"content":[{"type":"text","text":"{\"a\":"}],"stop_reason":"max_tokens"}""").completeJson("s", "u")
        }.exceptionOrNull()
        assertTrue(e is LlmException && e.message.contains("截断"))
    }
}

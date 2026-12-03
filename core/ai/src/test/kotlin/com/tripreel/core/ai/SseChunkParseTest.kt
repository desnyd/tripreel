package com.tripreel.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SseChunkParseTest {
    @Test
    fun `delta content extracted`() {
        val chunk = sseChunkParse("""{"choices":[{"delta":{"content":"你好"},"finish_reason":null}]}""")
        assertEquals("你好", chunk?.choices?.firstOrNull()?.delta?.content)
    }

    @Test
    fun `finish reason length detected`() {
        val chunk = sseChunkParse("""{"choices":[{"delta":{},"finish_reason":"length"}]}""")
        assertEquals("length", chunk?.choices?.firstOrNull()?.finishReason)
    }

    @Test
    fun `error payload parsed`() {
        val chunk = sseChunkParse("""{"error":{"message":"boom"}}""")
        assertEquals("boom", chunk?.error?.message)
    }

    @Test
    fun `bad json returns null`() {
        assertNull(sseChunkParse("not json"))
    }

    @Test
    fun `empty choices payload safe`() {
        val chunk = sseChunkParse("""{"choices":[]}""")
        assertNull(chunk?.choices?.firstOrNull())
    }
}

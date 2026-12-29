package com.tripreel.core.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtractJsonTest {

    @Test
    fun `plain object passes through`() {
        val s = """{"a":1}"""
        assertEquals(s, extractJson(s))
    }

    @Test
    fun `markdown fence stripped`() {
        val s = "```json\n{\"a\":1}\n```"
        assertEquals("""{"a":1}""", extractJson(s))
    }

    @Test
    fun `prose around object stripped`() {
        val s = "好的，这是结果：\n{\"a\":{\"b\":2}}\n希望有帮助！"
        assertEquals("""{"a":{"b":2}}""", extractJson(s))
    }

    @Test
    fun `trailing prose after an object that starts with brace is cut`() {
        // 旧逻辑见到 { 开头就整段返回，尾部废话让解析必败
        val s = "{\"a\":1}\n以上是结果，希望有帮助"
        assertEquals("""{"a":1}""", extractJson(s))
    }

    @Test
    fun `brackets inside leading prose do not hijack the start`() {
        // 「[1]」本身是合法 JSON，必须取最长的那个候选而不是第一个
        val s = "结果[1]：{\"a\":[1,2]}"
        assertEquals("""{"a":[1,2]}""", extractJson(s))
    }

    @Test
    fun `braces and escaped quotes inside strings do not break balancing`() {
        val s = "说明：{\"a\":\"x}y{\",\"b\":\"q\\\"}\"} 完"
        assertEquals("{\"a\":\"x}y{\",\"b\":\"q\\\"}\"}", extractJson(s))
    }

    @Test
    fun `truncated output falls back so the parser reports the real error`() {
        val s = "{\"a\":[1,2"
        assertEquals(s, extractJson(s))
    }

    @Test
    fun `array detected when earlier than brace`() {
        val s = "结果：[{\"a\":1}]"
        assertEquals("""[{"a":1}]""", extractJson(s))
    }
}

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
    fun `array detected when earlier than brace`() {
        val s = "结果：[{\"a\":1}]"
        assertEquals("""[{"a":1}]""", extractJson(s))
    }
}

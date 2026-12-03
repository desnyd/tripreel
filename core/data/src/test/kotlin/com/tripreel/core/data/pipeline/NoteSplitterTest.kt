package com.tripreel.core.data.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NoteSplitterTest {

    @Test
    fun `day prefix arrow and parens`() {
        val names = NoteSplitter.poiNames("Day1 大理古城 → 崇圣寺三塔（约2h）→ 人民路夜市")
        assertEquals(listOf("大理古城", "崇圣寺三塔", "人民路夜市"), names)
    }

    @Test
    fun `numbered list with duration suffix`() {
        val names = NoteSplitter.poiNames("1. 西湖 游玩3小时\n2.灵隐寺（建议1.5小时）\n3、河坊街")
        assertEquals(listOf("西湖", "灵隐寺", "河坊街"), names)
    }

    @Test
    fun `emoji and symbols stripped`() {
        val names = NoteSplitter.poiNames("📍宽窄巷子✨、🍜陈麻婆豆腐")
        assertEquals(listOf("宽窄巷子", "陈麻婆豆腐"), names)
    }

    @Test
    fun `dedupe keeps first order and caps`() {
        val many = (1..40).joinToString("，") { "景点$it" }
        val names = NoteSplitter.poiNames(many)
        assertEquals(30, names.size)
        assertEquals("景点1", names.first())
        assertEquals(1, NoteSplitter.poiNames("故宫，故宫，故宫").size)
    }

    @Test
    fun `junk filtered`() {
        val names = NoteSplitter.poiNames("上午 古城\n12.5\n打车\n约1小时")
        assertTrue("古城" in names)
        assertTrue("12.5" !in names)
    }

    @Test
    fun `weekday prefix stripped`() {
        val names = NoteSplitter.poiNames("周二：都江堰\n周三 青城山")
        assertEquals(listOf("都江堰", "青城山"), names)
    }
}

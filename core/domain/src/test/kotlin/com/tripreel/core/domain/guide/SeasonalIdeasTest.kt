package com.tripreel.core.domain.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeasonalIdeasTest {

    @Test
    fun `每个月都有三句互不相同的可用灵感`() {
        for (m in 1..12) {
            val ideas = SeasonalIdeas.forMonth(m)
            assertEquals("month $m", 3, ideas.size)
            assertTrue(ideas.all { it.label.isNotBlank() && it.sentence.length >= 8 })
            assertEquals(3, ideas.map { it.sentence }.distinct().size)
        }
    }

    @Test
    fun `月份越界回绕而不是崩溃`() {
        assertEquals(SeasonalIdeas.forMonth(1), SeasonalIdeas.forMonth(13))
        assertEquals(SeasonalIdeas.forMonth(12), SeasonalIdeas.forMonth(0))
        assertEquals(SeasonalIdeas.forMonth(12), SeasonalIdeas.forMonth(-12))
    }

    @Test
    fun `灵感句不预设起点 由对话去问`() {
        // 句子里不能写死「从某地出发」：不知道用户在哪，写了会让分析把错误起点当事实
        assertTrue((1..12).flatMap { SeasonalIdeas.forMonth(it) }.none { it.sentence.contains("出发") })
    }
}

package com.tripreel.core.domain.packing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackingTemplateTest {

    private fun names(picks: List<PackingTemplate.Pick>) = picks.map { it.name }

    @Test
    fun `base kit always present`() {
        val picks = PackingTemplate.build(emptyList(), null, false, 2)
        val n = names(picks)
        assertTrue("身份证/护照" in n)
        assertTrue("充电宝" in n)
        assertTrue("常用药（感冒/肠胃/创可贴）" in n)
        assertFalse("折叠伞/雨衣" in n)
        assertTrue(picks.filter { it.essential }.size >= 5)
    }

    @Test
    fun `rain hot cold rules`() {
        val rainy = names(PackingTemplate.build(listOf(Triple("小雨", 18, 24)), null, false, 2))
        assertTrue("折叠伞/雨衣" in rainy)
        val hot = names(PackingTemplate.build(listOf(Triple("晴", 26, 33)), null, false, 2))
        assertTrue("防晒霜 SPF50" in hot)
        val cold = names(PackingTemplate.build(listOf(Triple("多云", 2, 9)), null, false, 2))
        assertTrue("羽绒/厚外套" in cold)
        assertFalse("防晒霜 SPF50" in cold)
    }

    @Test
    fun `altitude adds highland kit`() {
        val n = names(PackingTemplate.build(listOf(Triple("晴", 10, 20)), 3659.0, false, 3))
        assertTrue(n.any { it.contains("高反药") })
        assertTrue("保温杯" in n)
    }

    @Test
    fun `self drive and long trip`() {
        val n = names(PackingTemplate.build(emptyList(), null, true, 8))
        assertTrue("车载充电器" in n)
        assertTrue("行驶证/驾照" in n)
        assertTrue("衣物按天数+1 套" in n)
        assertTrue("少量现金+零钱" in n)
    }

    @Test
    fun `no duplicate names`() {
        val picks = PackingTemplate.build(
            listOf(Triple("小雨", 28, 31), Triple("中雨", 29, 33), Triple("阵雨", 27, 30)),
            3200.0, true, 9,
        )
        assertEquals(picks.size, picks.map { it.name }.distinct().size)
    }
}

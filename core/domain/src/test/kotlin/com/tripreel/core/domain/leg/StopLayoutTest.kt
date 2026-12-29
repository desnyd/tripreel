package com.tripreel.core.domain.leg

import com.tripreel.core.domain.leg.StopLayout.Item.DayHeader
import com.tripreel.core.domain.leg.StopLayout.Item.StopRef
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StopLayoutTest {

    private fun stop(id: String, day: String, order: Int) =
        Stop(id = id, dayId = day, order = order, name = id, type = StayType.Attraction)

    private val stops = listOf(stop("A", "d1", 1), stop("B", "d1", 2), stop("C", "d2", 1))

    @Test
    fun `没动就什么都不返回 不产生多余写库`() {
        val layout = listOf(DayHeader("d1"), StopRef("A"), StopRef("B"), DayHeader("d2"), StopRef("C"))
        assertTrue(StopLayout.assign(layout, stops).isEmpty())
    }

    @Test
    fun `同一天内换位只动相关的两站`() {
        val layout = listOf(DayHeader("d1"), StopRef("B"), StopRef("A"), DayHeader("d2"), StopRef("C"))
        val out = StopLayout.assign(layout, stops).associateBy { it.id }
        assertEquals(setOf("A", "B"), out.keys)
        assertEquals(1, out.getValue("B").order)
        assertEquals(2, out.getValue("A").order)
    }

    @Test
    fun `跨天拖拽改归属并重排两天序号`() {
        // B 被拖到 Day2 最前面
        val layout = listOf(DayHeader("d1"), StopRef("A"), DayHeader("d2"), StopRef("B"), StopRef("C"))
        val out = StopLayout.assign(layout, stops).associateBy { it.id }
        assertEquals("d2", out.getValue("B").dayId)
        assertEquals(1, out.getValue("B").order)
        assertEquals(2, out.getValue("C").order)
        assertTrue("A 没变不该出现", "A" !in out)
    }

    @Test
    fun `拖进空天`() {
        val layout = listOf(DayHeader("d1"), StopRef("A"), DayHeader("d2"), StopRef("C"), DayHeader("d3"), StopRef("B"))
        val out = StopLayout.assign(layout, stops).associateBy { it.id }
        assertEquals("d3", out.getValue("B").dayId)
        assertEquals(1, out.getValue("B").order)
    }

    @Test
    fun `拖空一天后那天没有站`() {
        val layout = listOf(DayHeader("d1"), DayHeader("d2"), StopRef("A"), StopRef("B"), StopRef("C"))
        val out = StopLayout.assign(layout, stops).associateBy { it.id }
        assertEquals(setOf("A", "B", "C"), out.keys)
        assertTrue(out.values.all { it.dayId == "d2" })
        assertEquals(listOf(1, 2, 3), out.values.map { it.order }.sorted())
    }

    @Test
    fun `排在第一个天头之前的站原样不动`() {
        val layout = listOf(StopRef("A"), DayHeader("d1"), StopRef("B"), DayHeader("d2"), StopRef("C"))
        val out = StopLayout.assign(layout, stops).associateBy { it.id }
        assertTrue("A" !in out)
        assertEquals(1, out.getValue("B").order) // B 现在是 d1 第一个（原来第二个）
    }

    @Test
    fun `草稿里从0开始的序号会被规整成从1开始`() {
        val draft = listOf(stop("A", "d1", 0), stop("B", "d1", 1))
        val layout = listOf(DayHeader("d1"), StopRef("A"), StopRef("B"))
        assertEquals(listOf(1, 2), StopLayout.assign(layout, draft).map { it.order })
    }

    @Test
    fun `layout 里不认识的站被忽略`() {
        val layout = listOf(DayHeader("d1"), StopRef("ghost"), StopRef("A"))
        // ghost 不占序号，A 仍是 d1 第 1 个，和原来一样 → 没有变化
        assertTrue(StopLayout.assign(layout, stops).isEmpty())
    }
}

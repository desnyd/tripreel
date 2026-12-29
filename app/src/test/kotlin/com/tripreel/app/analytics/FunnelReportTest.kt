package com.tripreel.app.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 漏斗的价值在于「相对上一步」：绝对数字没有意义，转化率才告诉你卡在哪。 */
class FunnelReportTest {

    @Test
    fun `conversion is relative to the previous step not the first`() {
        val lines = FunnelReport.lines(
            mapOf(FunnelEvent.Analyzed to 10, FunnelEvent.Confirmed to 5, FunnelEvent.DraftOk to 4),
        )
        assertEquals("一句话分析　10", lines[0])
        assertEquals("确认并生成　5（50%）", lines[1])
        assertEquals("生成成功　4（80%）", lines[2]) // 4/5，不是 4/10
    }

    @Test
    fun `zero previous step shows no rate instead of dividing by zero`() {
        val lines = FunnelReport.lines(mapOf(FunnelEvent.DraftOk to 2))
        val draftOk = lines.single { it.startsWith("生成成功") }
        assertEquals("生成成功　2", draftOk)
    }

    @Test
    fun `side events are listed only once they happened`() {
        val lines = FunnelReport.lines(mapOf(FunnelEvent.SampleOpened to 3))
        assertTrue(lines.any { it.startsWith("体验示例旅程") })
        assertTrue(lines.none { it.startsWith("生成海报") })
    }

    @Test
    fun `rate never exceeds 100 when a later step is hit more than the earlier one`() {
        // 编辑器可被重复打开：EditorOpened 次数可以大于 DraftOk
        val lines = FunnelReport.lines(mapOf(FunnelEvent.DraftOk to 2, FunnelEvent.EditorOpened to 9))
        assertTrue(lines.single { it.startsWith("打开行程编辑") }.endsWith("（100%）"))
    }

    @Test
    fun `biggest drop needs enough samples`() {
        assertNull(FunnelReport.biggestDrop(mapOf(FunnelEvent.Analyzed to 2)))
    }

    @Test
    fun `biggest drop ignores healthy funnels`() {
        val healthy = mapOf(
            FunnelEvent.Analyzed to 10, FunnelEvent.Confirmed to 8,
            FunnelEvent.DraftOk to 7, FunnelEvent.EditorOpened to 6,
        )
        assertNull(FunnelReport.biggestDrop(healthy))
    }

    @Test
    fun `not exporting a roadbook is engagement not a leak`() {
        val noExport = mapOf(
            FunnelEvent.Analyzed to 10, FunnelEvent.Confirmed to 9,
            FunnelEvent.DraftOk to 9, FunnelEvent.EditorOpened to 9, FunnelEvent.RoadbookExported to 0,
        )
        assertNull(FunnelReport.biggestDrop(noExport))
    }

    @Test
    fun `generated but never opened is a real leak`() {
        val d = FunnelReport.biggestDrop(
            mapOf(FunnelEvent.Analyzed to 10, FunnelEvent.Confirmed to 9, FunnelEvent.DraftOk to 8, FunnelEvent.EditorOpened to 1),
        )!!
        assertTrue(d.contains("生成成功") && d.contains("打开行程编辑"))
    }

    @Test
    fun `biggest drop names both steps of the worst leak`() {
        val d = FunnelReport.biggestDrop(
            mapOf(FunnelEvent.Analyzed to 10, FunnelEvent.Confirmed to 9, FunnelEvent.DraftOk to 2),
        )!!
        assertTrue(d.contains("确认并生成") && d.contains("生成成功"))
        assertTrue(d.contains("77%")) // 1 - 2/9 = 77.7…，向下取整，不夸大
    }
}

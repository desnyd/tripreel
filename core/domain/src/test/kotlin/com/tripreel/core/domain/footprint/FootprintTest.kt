package com.tripreel.core.domain.footprint

import org.junit.Assert.assertEquals
import org.junit.Test

class FootprintTest {

    private val pins = mapOf(
        "杭州" to PinCoord("杭州", "浙江省", 30.25, 120.17),
        "大理" to PinCoord("大理", "云南省", 25.60, 100.27),
    )

    @Test
    fun `城市名归一化 去尾市与空白`() {
        assertEquals("杭州", Footprint.normalizeCity("杭州市"))
        assertEquals("上海", Footprint.normalizeCity("上海市"))
        assertEquals("大理", Footprint.normalizeCity(" 大理 "))
        assertEquals("石家庄", Footprint.normalizeCity("石家庄市"))
    }

    @Test
    fun `聚合 省数 城数 首末日期 未点亮清单`() {
        val trips = listOf(
            listOf("杭州市" to "2024-03-01", "杭州" to "2024-03-02", "大理市" to "2024-03-03"),
            listOf("成都" to "2025-05-01"),
        )
        val s = Footprint.aggregate(trips, pins)
        assertEquals(2, s.cities.size)
        assertEquals(listOf("云南省", "浙江省"), s.provinces) // 省名按 Unicode 序
        assertEquals(listOf("成都"), s.unresolved)
        assertEquals("2024-03-01", s.firstDate)
        assertEquals("2025-05-01", s.lastDate) // 首末日期含未点亮城市（旅程总跨度）
        assertEquals(2, s.tripCount)
        val hz = s.cities.first { it.name == "杭州" }
        assertEquals(1, hz.tripCount) // 同一行程出现两次只算一次
        assertEquals("2024-03-01", hz.firstDate)
        assertEquals("2024-03-02", hz.lastDate)
    }

    @Test
    fun `无日期不影响点亮 城市按首见排序`() {
        val s = Footprint.aggregate(listOf(listOf("大理" to null, "杭州" to null)), pins)
        assertEquals(2, s.cities.size)
        assertEquals(null, s.firstDate)
        assertEquals(listOf("大理", "杭州"), s.cities.map { it.name }) // 无日期按名序（Unicode）
    }

    @Test
    fun `空行程与空白城市名`() {
        val s = Footprint.aggregate(listOf(emptyList(), listOf("  " to "2024-01-01")), pins)
        assertEquals(0, s.tripCount)
        assertEquals(0, s.cities.size)
        assertEquals(0, s.unresolved.size)
    }
}

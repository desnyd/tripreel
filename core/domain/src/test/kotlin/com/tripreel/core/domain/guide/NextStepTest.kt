package com.tripreel.core.domain.guide

import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 「下一步」是新手唯一的路标：顺序错了会把人引到做不了的事上。 */
class NextStepTest {

    private val today = LocalDate.of(2026, 12, 28)
    private val base = Trip(id = "t", name = "x", days = 3, startDate = "2027-02-01")
    private val days = listOf(Day("d1", "t", 1))
    private val place = Stop("a", "d1", 1, "古城", StayType.Attraction)
    private val done = Leg("l", "a", "b", TransportMode.Car, planned = RouteGeometry(RouteSource.Planned, emptyList(), 1.0, 1.0))
    private val todo = Leg("l", "a", "b", TransportMode.Car)

    private fun step(
        trip: Trip = base, stops: List<Stop> = listOf(place), legs: List<Leg> = listOf(done),
        packing: Int = 0, media: Int = 0, amap: Boolean = true,
    ) = NextSteps.compute(trip, days, stops, legs, packing, media, amap, today)

    @Test fun `空行程先要地点`() = assertEquals(StepKind.AddStops, step(stops = emptyList()).kind)

    @Test
    fun `只有住宿和餐饮不算有地点`() {
        val only = listOf(Stop("h", "d1", 1, "住", StayType.Hotel), Stop("r", "d1", 2, "吃", StayType.Restaurant))
        assertEquals(StepKind.AddStops, step(stops = only).kind)
    }

    @Test fun `没日期先设日期 且排在核对路线之前`() =
        assertEquals(StepKind.SetDate, step(trip = base.copy(startDate = null), legs = listOf(todo)).kind)

    @Test fun `坏日期字符串等同没日期`() = assertEquals(StepKind.SetDate, step(trip = base.copy(startDate = "下周五")).kind)

    @Test
    fun `没核对的路段在配了高德时提示 标题带条数`() {
        val s = step(legs = listOf(todo, todo.copy(id = "l2")))
        assertEquals(StepKind.MeasureRoutes, s.kind)
        assertTrue(s.title.contains("2 段"))
    }

    @Test fun `没配高德Key时不催核对路线`() = assertEquals(StepKind.Packing, step(legs = listOf(todo), amap = false).kind)

    @Test
    fun `步行段不要求核对`() {
        val walk = todo.copy(mode = TransportMode.Walk)
        assertEquals(StepKind.Packing, step(legs = listOf(walk)).kind)
    }

    @Test
    fun `行前先打包 再导出路书`() {
        assertEquals(StepKind.Packing, step(packing = 0).kind)
        assertEquals(StepKind.Roadbook, step(packing = 12).kind)
    }

    @Test
    fun `行后先导入照片 再成片`() {
        val past = base.copy(startDate = "2026-11-01")
        assertEquals(StepKind.ImportMedia, step(trip = past, media = 0).kind)
        assertEquals(StepKind.Film, step(trip = past, media = 5).kind)
    }

    @Test
    fun `进行中的行程不算已结束 最后一天当天也不算`() {
        assertEquals(StepKind.Packing, step(trip = base.copy(startDate = "2026-12-27")).kind) // 27/28/29
        assertEquals(StepKind.Packing, step(trip = base.copy(startDate = "2026-12-26")).kind) // 最后一天正是今天
        assertEquals(StepKind.ImportMedia, step(trip = base.copy(startDate = "2026-12-25")).kind) // 昨天结束
    }

    @Test
    fun `每一步都有标题和理由`() {
        listOf(step(stops = emptyList()), step(trip = base.copy(startDate = null)), step(legs = listOf(todo)), step(), step(packing = 3))
            .forEach { assertTrue(it.title.isNotBlank() && it.reason.isNotBlank()) }
    }
}

package com.tripreel.core.data.pipeline

import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.domain.leg.LegSync
import com.tripreel.core.domain.leg.StopLayout
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class TripEditorTest {

    private class Store(var agg: TripAggregate) : TripStore {
        override suspend fun loadAggregate(tripId: String) = agg.takeIf { it.trip.id == tripId }
        override suspend fun saveAggregate(agg: TripAggregate): Long { this.agg = agg; return 0 }
        override suspend fun upsertLeg(tripId: String, leg: Leg) { agg = agg.copy(legs = agg.legs.filter { it.id != leg.id } + leg) }
        fun names(day: String) = agg.stops.filter { it.dayId == day }.sortedBy { it.order }.map { it.name }
    }

    private fun stop(id: String, day: String, order: Int) =
        Stop(id, day, order, id, StayType.Attraction, LatLng(25.0 + order * 0.01, 100.0), startMinutes = 540)

    private fun store(): Store {
        val days = listOf(Day("d1", "t", 1, "2027-02-01"), Day("d2", "t", 2, "2027-02-02"))
        val stops = listOf(stop("a", "d1", 1), stop("b", "d1", 2), stop("c", "d2", 1))
        return Store(TripAggregate(Trip("t", "云南", startDate = "2027-02-01", days = 2), days, stops, LegSync.resync(days, stops, emptyList())))
    }

    private fun TestScope.editor(s: Store, measure: suspend () -> Unit = {}) = TripEditor("t", s, backgroundScope, { true }, measure)

    private val route = RouteGeometry(RouteSource.Planned, listOf(LatLng(25.0, 100.0), LatLng(25.1, 100.0)), 10.0, 20.0)

    @Test
    fun `拿着旧内容来改要拒绝 且什么都不能写`() = runTest {
        val s = store()
        val e = editor(s)
        val seen = s.agg.editVersion()
        e.deleteStop("a")
        val now = s.agg
        assertFailsWith<TripChangedException> { e.deleteStop("b", seen) }
        assertFailsWith<TripChangedException> { e.deleteDay("d2", seen) }
        assertFailsWith<TripChangedException> { e.setMode(now.legs.first().id, TransportMode.Walk, seen) }
        assertFailsWith<TripChangedException> { e.setStartDate(LocalDate.parse("2027-03-01"), seen) }
        assertEquals(now, s.agg)
    }

    @Test
    fun `后台核对完路线不算修改 否则网页上的编辑会一直被当成冲突`() = runTest {
        val s = store()
        val seen = s.agg.editVersion()
        s.agg = s.agg.copy(legs = s.agg.legs.map { it.copy(planned = route, note = null) })
        assertEquals(seen, s.agg.editVersion())
        editor(s).deleteStop("a", seen)
        assertNotEquals(seen, s.agg.editVersion())
    }

    @Test
    fun `每种用户改动都要换版本 漏一种就会被旧页面盖掉`() = runTest {
        suspend fun changes(edit: suspend TripEditor.() -> Unit): Boolean {
            val s = store()
            val seen = s.agg.editVersion()
            editor(s).edit()
            return seen != s.agg.editVersion()
        }
        assertTrue(changes { saveStop(stop("a", "d1", 1).copy(notes = "带伞"), "d1") })
        assertTrue(changes { setMode("leg-a-b", TransportMode.Walk) })
        assertTrue(changes { addDay() })
        assertTrue(changes { setStartDate(LocalDate.parse("2027-03-01")) })
        assertTrue(changes { addStop("d2") { o, t -> stop("x", "d2", o).copy(startMinutes = t) } })
        assertTrue(changes { reorder(listOf(StopLayout.Item.DayHeader("d1"), StopLayout.Item.StopRef("b"), StopLayout.Item.StopRef("a"))) })
    }

    @Test
    fun `跨天拖动后路段跟着新顺序走`() = runTest {
        val s = store()
        val r = editor(s).reorder(
            listOf(StopLayout.Item.DayHeader("d1"), StopLayout.Item.StopRef("a"), StopLayout.Item.DayHeader("d2"), StopLayout.Item.StopRef("c"), StopLayout.Item.StopRef("b")),
        )
        assertTrue(r!!.crossDay)
        assertEquals(listOf("c", "b"), s.names("d2"))
        assertEquals(setOf("a" to "c", "c" to "b"), s.agg.legs.map { it.fromStopId to it.toStopId }.toSet())
    }

    @Test
    fun `编辑先停掉正在跑的核对 做完没有新核对就接着跑 不能悄悄少算几段`() = runTest {
        val s = store()
        var started = 0
        val stopped = CompletableDeferred<Unit>()
        val e = editor(s) { started++; try { awaitCancellation() } finally { stopped.complete(Unit) } }
        e.exclusive { e.measureQuietly(1) }
        runCurrent()
        assertEquals(1, started)
        e.addDay()
        assertTrue(stopped.isCompleted)
        runCurrent()
        assertEquals(2, started)
    }

    @Test
    fun `删天后面的日期往前接 最后一天删不掉`() = runTest {
        val s = store()
        val e = editor(s)
        assertTrue(e.deleteDay("d1"))
        assertEquals(listOf(Triple("d2", 1, "2027-02-01")), s.agg.days.map { Triple(it.id, it.index, it.date) })
        assertEquals(listOf("c"), s.agg.stops.map { it.id })
        assertFalse(e.deleteDay("d2"))
    }

    @Test
    fun `那天已经没了就不能往里加站 否则成了看不见的站`() = runTest {
        val s = store()
        val e = editor(s)
        val before = s.agg
        assertNull(e.addStop("gone") { o, _ -> stop("x", "gone", o) })
        assertNull(e.restoreStop(stop("x", "gone", 1)))
        e.saveStop(stop("a", "d1", 1), "gone")
        assertEquals(before, s.agg)
    }

    @Test
    fun `换交通方式只作废规划路线 实拍轨迹留着`() = runTest {
        val s = store()
        s.agg = s.agg.copy(legs = s.agg.legs.map { it.copy(planned = route, actual = route.copy(source = RouteSource.Gps)) })
        editor(s).setMode("leg-a-b", TransportMode.Walk)
        val leg = s.agg.legs.first { it.id == "leg-a-b" }
        assertEquals(TransportMode.Walk, leg.mode)
        assertNull(leg.planned)
        assertEquals(RouteSource.Gps, leg.actual?.source)
    }
}

package com.tripreel.core.domain.guide

import com.tripreel.core.model.Day
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** 途中只看一眼手机：指错「今天」或「下一站」，人就走错地方。 */
class OnTripTest {
    private val trip = Trip(id = "t", name = "x", days = 3, startDate = "2026-05-01")
    private val days = (1..3).map { Day("d$it", "t", it) }
    private fun d(day: Int) = LocalDate.of(2026, 5, day)
    private fun stop(id: String, order: Int, start: Int? = null, end: Int? = null) =
        Stop(id, "d1", order, id, StayType.Attraction, startMinutes = start, endMinutes = end)

    @Test
    fun `首日和末日都算途中`() {
        assertEquals(TripStage.Before, TripStage.of(trip, LocalDate.of(2026, 4, 30)))
        assertEquals(TripStage.During, TripStage.of(trip, d(1)))
        assertEquals(TripStage.During, TripStage.of(trip, d(3)))
        assertEquals(TripStage.After, TripStage.of(trip, d(4)))
        assertEquals(TripStage.Before, TripStage.of(trip.copy(startDate = null), d(1)))
    }

    @Test
    fun `今天按出发日推第几天 不在途中就没有今天`() {
        assertEquals("d2", OnTrip.today(trip, days, d(2))?.id)
        assertNull(OnTrip.today(trip, days, d(9)))
    }

    @Test
    fun `还在停留时间内的站仍是当前目标 过了才换下一站`() {
        val stops = listOf(stop("b", 2, 660), stop("a", 1, 540, 640))
        assertEquals("a", OnTrip.next(stops, 600)?.id)
        assertEquals("b", OnTrip.next(stops, 640)?.id)
        assertNull(OnTrip.next(stops, 1200))
    }

    @Test
    fun `没填时间的站不会被跳过`() {
        val stops = listOf(stop("a", 1, 540, 600), stop("b", 2), stop("c", 3, 900))
        assertEquals("b", OnTrip.next(stops, 700)?.id)
    }

    @Test
    fun `首页先放正在进行的 再放最近要出发的`() {
        val soon = trip.copy(id = "soon", startDate = "2026-06-01")
        val later = trip.copy(id = "later", startDate = "2026-09-01")
        val broken = trip.copy(id = "broken", startDate = "2026-5")
        assertEquals("t", OnTrip.focus(listOf(later, soon, trip), d(2))?.id)
        assertEquals("soon", OnTrip.focus(listOf(broken, later, soon, trip), d(20))?.id)
        assertNull(OnTrip.focus(listOf(trip, broken), d(20)))
    }
}

package com.tripreel.app.ui.trips

import com.tripreel.core.model.Trip
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripPhaseTest {

    private fun trip(start: String?, days: Int) =
        Trip(id = "t", name = "n", startDate = start, days = days)

    @Test
    fun `无出发日期没有阶段`() {
        assertNull(tripPhase(trip(null, 3), LocalDate.of(2026, 11, 25)))
    }

    @Test
    fun `非法日期容错为无阶段`() {
        assertNull(tripPhase(trip("11-25", 3), LocalDate.of(2026, 11, 25)))
    }

    @Test
    fun `未来出发是行前带倒计时`() {
        val (post, days) = tripPhase(trip("2026-12-01", 3), LocalDate.of(2026, 11, 25))!!
        assertEquals(false, post)
        assertEquals(6L, days)
    }

    @Test
    fun `行程进行中仍算行前倒计时为负`() {
        val (post, days) = tripPhase(trip("2026-11-24", 3), LocalDate.of(2026, 11, 25))!!
        assertEquals(false, post)
        assertEquals(-1L, days)
    }

    @Test
    fun `结束日在今天之前是行后`() {
        val (post, days) = tripPhase(trip("2026-11-20", 3), LocalDate.of(2026, 11, 25))!!
        assertEquals(true, post)
        assertEquals(0L, days)
    }

    @Test
    fun `最后一天正是今天仍算行前`() {
        val (post, _) = tripPhase(trip("2026-11-23", 3), LocalDate.of(2026, 11, 25))!!
        assertEquals(false, post)
    }
}

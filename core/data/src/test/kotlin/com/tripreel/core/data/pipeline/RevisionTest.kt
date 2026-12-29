package com.tripreel.core.data.pipeline

import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.Day
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Test

class RevisionTest {
    private fun stop(id: String, day: String, order: Int) = Stop(id, day, order, id, StayType.Attraction)

    @Test
    fun `增删移套用到最新行程`() {
        val agg = TripAggregate(
            Trip(id = "t", name = "n", days = 2),
            listOf(Day("d1", "t", 1), Day("d2", "t", 2)),
            listOf(stop("a", "d1", 1), stop("b", "d1", 2), stop("c", "d2", 1)),
            emptyList(),
        )
        val change = Revision(
            "",
            listOf(
                ReviseOp("delete", id = "s1"),
                ReviseOp("update", id = "s2", day = 2, after = "start"),
                ReviseOp("add", day = 1, name = "新"),
                ReviseOp("delete", id = "s99"),
            ),
            mapOf("s1" to "a", "s2" to "b", "s3" to "c"),
            emptyMap(),
            emptyMap(),
        ).apply(agg)
        assertEquals(setOf("a"), change.deleteIds)
        val byName = change.upserts.associateBy { it.name }
        assertEquals("d2" to 1, byName.getValue("b").let { it.dayId to it.order })
        assertEquals(2, byName.getValue("c").order)
        assertEquals("d1" to 1, byName.getValue("新").let { it.dayId to it.order })
    }
}

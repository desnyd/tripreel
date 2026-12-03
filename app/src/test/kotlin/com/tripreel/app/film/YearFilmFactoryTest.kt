package com.tripreel.app.film

import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YearFilmFactoryTest {

    private fun trip(id: String, start: String?, days: Int) = Trip(
        id = id, name = "行程$id", startDate = start, days = days,
    )

    private fun aggOf(t: Trip, dayCount: Int, stopsPerDay: Int, withCoord: Boolean, withLegKm: Double? = null): TripAggregate {
        val days = (1..dayCount).map { Day("d-${t.id}-$it", t.id, it, date = t.startDate, city = "城市$it") }
        val stops = ArrayList<Stop>()
        days.forEach { d ->
            (1..stopsPerDay).forEach { i ->
                stops += Stop(
                    id = "s-${d.id}-$i", dayId = d.id, order = i, name = "站${d.index}-$i",
                    type = StayType.Attraction, coord = if (withCoord) LatLng(30.0 + i * 0.01, 100.0 + d.index * 0.01) else null,
                )
            }
        }
        val legs = if (withLegKm != null && stops.size >= 2) {
            listOf(
                Leg(
                    id = "l1-${t.id}", fromStopId = stops[0].id, toStopId = stops[1].id, mode = TransportMode.Car,
                    planned = RouteGeometry(RouteSource.Planned, emptyList(), distanceKm = withLegKm),
                ),
            )
        } else emptyList()
        return TripAggregate(t, days, stops, legs)
    }

    private fun mediaOf(id: String, stopId: String?) =
        MediaRef(id = id, uri = "content://m/$id", kind = MediaKind.Photo, stopId = stopId)

    @Test
    fun `空年份返回 null`() {
        assertNull(YearFilmFactory.build(2026, emptyList()))
        val other = YearFilmFactory.Input(trip("a", "2025-05-01", 1).let { aggOf(it, 1, 1, true) }, emptyList())
        assertNull(YearFilmFactory.build(2026, listOf(other)))
    }

    @Test
    fun `每段旅程合成一天且 DAY 卡显示旅程名`() {
        val t1 = trip("a", "2026-03-01", 2)
        val t2 = trip("b", "2026-07-10", 1)
        val a1 = aggOf(t1, 2, 2, true)
        val a2 = aggOf(t2, 1, 2, true)
        val inputs = listOf(
            YearFilmFactory.Input(a1, listOf(mediaOf("a-m1", a1.stops[0].id))),
            YearFilmFactory.Input(a2, listOf(mediaOf("b-m1", a2.stops[0].id))),
        )
        val (agg, media) = YearFilmFactory.build(2026, inputs)!!
        assertEquals("year-2026", agg.trip.id)
        assertEquals("2026 · 年度回顾", agg.trip.name)
        assertEquals(2, agg.days.size)
        assertEquals("行程a", agg.days[0].city)
        assertEquals("行程b", agg.days[1].city)
        // 有媒体的旅程：只保留有媒体的站（各 1 个）
        assertEquals(1, agg.stops.count { it.dayId == "yd-a" })
        assertEquals(1, agg.stops.count { it.dayId == "yd-b" })
        assertEquals(2, media.size)
        assertEquals("2026-03-01", agg.trip.startDate)
    }

    @Test
    fun `无媒体旅程退回全部有坐标站`() {
        val t1 = trip("a", "2026-03-01", 2)
        val a1 = aggOf(t1, 2, 3, true)
        val (agg, _) = YearFilmFactory.build(2026, listOf(YearFilmFactory.Input(a1, emptyList())))!!
        assertEquals(6, agg.stops.size)
        // 顺序 = 原 dayIndex*1000+order 拍平后重编号
        assertEquals((1..6).toList(), agg.stops.map { it.order })
    }

    @Test
    fun `origin 汇总城市数与里程`() {
        val t1 = trip("a", "2026-03-01", 2)
        val a1 = aggOf(t1, 2, 2, true, withLegKm = 120.4)
        val (agg, _) = YearFilmFactory.build(2026, listOf(YearFilmFactory.Input(a1, emptyList())))!!
        // 站全部保留（无媒体退坐标站），里程取腿实测
        assertEquals(4, agg.stops.size)
        assertEquals("2 城 · 120 公里", agg.trip.origin)
    }

    @Test
    fun `yearsOf 去重降序`() {
        val trips = listOf(trip("a", "2025-01-01", 1), trip("b", "2026-06-01", 1), trip("c", "2026-12-01", 1), trip("d", null, 1))
        assertEquals(listOf(2026, 2025), YearFilmFactory.yearsOf(trips))
    }
}

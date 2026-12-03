package com.tripreel.app.film

import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.film.TravelScene
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.Stop
import com.tripreel.core.model.StayType
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmTimelineFactoryTest {

    private val c1 = LatLng(25.60, 100.20)
    private val c2 = LatLng(25.70, 100.30)

    private fun agg(legs: List<Leg>, extraStops: List<Stop> = emptyList()) = TripAggregate(
        trip = Trip(id = "t1", name = "大理测试", origin = "上海", destination = "大理", days = 1),
        days = listOf(Day(id = "t1-d1", tripId = "t1", index = 1, city = "大理")),
        stops = listOf(
            Stop(id = "s1", dayId = "t1-d1", order = 1, name = "洱海", type = StayType.Attraction, coord = c1, verified = true),
            Stop(id = "s2", dayId = "t1-d1", order = 2, name = "古城", type = StayType.Attraction, coord = c2, verified = true),
        ) + extraStops,
        legs = legs,
    )

    private fun media(id: String, stopId: String?, taken: Long?, kind: MediaKind = MediaKind.Photo) =
        MediaRef(id = id, uri = "content://m/$id", kind = kind, stopId = stopId, takenAt = taken)

    @Test
    fun `无坐标站被剔除并计数`() {
        val p = FilmTimelineFactory.prepare(
            agg(emptyList(), extraStops = listOf(Stop(id = "s3", dayId = "t1-d1", order = 3, name = "野站", type = StayType.Other))),
            emptyList(), 1080,
        )
        assertNotNull(p)
        assertEquals(1, p!!.skippedStops)
        assertEquals(0, p.usedMedia)
    }

    @Test
    fun `actual 轨迹优先于 planned 且里程时长随 actual`() {
        val leg = Leg(
            id = "l1", fromStopId = "s1", toStopId = "s2", mode = TransportMode.HighspeedRail,
            planned = RouteGeometry(RouteSource.Planned, listOf(c1, c2), distanceKm = 50.0, durationMin = 40.0),
            actual = RouteGeometry(
                RouteSource.Gps,
                (0..5).map { LatLng(25.60 + it * 0.02, 100.20 + it * 0.02) },
                distanceKm = 55.0, durationMin = 50.0,
            ),
        )
        val p = FilmTimelineFactory.prepare(agg(listOf(leg)), emptyList(), 1080)!!
        val travel = p.timeline.scenes.map { it.first }.filterIsInstance<TravelScene>().single()
        assertEquals(55.0, travel.distanceKm, 1e-9)
        assertEquals(50.0, travel.durationMin!!, 1e-9)
        assertEquals(120, travel.path.size) // resample 120 + 平滑保点数
        assertEquals(1, p.dayPillBySceneKey["l1"])
    }

    @Test
    fun `媒体按拍摄时间取最早3条 未归类不进片`() {
        val m = listOf(
            media("m4", "s1", 400), media("m1", "s1", 100), media("m3", "s1", 300), media("m2", "s1", 200),
            media("mv", "s2", 500, MediaKind.Video),
            media("mx", null, 150),
        )
        val p = FilmTimelineFactory.prepare(agg(emptyList()), m, 1080)!!
        assertEquals(4, p.usedMedia)
        assertEquals(1, p.skippedMedia)
        assertTrue(p.mediaUris.keys.containsAll(listOf("m1", "m2", "m3", "mv")))
        assertNull(p.mediaUris["m4"])
        assertNull(p.mediaUris["mx"])
    }

    @Test
    fun `全部无坐标返回 null 且 tripSub 拼接`() {
        val empty = TripAggregate(
            trip = Trip(id = "t9", name = "空", days = 1),
            days = listOf(Day(id = "t9-d1", tripId = "t9", index = 1)),
            stops = listOf(Stop(id = "x", dayId = "t9-d1", order = 1, name = "x", type = StayType.Other)),
            legs = emptyList(),
        )
        assertNull(FilmTimelineFactory.prepare(empty, emptyList(), 1080))
        val p = FilmTimelineFactory.prepare(agg(emptyList()), emptyList(), 1080)!!
        assertEquals("上海 → 大理", p.tripSub)
    }

    @Test
    fun `预算钳制 超长素材裁到90s内`() {
        // 3 天 × 2 站 × 3 条 15s 视频：不钳制约 250s+，必须裁进 90s 预算
        val days = (1..3).map { Day(id = "tb-d$it", tripId = "tb", index = it, city = "大理") }
        val stops = days.flatMap { d ->
            (1..2).map { i ->
                Stop(
                    id = "${d.id}-s$i", dayId = d.id, order = i, name = "站${d.index}-$i",
                    type = StayType.Attraction,
                    coord = LatLng(25.60 + d.index * 0.05 + i * 0.02, 100.20 + i * 0.03),
                    verified = true,
                )
            }
        }
        val media = stops.flatMap { s ->
            (1..3).map { n ->
                MediaRef(
                    id = "${s.id}-m$n", uri = "content://m/${s.id}-m$n", kind = MediaKind.Video,
                    stopId = s.id, takenAt = n * 100L, durationMs = 15_000L,
                )
            }
        }
        val p = FilmTimelineFactory.prepare(
            TripAggregate(
                trip = Trip(id = "tb", name = "预算测试", days = 3),
                days = days, stops = stops, legs = emptyList(),
            ),
            media, 1080,
        )!!
        assertTrue("totalMs=${p.timeline.totalMs} 应 ≤90000", p.timeline.totalMs <= 90_000L)
        assertTrue("应裁掉素材", p.skippedMedia > 0)
        assertTrue("usedMedia 应小于全量 18", p.usedMedia < 18)
    }
}

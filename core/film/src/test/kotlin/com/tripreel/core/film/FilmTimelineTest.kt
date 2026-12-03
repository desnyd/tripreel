package com.tripreel.core.film

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmTimelineTest {

    private val a = FilmStop("a", "甲站", LatLng(30.00, 120.00))
    private val b = FilmStop("b", "乙站", LatLng(30.10, 120.00))
    private val c = FilmStop("c", "丙站", LatLng(30.20, 120.10))

    private val day1 = FilmDay(
        index = 1, city = "杭州",
        stops = listOf(a, b),
        legs = listOf(TravelLegInput("leg-ab", TransportMode.Car, 11.1, path = listOf(a.coord, b.coord))),
    )
    private val day2 = FilmDay(
        index = 2, city = "绍兴",
        stops = listOf(c),
        legs = emptyList(),
    )

    @Test
    fun `总时长等于各场景之和且含首尾卡`() {
        val tl = buildTripTimeline(listOf(day1, day2), mediaByStop = emptyMap())
        assertTrue(tl.scenes.first().first is IntroScene)
        assertTrue(tl.scenes.last().first is OutroScene)
        val sum = tl.scenes.sumOf { it.first.durationMs }
        assertEquals(sum, tl.totalMs)
    }

    @Test
    fun `照片2600 视频min dur 15000 加500 无媒体2200`() {
        assertEquals(2600L, CameraGrammar.IMAGE_MS)
        assertEquals(2200L, CameraGrammar.NO_MEDIA_MS)
        assertEquals(5500L, CameraGrammar.videoShowcaseMs(5000))
        assertEquals(15500L, CameraGrammar.videoShowcaseMs(60_000))
        val tl = buildTripTimeline(
            listOf(day1.copy(legs = emptyList())),
            mediaByStop = mapOf("a" to listOf(FilmMedia("m1", MediaKind.Video, 5000, "午后的湖"))),
        )
        val showcase = tl.scenes.map { it.first }.filterIsInstance<ShowcaseScene>().first()
        assertEquals(5500L, showcase.durationMs)
        assertEquals("午后的湖", showcase.caption)
    }

    @Test
    fun `cameraAt 恒锁正北 pitch42`() {
        val tl = buildTripTimeline(listOf(day1), mediaByStop = emptyMap())
        var t = 0L
        while (t < tl.totalMs) {
            val cam = tl.cameraAt(t)
            assertEquals(0.0, cam.bearing, 1e-9)
            assertEquals(42.0, cam.pitch, 1e-9)
            t += 137
        }
    }

    @Test
    fun `vehicleAt 段起点终点等于路径端点且仅Travel可见`() {
        val tl = buildTripTimeline(listOf(day1), mediaByStop = emptyMap())
        val (travel, start) = tl.scenes.first { it.first is TravelScene }
        val sc = travel as TravelScene
        val v0 = tl.vehicleAt(start)
        val v1 = tl.vehicleAt(start + sc.durationMs - 1)
        assertTrue(v0.visible && v1.visible)
        assertEquals(a.coord.lat, tl.vehicleAt(start).pos.lat, 1e-9)
        assertEquals(b.coord.lng, v1.pos.lng, 1e-6)
        // 非 Travel 时段不可见
        assertFalse(tl.vehicleAt(0L).visible)
    }

    @Test
    fun `zoomForSpan 单调递减且有下限`() {
        val z1 = CameraGrammar.zoomForSpan(1.0, 30.0, 1080)
        val z2 = CameraGrammar.zoomForSpan(5.0, 30.0, 1080)
        val z3 = CameraGrammar.zoomForSpan(80.0, 30.0, 1080)
        assertTrue("$z1>$z2>$z3", z1 > z2 && z2 > z3)
        val zFloor = CameraGrammar.zoomForSpan(5000.0, 30.0, 1080)
        assertEquals(CameraGrammar.ZOOM_FLOOR, zFloor, 1e-9)
    }

    @Test
    fun `超过150km段固定概览 超800km地球投影`() {
        val longDay = FilmDay(
            index = 1, city = null,
            stops = listOf(a, c),
            legs = listOf(TravelLegInput("leg-long", TransportMode.Train, 900.0, path = listOf(a.coord, c.coord))),
        )
        val tl = buildTripTimeline(listOf(longDay), mediaByStop = emptyMap())
        val (travel, start) = tl.scenes.first { it.first is TravelScene }
        val cam = tl.cameraAt(start + (travel as com.tripreel.core.film.TravelScene).durationMs / 2)
        assertEquals(CameraGrammar.ZOOM_GLOBE, cam.zoom, 1e-9)
        assertTrue(cam.globe)
    }

    @Test
    fun `traveledPathAt 单调不减`() {
        val tl = buildTripTimeline(listOf(day1), mediaByStop = emptyMap())
        var prev = 0
        var t = 0L
        while (t < tl.totalMs) {
            val n = tl.traveledPathAt(t).size
            assertTrue("t=$t $n<$prev", n >= prev)
            prev = n
            t += 199
        }
        assertEquals(0, tl.traveledPathAt(0).size)
    }

    @Test
    fun `多天才出日卡 单天不出`() {
        val multi = buildTripTimeline(listOf(day1, day2), mediaByStop = emptyMap())
        val single = buildTripTimeline(listOf(day1), mediaByStop = emptyMap())
        assertEquals(2, multi.scenes.map { it.first }.filterIsInstance<DayCardScene>().size)
        assertEquals(0, single.scenes.map { it.first }.filterIsInstance<DayCardScene>().size)
    }

    @Test
    fun `frameCount 与 frameTimes 一致 30fps`() {
        val tl = buildTripTimeline(listOf(day1), mediaByStop = emptyMap())
        val frames = tl.frameTimes(30)
        assertEquals(tl.frameCount(30), frames.size)
        assertEquals(0L, frames.first())
        assertEquals(1000L / 30 * 1.0, (frames[1] - frames[0]).toDouble(), 1.0)
    }

    @Test
    fun `pace 半速 全场景等比缩短`() {
        val std = buildTripTimeline(listOf(day1, day2), mediaByStop = emptyMap())
        val fast = buildTripTimeline(listOf(day1, day2), mediaByStop = emptyMap(), pace = 0.5)
        assertEquals(std.scenes.size, fast.scenes.size)
        std.scenes.zip(fast.scenes).forEach { (s, f) ->
            assertEquals((s.first.durationMs * 0.5).toLong().coerceAtLeast(300L), f.first.durationMs)
        }
    }

    @Test
    fun `fadeAlpha 首尾渐入渐出中段全亮`() {
        assertEquals(0f, fadeAlpha(0L, 0L, 3000L), 0.001f)
        assertEquals(1f, fadeAlpha(1500L, 0L, 3000L), 0.001f)
        assertEquals(0f, fadeAlpha(3000L, 0L, 3000L), 0.001f)
        assertEquals(0.5f, fadeAlpha(130L, 0L, 3000L), 0.001f)
        // 短场景不淡出（避免全程半透明）
        assertEquals(1f, fadeAlpha(100L, 0L, 400L), 0.001f)
    }
}

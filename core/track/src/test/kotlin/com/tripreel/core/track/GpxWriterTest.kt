package com.tripreel.core.track

import com.tripreel.core.model.LatLng
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 写出→解析 往返一致性（App 内录轨迹复用导入管线的前提）。 */
class GpxWriterTest {

    @Test
    fun `写出再解析 点数与名字保持`() {
        val pts = listOf(
            TrackPoint(LatLng(30.25, 120.15), 12.0, 1_766_000_000_000L),
            TrackPoint(LatLng(30.26, 120.16), 15.5, 1_766_000_010_000L),
            TrackPoint(LatLng(30.27, 120.17), null, 1_766_000_020_000L),
        )
        val xml = GpxWriter.toGpx("杭州·录制 <测试&特殊>", pts)
        val track = GpxParser.parse(xml)
        assertEquals("杭州·录制 <测试&特殊>", track.name)
        assertEquals(3, track.points.size)
        assertEquals(30.25, track.points.first().coord.lat, 1e-9)
        assertEquals(12.0, track.points.first().eleM!!, 1e-6)
        assertEquals(1_766_000_000_000L, track.points.first().epochMs)
    }

    @Test
    fun `往返后距离与均速吻合`() {
        val t0 = 1_766_000_000_000L
        val pts = (0..10).map { i ->
            TrackPoint(LatLng(30.25 + i * 0.01, 120.15), null, t0 + i * 20_000L)
        }
        val a = GpxParser.parse(GpxWriter.toGpx(null, pts))
        val b = GpxParser.parse(GpxWriter.toGpx(null, pts))
        assertEquals(a.distanceKm, b.distanceKm, 1e-9)
        assertTrue(a.distanceKm > 1.0)
        // 每 0.01° ≈ 1.11km / 20s ≈ 200km/h → 推断高铁档
        assertEquals(com.tripreel.core.model.TransportMode.HighspeedRail, a.inferredMode)
    }

    @Test
    fun `少于两点拒绝写出`() {
        assertTrue(runCatching { GpxWriter.toGpx(null, listOf(TrackPoint(LatLng(1.0, 2.0)))) }.isFailure)
    }
}

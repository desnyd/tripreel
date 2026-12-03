package com.tripreel.core.track

import com.tripreel.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxParserTest {

    private val gpx2 = """
        <gpx version="1.1"><trk><name>T</name><trkseg>
        <trkpt lat="30.0" lon="120.0"><ele>10</ele><time>2026-11-20T01:00:00Z</time></trkpt>
        <trkpt lat="30.1" lon="120.0"><ele>20</ele><time>2026-11-20T01:10:00Z</time></trkpt>
        </trkseg></trk></gpx>
    """.trimIndent()

    @Test
    fun `两点距离与时长`() {
        val t = GpxParser.parse(gpx2)
        assertEquals("T", t.name)
        assertEquals(2, t.points.size)
        // 0.1 度纬度 ≈ 11.12km
        assertTrue("distance=${t.distanceKm}", t.distanceKm in 11.0..11.3)
        assertEquals(1.0 / 6.0, t.durationHours!!, 1e-6)
    }

    @Test
    fun `无时间戳 movingAvg 为 null 推断模式退化 Car`() {
        val gpx = """
            <gpx><trk><trkseg>
            <trkpt lat="30.0" lon="120.0"/><trkpt lat="30.01" lon="120.0"/>
            </trkseg></trk></gpx>
        """.trimIndent()
        val t = GpxParser.parse(gpx)
        assertNull(t.movingAvgKmh)
        assertEquals(com.tripreel.core.model.TransportMode.Car, t.inferredMode)
    }

    @Test
    fun `均速分档 飞机档`() {
        // 111km 用时 20min ≈ 334km/h → Airplane
        val gpx = """
            <gpx><trk><trkseg>
            <trkpt lat="30.0" lon="120.0"><time>2026-11-20T01:00:00Z</time></trkpt>
            <trkpt lat="31.0" lon="120.0"><time>2026-11-20T01:20:00Z</time></trkpt>
            </trkseg></trk></gpx>
        """.trimIndent()
        assertEquals(com.tripreel.core.model.TransportMode.Flight, GpxParser.parse(gpx).inferredMode)
    }

    @Test
    fun `少于两点抛异常`() {
        var thrown = false
        try {
            GpxParser.parse("<gpx><trk><trkseg><trkpt lat=\"1\" lon=\"2\"/></trkseg></trk></gpx>")
        } catch (e: IllegalArgumentException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun `DOCTYPE 被拒绝 XXE防护`() {
        var thrown = false
        try {
            GpxParser.parse("<?xml version=\"1.0\"?><!DOCTYPE gpx [<!ENTITY x \"30\">]><gpx><trk><trkseg><trkpt lat=\"&x;\" lon=\"1\"/><trkpt lat=\"31\" lon=\"1\"/></trkseg></trk></gpx>")
        } catch (e: Exception) {
            thrown = true
        }
        assertTrue(thrown)
    }
}

class PolylineOpsTest {

    private val line = listOf(LatLng(0.0, 0.0), LatLng(0.0, 1.0), LatLng(0.0, 2.0))

    @Test
    fun `resample 保端点且点数正确`() {
        val r = PolylineOps.resample(line, 10)
        assertEquals(10, r.size)
        assertEquals(0.0, r.first().lng, 1e-9)
        assertEquals(2.0, r.last().lng, 1e-9)
    }

    @Test
    fun `smooth 保端点`() {
        val s = PolylineOps.smooth(line)
        assertEquals(0.0, s.first().lng, 1e-9)
        assertEquals(2.0, s.last().lng, 1e-9)
    }

    @Test
    fun `pointAt 端点与中点`() {
        assertEquals(0.0, PolylineOps.pointAt(line, 0.0).lng, 1e-9)
        assertEquals(2.0, PolylineOps.pointAt(line, 1.0).lng, 1e-9)
        assertEquals(1.0, PolylineOps.pointAt(line, 0.5).lng, 1e-6)
    }

    @Test
    fun `bearingAt 正东为90度`() {
        assertEquals(90.0, PolylineOps.bearingAt(line, 0.0), 1.0)
    }

    @Test
    fun `bearingAt 正北为0度`() {
        val north = listOf(LatLng(0.0, 120.0), LatLng(1.0, 120.0))
        assertEquals(0.0, PolylineOps.bearingAt(north, 0.0), 1.0)
    }

    @Test
    fun `splitByFractions 两等分共享切点且保端点`() {
        val vline = listOf(LatLng(0.0, 0.0), LatLng(1.0, 0.0), LatLng(2.0, 0.0))
        val parts = PolylineOps.splitByFractions(vline, listOf(0.5, 0.5))
        assertEquals(2, parts.size)
        assertEquals(vline.first(), parts[0].first())
        assertEquals(vline.last(), parts[1].last())
        assertEquals(parts[0].last(), parts[1].first())
        assertEquals(1.0, parts[0].last().lat, 1e-9)
    }

    @Test
    fun `splitByFractions 非归一化占比三段首尾相接`() {
        val east = (0..10).map { LatLng(0.0, it * 0.1) }
        val parts = PolylineOps.splitByFractions(east, listOf(1.0, 1.0, 2.0))
        assertEquals(3, parts.size)
        assertEquals(east.first(), parts.first().first())
        assertEquals(east.last(), parts.last().last())
        assertEquals(parts[0].last(), parts[1].first())
        assertEquals(parts[1].last(), parts[2].first())
        // 1:1:2 → 第三段最长
        assertTrue(parts[2].size >= parts[0].size)
    }
}

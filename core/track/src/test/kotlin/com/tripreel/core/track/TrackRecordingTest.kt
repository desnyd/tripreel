package com.tripreel.core.track

import com.tripreel.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackRecordingTest {

    private fun p(lat: Double, t: Long) = TrackPoint(LatLng(lat, 100.0), 1800.5, t)

    @Test
    fun `进程被杀时写了一半的最后一行不能当成有效点`() {
        val whole = TrackLog.encode(p(25.123456, 1_000)) + TrackLog.encode(TrackPoint(LatLng(25.2, 100.0), null, 4_000))
        assertEquals(2, TrackLog.decode(whole).size)
        assertNullEle(TrackLog.decode(whole)[1])

        // 四个字段都在、只差换行：时间戳仍可能被截短，照样不认
        val cut = whole + "25.3,100.0,1800,7"
        assertEquals(TrackLog.decode(whole), TrackLog.decode(cut))
        assertTrue(TrackLog.decode("").isEmpty())
    }

    private fun assertNullEle(p: TrackPoint) = assertEquals(null, p.eleM)

    @Test
    fun `GPS 在线时网络定位不掺进来，断档后才补位`() {
        val f = TrackFilter()
        assertTrue(f.accept(p(25.000, 0), fromGps = true))
        assertFalse(f.accept(p(25.010, 3_000), fromGps = false))
        assertTrue(f.accept(p(25.001, 6_000), fromGps = true))
        assertEquals("里程只算 GPS 那两点", 0.111, f.km, 0.002)
        assertTrue(f.accept(p(25.020, 60_000), fromGps = false))
    }

    @Test
    fun `原地抖动和迟到的旧定位不计入`() {
        val f = TrackFilter()
        f.accept(p(25.0, 10_000), fromGps = true)
        assertFalse(f.accept(p(25.000005, 13_000), fromGps = true))
        assertFalse(f.accept(p(25.5, 5_000), fromGps = true))
        assertEquals(1, f.count)
        assertEquals(0.0, f.km, 0.0)
    }

    @Test
    fun `从落盘恢复后里程接着累计而不是从零开始`() {
        val pts = listOf(p(25.000, 0), p(25.001, 3_000), p(25.002, 6_000))
        val live = TrackFilter().also { f -> pts.forEach { f.accept(it, fromGps = true) } }
        val restored = TrackFilter().also { it.restore(TrackLog.decode(pts.joinToString("") { p -> TrackLog.encode(p) })) }
        assertEquals(live.km, restored.km, 1e-9)
        assertEquals(live.count, restored.count)
        assertTrue(restored.accept(p(25.003, 9_000), fromGps = true))
    }
}

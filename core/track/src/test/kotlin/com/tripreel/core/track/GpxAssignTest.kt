package com.tripreel.core.track

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxAssignTest {

    private fun stop(id: String, dayId: String, order: Int, lat: Double, lng: Double) = Stop(
        id = id, dayId = dayId, order = order, name = id,
        type = StayType.Attraction, coord = LatLng(lat, lng), verified = true,
    )

    private fun leg(id: String, from: String, to: String, km: Double?) = Leg(
        id = id, fromStopId = from, toStopId = to, mode = TransportMode.Car,
        planned = km?.let {
            com.tripreel.core.model.RouteGeometry(
                source = RouteSource.Planned,
                points = emptyList(),
                distanceKm = it,
            )
        },
    )

    private val stops = listOf(
        stop("s1", "d1", 1, 30.0, 120.0),
        stop("s2", "d1", 2, 30.1, 120.0),
        stop("s3", "d2", 1, 30.3, 120.0),
        stop("s4", "d2", 2, 30.6, 120.0),
    )
    private val legs = listOf(
        leg("L2", "s2", "s3", 22.0),  // 跨天
        leg("L3", "s3", "s4", 33.0),
        leg("L1", "s1", "s2", 11.0),  // 故意乱序给
    )
    private val dayOrder = mapOf("d1" to 1, "d2" to 2)

    @Test
    fun `orderedLegs 按行程时间序排列且跨天段插在两日之间`() {
        val ordered = GpxAssign.orderedLegs(legs, stops, dayOrder)
        assertEquals(listOf("L1", "L2", "L3"), ordered.map { it.id })
    }

    @Test
    fun `applyTrack 按里程占比拆分并写 actual 与来源`() {
        // 直线 30.0 → 30.66，共 0.66 度纬度 ≈ 73.3km，2 小时
        val pts = (0..66).map { i ->
            TrackPoint(
                coord = LatLng(30.0 + i * 0.01, 120.0),
                epochMs = 1_700_000_000_000L + i * (2 * 3_600_000L / 66),
            )
        }
        val track = Track(name = "T", points = pts, distanceKm = 0.0, movingAvgKmh = null)
        val ordered = GpxAssign.orderedLegs(legs, stops, dayOrder)
        val applied = GpxAssign.applyTrack(track, ordered, stops.associateBy { it.id }, "2026-11-23")
        assertEquals(3, applied.size)
        val l1 = applied[0].actual!!
        val l2 = applied[1].actual!!
        assertEquals(RouteSource.Gps, l1.source)
        assertEquals("GPX导入", l1.provenance?.source)
        // 占比 11:22:33 → 第一段约 1/6 路程
        val ratio = l1.distanceKm!! / (l1.distanceKm!! + l2.distanceKm!! + applied[2].actual!!.distanceKm!!)
        assertEquals(11.0 / 66.0, ratio, 0.05)
        // 时长按占比：第一段约 20 分钟（2h 总）
        assertEquals(20.0, l1.durationMin!!, 4.0)
        // 相邻段共享切点
        assertEquals(l1.points.last(), l2.points.first())
    }

    @Test
    fun `applyTrack 无时间戳则 durationMin 为 null`() {
        val pts = (0..20).map { TrackPoint(coord = LatLng(30.0 + it * 0.03, 120.0)) }
        val track = Track(null, pts, 0.0, null)
        val applied = GpxAssign.applyTrack(track, GpxAssign.orderedLegs(legs, stops, dayOrder), stops.associateBy { it.id }, "2026-11-23")
        assertTrue(applied.isNotEmpty())
        assertNull(applied[0].actual?.durationMin)
    }

    @Test
    fun `applyTrack 空轨迹返回空`() {
        val track = Track(null, listOf(TrackPoint(LatLng(0.0, 0.0))), 0.0, null)
        assertEquals(emptyList<Leg>(), GpxAssign.applyTrack(track, GpxAssign.orderedLegs(legs, stops, dayOrder), stops.associateBy { it.id }, "x"))
    }
}

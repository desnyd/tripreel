package com.tripreel.core.data

import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.amap.RouteResult
import com.tripreel.core.amap.WeatherDaily
import com.tripreel.core.data.pipeline.RouteMeasureService
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.TransportMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAMap(
    val drivingResult: RouteResult? = null,
    val walkResult: RouteResult? = null,
    val transitResult: RouteResult? = null,
    val drivingFails: Boolean = false,
    val transitFails: Boolean = false,
) : AMapClient {
    var drivingCalls = 0
    var walkCalls = 0
    var transitCalls = 0
    var lastCity1: String? = null
    var lastCity2: String? = null

    override suspend fun searchPlace(keywords: String, city: String?, types: String?, limit: Int): List<AmapPoi> = emptyList()

    override suspend fun resolvePoint(name: String, city: String?): LatLng? = null

    override suspend fun routeDriving(origin: LatLng, destination: LatLng, strategy: String): RouteResult {
        drivingCalls++
        if (drivingFails) throw RuntimeException("quota")
        return drivingResult ?: error("no fixture")
    }

    override suspend fun routeWalking(origin: LatLng, destination: LatLng): RouteResult {
        walkCalls++
        return walkResult ?: error("no fixture")
    }

    override suspend fun routeTransit(origin: LatLng, destination: LatLng, city1: String, city2: String): RouteResult {
        transitCalls++
        lastCity1 = city1
        lastCity2 = city2
        if (transitFails) throw RuntimeException("no route")
        return transitResult ?: error("no fixture")
    }

    override suspend fun forecast(city: String): List<WeatherDaily> = emptyList()
}

class RouteMeasureServiceTest {
    private val beijing = LatLng(39.9042, 116.4074)
    private val shanghai = LatLng(31.2304, 121.4737)
    private fun route(km: Double, min: Double) = RouteResult(km, min, listOf(beijing, shanghai), strategy = null)

    @Test
    fun `公路段走高德实测且标 Planned`() = runTest {
        val amap = FakeAMap(drivingResult = route(1261.5, 780.0))
        val svc = RouteMeasureService(amap, { "2026-11-23" })
        val g = svc.measureLeg(beijing, shanghai, TransportMode.Car)!!
        assertEquals(RouteSource.Planned, g.source)
        assertEquals(1261.5, g.distanceKm!!, 1e-9)
        assertEquals("amap-v3-driving", g.provenance!!.source)
        assertEquals("2026-11-23", g.provenance!!.queriedAt)
        assertEquals(1, amap.drivingCalls)
    }

    @Test
    fun `高铁段估算不落 Planned 且带约字标注`() = runTest {
        val amap = FakeAMap()
        val svc = RouteMeasureService(amap, { "2026-11-23" })
        val g = svc.measureLeg(beijing, shanghai, TransportMode.HighspeedRail)!!
        assertEquals(RouteSource.StraightLine, g.source)
        assertEquals(0, amap.drivingCalls) // 不许偷调驾车 API
        val km = g.distanceKm!!
        // 京沪大圆约 1067km，×1.33 ≈ 1419；放宽到 1200–1600 区间断言算法量级
        assertTrue("km=$km out of range", km in 1200.0..1600.0)
        assertTrue(g.provenance!!.source.startsWith("estimate:"))
    }

    @Test
    fun `航班段含 90 分钟地面时间`() = runTest {
        val svc = RouteMeasureService(FakeAMap(), { "2026-11-23" })
        val g = svc.measureLeg(beijing, shanghai, TransportMode.Flight)!!
        val flightOnlyMin = g.distanceKm!! / 750.0 * 60
        assertTrue(g.durationMin!! > flightOnlyMin + 89)
    }

    @Test
    fun `实测失败返回 null 不造假数据`() = runTest {
        val svc = RouteMeasureService(FakeAMap(drivingFails = true), { "2026-11-23" })
        assertNull(svc.measureLeg(beijing, shanghai, TransportMode.Car))
    }

    @Test
    fun `步行段用 walking 端点`() = runTest {
        val amap = FakeAMap(walkResult = route(1.8, 24.0))
        val svc = RouteMeasureService(amap, { "2026-11-23" })
        val g = svc.measureLeg(beijing, shanghai, TransportMode.Walk)!!
        assertEquals(RouteSource.Planned, g.source)
        assertEquals(1, amap.walkCalls)
        assertNotNull(g.provenance)
    }

    @Test
    fun `公交段有城市名走换乘实测`() = runTest {
        val amap = FakeAMap(transitResult = route(12.3, 43.0))
        val svc = RouteMeasureService(amap, { "2026-11-23" })
        val g = svc.measureLeg(beijing, shanghai, TransportMode.Bus, "杭州", "杭州")!!
        assertEquals(RouteSource.Planned, g.source)
        assertEquals("amap-v3-transit", g.provenance!!.source)
        assertEquals(1, amap.transitCalls)
        assertEquals("杭州", amap.lastCity1)
        assertEquals(0, amap.drivingCalls)
    }

    @Test
    fun `公交段缺城市名回落驾车`() = runTest {
        val amap = FakeAMap(drivingResult = route(9.9, 25.0))
        val svc = RouteMeasureService(amap, { "2026-11-23" })
        val g = svc.measureLeg(beijing, shanghai, TransportMode.Bus, null, null)!!
        assertEquals("amap-v3-driving", g.provenance!!.source)
        assertEquals(0, amap.transitCalls)
        assertEquals(1, amap.drivingCalls)
    }

    @Test
    fun `地铁段换乘失败回落估算不造假`() = runTest {
        val amap = FakeAMap(transitFails = true)
        val svc = RouteMeasureService(amap, { "2026-11-23" })
        val g = svc.measureLeg(beijing, shanghai, TransportMode.Subway, "上海", "上海")!!
        assertEquals(RouteSource.StraightLine, g.source)
        assertTrue(g.provenance!!.source.contains("transit"))
        assertEquals(0, amap.drivingCalls) // 轨交不许偷调驾车 API
    }
}

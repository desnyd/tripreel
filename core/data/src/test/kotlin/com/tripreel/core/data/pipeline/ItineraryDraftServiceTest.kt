package com.tripreel.core.data.pipeline

import com.tripreel.core.ai.LlmException
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.amap.RouteResult
import com.tripreel.core.amap.WeatherDaily
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteSource
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ItineraryDraftServiceTest {

    private val p1 = LatLng(27.10, 100.22) // 玉龙雪山
    private val p2 = LatLng(26.92, 100.26) // 丽江古城
    private val p3 = LatLng(26.87, 100.23) // 黑龙潭

    private val fixture = """
    {"destination":"丽江","days":[
      {"day":1,"title":"雪山","attractions":[
        {"id":"d1a1","name":"玉龙雪山","start_time":"09:00","end_time":"12:00","intro":"大索道","ticket":{"adult":100,"child":null},
         "travel_to_next":{"name":"丽江古城","distance_km":29.5,"minutes":52,"depart":"12:30","arrive":"13:22","mode":"car"}},
        {"id":"d1a2","name":"丽江古城","start_time":"13:30","end_time":"20:00","intro":"","travel_to_next":null}
      ],"lunch":"","dinner":"","accommodation":{"area":"古城","type":"民宿"}},
      {"day":2,"title":"水","attractions":[
        {"id":"d2a1","name":"黑龙潭","start_time":"09:00","end_time":"11:00","intro":"","travel_to_next":null}
      ],"lunch":"","dinner":""}
    ]}
    """.trimIndent()

    private class FakeLlm(private val reply: String, private val boom: Boolean = false) : LlmProvider {
        override val id = "fake"
        override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String {
            if (boom) throw LlmException("fake", "配额用尽")
            return reply
        }
    }

    private class FakeAMap : AMapClient {
        private val p1 = LatLng(27.100, 100.185)
        private val p2 = LatLng(26.872, 100.229)
        private val p3 = LatLng(26.886, 100.240)
        val known = mapOf(
            "玉龙雪山" to AmapPoi("B0A1", "玉龙雪山", p1, "景点", "丽江", "玉龙县", null, null, null),
            "丽江古城" to AmapPoi("B0A2", "丽江古城", p2, "景点", "丽江", "古城区", null, null, null),
            "黑龙潭" to AmapPoi("B0A3", "黑龙潭", p3, "景点", "丽江", "古城区", null, null, null),
        )
        var drivingCalls = 0
        var searchCalls = 0
        override suspend fun searchPlace(keywords: String, city: String?, types: String?, limit: Int): List<AmapPoi> {
            searchCalls++
            return known.entries.firstOrNull { keywords.contains(it.key) || it.key.contains(keywords) }?.let { listOf(it.value) } ?: emptyList()
        }

        override suspend fun resolvePoint(name: String, city: String?): LatLng? = searchPlace(name, city, null, 1).firstOrNull()?.location
        override suspend fun routeDriving(origin: LatLng, destination: LatLng, strategy: String): RouteResult {
            drivingCalls++
            return RouteResult(30.0, 50.0, listOf(origin, destination), strategy)
        }

        override suspend fun routeWalking(origin: LatLng, destination: LatLng) = RouteResult(1.0, 12.0, listOf(origin, destination), null)
        override suspend fun forecast(city: String): List<WeatherDaily> =
            listOf(WeatherDaily("2026-12-01", "晴", "多云", 2, 15), WeatherDaily("2026-12-02", "小雨", "阴", 3, 12))
    }

    private class FakeTripStore : TripStore {
        var saved: TripAggregate? = null
        override suspend fun loadAggregate(tripId: String): TripAggregate? = saved?.takeIf { it.trip.id == tripId }
        override suspend fun saveAggregate(agg: TripAggregate): Long {
            saved = agg
            return agg.trip.revision
        }

        override suspend fun upsertLeg(tripId: String, leg: Leg) {
            val cur = saved ?: return
            saved = cur.copy(legs = cur.legs.map { if (it.id == leg.id) leg else it })
        }
    }

    private fun service(llm: FakeLlm, amap: FakeAMap = FakeAMap(), store: FakeTripStore = FakeTripStore(), amapAvailable: () -> Boolean = { true }) =
        Triple(ItineraryDraftService(llm, amap, RouteMeasureService(amap, { "2026-11-23" }, { amapAvailable() }), store, amapAvailable), amap, store)

    private val req = ItineraryDraftService.Request(
        tripId = "t9", origin = "成都", destination = "丽江", days = 2,
        startDate = "2026-12-01", travelersText = "两个成年人",
    )

    @Test
    fun 成功路径入库并实测() = runTest {
        val (svc, amap, store) = service(FakeLlm(fixture))
        val out = svc.generate(req)
        assertTrue(out is ItineraryDraftService.Outcome.Success)
        val agg = store.saved!!
        assertEquals("丽江", agg.trip.name)
        assertEquals(2, agg.days.size)
        // Stop.id 统一前缀
        assertTrue(agg.stops.all { it.id.startsWith("t9-") })
        val snow = agg.stops.first { it.name == "玉龙雪山" }
        assertTrue(snow.verified)
        assertNotNull(snow.coord)
        // Leg 端点重映射 + 实测写入 planned
        val leg = agg.legs.first { it.fromStopId == "t9-d1a1" }
        assertEquals("t9-d1a2", leg.toStopId)
        val measured = store.saved!!.legs.first { it.id == leg.id }
        assertEquals(RouteSource.Planned, measured.planned?.source)
        assertEquals(30.0, measured.planned!!.distanceKm!!, 1e-9)
        assertEquals(2, amap.drivingCalls) // d1a1→d1a2 与跨天段
    }

    @Test
    fun 未校验站点进硬闸清单() = runTest {
        val broken = fixture.replace("黑龙潭", "根本不存在的景点XYZ")
        val (svc, _, store) = service(FakeLlm(broken))
        val out = svc.generate(req.copy())
        assertTrue(out is ItineraryDraftService.Outcome.Success)
        val un = (out as ItineraryDraftService.Outcome.Success).unresolved
        assertEquals(1, un.size)
        assertEquals(2, un[0].dayNumber)
        val stop = store.saved!!.stops.first { it.name.contains("根本不存在的景点XYZ") }
        assertEquals(false, stop.verified)
        assertNull(stop.coord)
    }

    @Test
    fun 坏JSON返回PARSE不入库() = runTest {
        val (svc, _, store) = service(FakeLlm("抱歉，我无法生成"))
        val out = svc.generate(req)
        assertTrue(out is ItineraryDraftService.Outcome.Failed)
        assertEquals("PARSE", (out as ItineraryDraftService.Outcome.Failed).stage)
        assertNull(store.saved)
    }

    @Test
    fun LLM异常返回LLM阶段() = runTest {
        val (svc, _, _) = service(FakeLlm("", boom = true))
        val out = svc.generate(req)
        assertTrue(out is ItineraryDraftService.Outcome.Failed)
        assertEquals("LLM", (out as ItineraryDraftService.Outcome.Failed).stage)
    }

    @Test
    fun 日期跨年推算正确() = runTest {
        val (svc, _, store) = service(FakeLlm(fixture))
        svc.generate(req.copy(startDate = "2026-12-30"))
        val agg = store.saved!!
        assertEquals("2026-12-30", agg.days[0].date)
        assertEquals("2026-12-31", agg.days[1].date)
    }

    @Test
    fun 天气回填按日期匹配() = runTest {
        val (svc, amap, store) = service(FakeLlm(fixture))
        svc.generate(req)
        val weather = WeatherService(amap, store) { "2026-11-23" }
        val n = weather.refresh("t9")
        assertEquals(2, n)
        assertEquals("晴", store.saved!!.days[0].weather?.text)
        assertEquals("小雨", store.saved!!.days[1].weather?.text)
        assertEquals("amap-v3-weather", store.saved!!.days[0].weather?.provenance?.source)
    }

    @Test
    fun 文字版模式不碰高德全部未校验() = runTest {
        val amap = FakeAMap()
        val store = FakeTripStore()
        val svc = ItineraryDraftService(
            FakeLlm(fixture), amap,
            RouteMeasureService(amap, { "2026-11-23" }, keyAvailable = { false }),
            store,
            amapAvailable = { false },
        )
        val out = svc.generate(req)
        assertTrue(out is ItineraryDraftService.Outcome.Success)
        assertEquals(0, amap.searchCalls)
        assertEquals(0, amap.drivingCalls)
        // 三个景点全部进未校验硬闸
        assertEquals(3, (out as ItineraryDraftService.Outcome.Success).unresolved.size)
        val agg = store.saved!!
        assertTrue(agg.stops.none { it.verified })
        assertTrue(agg.stops.filter { it.name in setOf("玉龙雪山", "丽江古城", "黑龙潭") }.all { it.coord == null })
        assertTrue(agg.legs.all { it.planned == null })
    }
}

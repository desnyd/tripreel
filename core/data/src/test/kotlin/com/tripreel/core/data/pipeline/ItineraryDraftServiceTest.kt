package com.tripreel.core.data.pipeline

import com.tripreel.core.ai.LlmException
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.brief.CityVisit
import com.tripreel.core.ai.brief.TripBrief
import com.tripreel.core.ai.draft.ClimateDraft
import com.tripreel.core.ai.draft.ClimateEntry
import com.tripreel.core.ai.draft.ClimateQuery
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
        /** 记下最后一次发给模型的提示词：多城市范围规则是否进了提示词，只能从这里验。 */
        var lastSystem = ""
        var lastUser = ""
        override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String {
            lastSystem = system
            lastUser = user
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
        assertEquals(3, amap.drivingCalls) // d1a1→d1a2、末站→住宿、住宿→次日首站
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
    fun 名称对不上的站标为疑似且保留用户看到的名字() = runTest {
        val amap = object : AMapClient by FakeAMap() {
            override suspend fun searchPlace(keywords: String, city: String?, types: String?, limit: Int) =
                listOf(AmapPoi("X1", "黑龙潭大酒店", p3, "住宿", "丽江", null, null, null, null, openTime = "00:00-24:00"))
        }
        val store = FakeTripStore()
        val out = ItineraryDraftService(FakeLlm(fixture), amap, RouteMeasureService(amap, { "2026-11-23" }), store).generate(req)
        val stop = store.saved!!.stops.first { it.id == "t9-d2a1" }
        assertEquals("黑龙潭", stop.name) // 不静默改成高德的名字
        assertTrue(stop.suspect)
        assertEquals("黑龙潭大酒店 · 丽江", stop.matchedName)
        assertNull(stop.openTime) // 别人家的营业时间不能拿来做闭馆体检
        assertTrue((out as ItineraryDraftService.Outcome.Success).unresolved.any { it.name == "黑龙潭" && it.foundAs != null })
    }

    @Test
    fun 匹配的站带上营业时间供闭馆体检() = runTest {
        val amap = object : AMapClient by FakeAMap() {
            override suspend fun searchPlace(keywords: String, city: String?, types: String?, limit: Int) =
                listOf(AmapPoi("X1", keywords, p3, "景点", city, null, null, null, null, openTime = "09:00-17:00 周一闭馆"))
        }
        val store = FakeTripStore()
        ItineraryDraftService(FakeLlm(fixture), amap, RouteMeasureService(amap, { "2026-11-23" }), store).generate(req)
        assertEquals("09:00-17:00 周一闭馆", store.saved!!.stops.first { it.name == "玉龙雪山" }.openTime)
    }

    @Test
    fun 实测途中取消不留半成品行程() = runTest {
        val amap = object : AMapClient by FakeAMap() {
            override suspend fun routeDriving(origin: LatLng, destination: LatLng, strategy: String): RouteResult =
                throw kotlinx.coroutines.CancellationException("用户取消")
        }
        val store = FakeTripStore()
        var cancelled = false
        try {
            ItineraryDraftService(FakeLlm(fixture), amap, RouteMeasureService(amap, { "2026-11-23" }), store).generate(req)
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertNull(store.saved)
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

    // ---------- 多城市 / 起终点语义 ----------

    @Test
    fun 多城市需求经requestFrom入库meta_终点取用户确认的() = runTest {
        val llm = FakeLlm(fixture) // 模型回的 destination 是「丽江」，与用户确认的终点不同
        val (svc, _, store) = service(llm)
        val brief = TripBrief(
            origin = "上海", destination = "杭州", days = 2,
            via = listOf(CityVisit("苏州")), alongRoute = true, requirement = "上海到杭州经苏州",
        )
        val out = svc.generate(ItineraryDraftService.requestFrom("t7", brief))
        assertTrue(out is ItineraryDraftService.Outcome.Success)
        val trip = store.saved!!.trip
        assertEquals("杭州", trip.destination)
        assertEquals(listOf("苏州"), trip.meta.waypoints)
        assertEquals(false, trip.meta.originHasStops)
        assertEquals(true, trip.meta.destinationHasStops)
        assertEquals(true, trip.meta.alongRoute)
        assertEquals("上海到杭州经苏州", trip.meta.requirement)
        assertTrue(llm.lastSystem.contains("起点「上海」只是出发点"))
        assertTrue(llm.lastUser.contains("苏州 → 杭州"))
    }

    @Test
    fun 玩完回起点_终点只是返程时提示词与meta都如实表达() = runTest {
        val llm = FakeLlm(fixture)
        val (svc, _, store) = service(llm)
        val brief = TripBrief(
            origin = "上海", destination = "上海", destinationHasStops = false, days = 2,
            via = listOf(CityVisit("苏州"), CityVisit("杭州")),
        )
        svc.generate(ItineraryDraftService.requestFrom("t8", brief))
        assertTrue(llm.lastSystem.contains("终点「上海」只是到达/返程点"))
        assertEquals(false, store.saved!!.trip.meta.destinationHasStops)
        // 只有途经城市有景点：游览顺序里不含终点上海
        assertEquals(listOf("苏州", "杭州"), brief.let { ItineraryDraftService.requestFrom("x", it).visits.map { v -> v.name } })
    }

    @Test
    fun requestFrom_终点为空时取最后一个途经城市() {
        val r = ItineraryDraftService.requestFrom(
            "t", TripBrief(origin = "上海", destination = "", days = 3, via = listOf(CityVisit("苏州"), CityVisit("无锡")), preferences = "  "),
        )
        assertEquals("无锡", r.destination)
        assertEquals("2人", r.travelersText)
        assertNull(r.extraPrefs) // 空白偏好不带进提示词
    }

    @Test
    fun 单城旧请求不加多城市规则() = runTest {
        val llm = FakeLlm(fixture)
        val (svc, _, store) = service(llm)
        svc.generate(req)
        assertTrue(!llm.lastSystem.contains("路线范围规则"))
        assertTrue(!llm.lastUser.contains("游览城市"))
        // 旧入口也要有合理的 trip：终点 = 请求里的终点，meta 为默认语义
        assertEquals("丽江", store.saved!!.trip.destination)
        assertEquals(emptyList(), store.saved!!.trip.meta.waypoints)
    }

    @Test
    fun 模型tips与去程提示进meta() = runTest {
        val withTips = fixture.replace(
            "\"days\":[",
            "\"tips\":[\"古城需预约\"],\"origin_travel\":{\"to_first\":{\"name\":\"玉龙雪山\",\"distance_km\":1500,\"minutes\":180,\"depart\":\"07:00\",\"arrive\":\"10:00\",\"mode\":\"flight\"},\"from_last\":null},\"days\":[",
        )
        val (svc, _, store) = service(FakeLlm(withTips))
        svc.generate(req)
        val tips = store.saved!!.trip.meta.tips
        assertTrue(tips.any { it.startsWith("去程") && it.contains("航班") })
        assertTrue("古城需预约" in tips)
    }

    @Test
    fun 生成被取消时取消照常传出_不被当成失败() = runTest {
        val cancelling = object : LlmProvider {
            override val id = "cancel"
            override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String =
                throw kotlinx.coroutines.CancellationException("用户取消")
        }
        val amap = FakeAMap()
        val svc = ItineraryDraftService(cancelling, amap, RouteMeasureService(amap, { "2026-11-23" }), FakeTripStore())
        var propagated = false
        try {
            svc.generate(req)
        } catch (e: kotlinx.coroutines.CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }

    // ---------- 天气：高德预报 + 气候参考 ----------

    @Test
    fun 气候参考只补预报窗口外的天_二次刷新不再调模型_notes入meta() = runTest {
        val amap = FakeAMap() // 预报只有 12-01 / 12-02
        val store = FakeTripStore()
        service(FakeLlm(fixture), amap, store).first.generate(req.copy(startDate = "2026-12-02")) // d1=12-02 有预报；d2=12-03 没有
        var climateCalls = 0
        val seen = mutableListOf<ClimateQuery>()
        val weather = WeatherService(
            amap, store,
            climate = { qs ->
                climateCalls++
                seen += qs
                ClimateDraft(days = qs.map { ClimateEntry(it.city, it.date, "多云", 5, 12) }, notes = listOf("冬季干燥", "冬季干燥", " "))
            },
        ) { "2026-11-23" }
        val r = weather.refreshDetailed("t9")
        assertEquals(1, r.forecast)
        assertEquals(1, r.climate)
        assertEquals(listOf(ClimateQuery("丽江", "2026-12-03")), seen) // 有真实预报的那天不浪费 token
        val days = store.saved!!.days.sortedBy { it.index }
        assertEquals("amap-v3-weather", days[0].weather?.provenance?.source)
        assertEquals(false, days[0].weather?.isClimateReference)
        assertEquals(true, days[1].weather?.isClimateReference)
        assertEquals(5, days[1].weather?.lowC)
        assertEquals(listOf("冬季干燥"), store.saved!!.trip.meta.climateNotes) // 去重、去空
        weather.refreshDetailed("t9")
        assertEquals(1, climateCalls) // 两天都有天气了，不再调模型
    }

    @Test
    fun 无高德Key时气候参考照常工作() = runTest {
        val amap = FakeAMap()
        val store = FakeTripStore()
        service(FakeLlm(fixture), amap, store).first.generate(req.copy(startDate = "2027-03-01"))
        val weather = WeatherService(
            amap, store,
            climate = { qs -> ClimateDraft(qs.map { ClimateEntry(it.city, it.date, "晴", 8, 18) }) },
            amapAvailable = { false },
        ) { "2026-11-23" }
        val r = weather.refreshDetailed("t9")
        assertEquals(0, r.forecast)
        assertEquals(2, r.climate)
    }

    @Test
    fun 气候模型抛错不影响已有天气_也不写库() = runTest {
        val amap = FakeAMap()
        val store = FakeTripStore()
        service(FakeLlm(fixture), amap, store).first.generate(req.copy(startDate = "2027-03-01"))
        val weather = WeatherService(amap, store, climate = { error("boom") }) { "2026-11-23" }
        assertEquals(0, weather.refreshDetailed("t9").total)
        assertNull(store.saved!!.days[0].weather)
    }

    @Test
    fun 气候调用被取消时取消传出() = runTest {
        val amap = FakeAMap()
        val store = FakeTripStore()
        service(FakeLlm(fixture), amap, store).first.generate(req.copy(startDate = "2027-03-01"))
        val weather = WeatherService(amap, store, climate = { throw kotlinx.coroutines.CancellationException("退出页面") }) { "2026-11-23" }
        var propagated = false
        try {
            weather.refreshDetailed("t9")
        } catch (e: kotlinx.coroutines.CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }

    @Test
    fun 已过去的日期不查气候() = runTest {
        val amap = FakeAMap()
        val store = FakeTripStore()
        service(FakeLlm(fixture), amap, store).first.generate(req.copy(startDate = "2026-01-01"))
        var called = false
        val weather = WeatherService(amap, store, climate = { called = true; null }, amapAvailable = { false }) { "2026-11-23" }
        assertEquals(0, weather.refreshDetailed("t9").total)
        assertTrue(!called)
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

package com.tripreel.core.ai.draft

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftToTripTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val fixture = """
    {
      "destination": "丽江",
      "days": [
        {
          "day": 1, "title": "古城漫步",
          "attractions": [
            {"id":"d1a1","name":"丽江古城","start_time":"10:00","end_time":"12:00","intro":"世界文化遗产",
             "highlights_route":"大水车进→四方街","ticket":{"adult":0,"child":null},"annual_pass":null,
             "parking":null,"transit":"打车约20分钟",
             "travel_to_next":{"name":"木府","distance_km":1.2,"minutes":10,"depart":"12:00","arrive":"12:10","mode":"foot"}},
            {"id":"d1a2","name":"木府","start_time":"13:30","end_time":"15:30","intro":"土司衙署",
             "ticket":{"adult":40,"child":20},"annual_pass":false,"parking":null,"transit":null,"travel_to_next":null}
          ],
          "lunch":"腊排骨火锅","lunch_options":[{"name":"阿妈意","cuisine":"纳西菜","avg_price":60,"dianping_rating":4.5,"distance_note":"古城内"}],
          "dinner":"","dinner_options":[],
          "accommodation":{"area":"大研古镇","type":"民宿"}
        },
        {
          "day": 2, "title": "雪山一日",
          "attractions": [
            {"id":"d2a1","name":"玉龙雪山","start_time":"08:00","end_time":"14:00","intro":"冰川公园","ticket":{"adult":100,"child":null},"travel_to_next":null}
          ],
          "lunch":"","lunch_options":[],"dinner":"","dinner_options":[],"accommodation":null
        }
      ],
      "origin_travel": {"to_first": null, "from_last": null},
      "tips": ["高原注意防晒"]
    }
    """.trimIndent()

    @Test
    fun `fixture parses into draft`() {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), fixture)
        assertEquals("丽江", draft.destination)
        assertEquals(2, draft.days.size)
        assertEquals(2, draft.days[0].attractions.size)
        assertEquals(40.0, draft.days[0].attractions[1].ticket?.adult)
        assertEquals(20.0, draft.days[0].attractions[1].ticket?.child)
        assertEquals(1, draft.days[0].lunchOptions.size)
    }

    @Test
    fun `convert verifies resolved and lists unresolved`() = runTest {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), fixture)
        val resolver = PoiResolver { query, _ ->
            if (query.contains("玉龙雪山")) null // 模拟查不到
            else ResolvedPoi("poi-$query", query, LatLng(26.87, 100.23), "丽江市")
        }
        val r = convertDraft(draft, "t1", resolver)
        val d1 = r.tripSkeleton.days[0]
        assertTrue(d1.stops[0].verified)
        assertEquals(0.0, d1.stops[0].ticketYuan!!, 1e-9) // 古城免票是 0 不是 null
        assertEquals(600, d1.stops[0].startMinutes) // 10:00
        assertEquals(720, d1.stops[0].endMinutes)   // 12:00
        val hotel = d1.stops.last { it.type == StayType.Hotel }
        assertTrue(hotel.verified)
        assertEquals(1, r.unresolved.size)
        assertEquals("玉龙雪山", r.unresolved[0].name)
        assertEquals(2, r.unresolved[0].dayNumber)
    }

    @Test
    fun `legs built between adjacent attractions plus cross-day`() = runTest {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), fixture)
        val r = convertDraft(draft, "t1", PoiResolver { q, _ -> ResolvedPoi("p", q, LatLng(26.9, 100.2), null) })
        // 同日1段（foot）+ 跨天1段
        assertEquals(2, r.tripSkeleton.legs.size)
        val foot = r.tripSkeleton.legs.first { it.id.endsWith("-0") }
        assertEquals(TransportMode.Walk, foot.mode)
        assertNull(foot.planned) // AI 里程绝不入 planned
        assertTrue(foot.note!!.contains("待实测"))
        assertEquals(TransportMode.Car, r.tripSkeleton.legs.first { it.id.contains("cross") }.mode)
    }

    @Test
    fun `parseClock and mode mapping`() {
        assertEquals(570, parseClock("09:30"))
        assertEquals(0, parseClock("00:00"))
        assertNull(parseClock("9:3"))
        assertNull(parseClock(""))
        assertEquals(TransportMode.HighspeedRail, mapTravelMode("highspeed"))
        assertEquals(TransportMode.HighspeedRail, mapTravelMode("高铁"))
        assertEquals(TransportMode.Other, mapTravelMode("直升机"))
    }

    // ---- 多城市 ----

    private val multiCity = """
    {"title":"上海→苏州→杭州·4日","destination":"杭州","days":[
      {"day":1,"city":"苏州","title":"园林","attractions":[
        {"id":"d1a1","name":"拙政园","start_time":"10:00","end_time":"12:00","intro":"","travel_to_next":null},
        {"id":"d1a2","name":"某沿途古镇","city":"昆山","start_time":"13:00","end_time":"15:00","intro":"","travel_to_next":null}
      ],"accommodation":{"area":"观前街","type":"酒店"}},
      {"day":2,"city":"杭州","title":"西湖",
       "arrive_from_prev":{"name":"杭州","distance_km":160,"minutes":50,"depart":"08:00","arrive":"08:50","mode":"highspeed"},
       "attractions":[{"id":"d2a1","name":"西湖","start_time":"09:30","end_time":"12:00","intro":"","travel_to_next":null}]}
    ],
    "origin_travel":{"to_first":{"name":"拙政园","distance_km":100,"minutes":30,"depart":"08:00","arrive":"08:30","mode":"highspeed"},"from_last":null},
    "tips":["拙政园需提前预约","拙政园需提前预约"]}
    """.trimIndent()

    @Test
    fun `multi city - day city drives poi search and day label`() = runTest {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), multiCity)
        val seen = mutableListOf<Pair<String, String?>>()
        val r = convertDraft(draft, "t1", PoiResolver { q, c -> seen += q to c; ResolvedPoi("p", q, LatLng(31.0, 120.0), c) })
        assertEquals("苏州", r.tripSkeleton.days[0].city)
        assertEquals("杭州", r.tripSkeleton.days[1].city)
        assertTrue("拙政园" to "苏州" in seen)       // 按当天城市检索
        assertTrue("某沿途古镇" to "昆山" in seen)    // 沿途景点用自己的城市，不被当天城市带偏
        assertTrue("西湖" to "杭州" in seen)
        assertTrue(seen.any { it.first == "苏州观前街" }) // 住宿用当天城市拼接，不是 destination
        assertEquals("上海→苏州→杭州·4日", r.tripSkeleton.name)
    }

    @Test
    fun `multi city - inter city day gives the cross day leg rail mode and tips carry origin travel`() = runTest {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), multiCity)
        val r = convertDraft(draft, "t1", PoiResolver { q, _ -> ResolvedPoi("p", q, LatLng(31.0, 120.0), null) })
        val cross = r.tripSkeleton.legs.first { it.id.contains("cross") }
        assertEquals(TransportMode.HighspeedRail, cross.mode)
        assertTrue("AI 里程只是备注，仍待实测", cross.note!!.contains("城际") && cross.note!!.contains("待实测"))
        assertNull(cross.planned)
        val tips = r.tripSkeleton.tips
        assertTrue(tips.first().startsWith("去程"))
        assertTrue(tips.first().contains("AI估算"))
        assertEquals("重复 tips 要去重", 1, tips.count { it.contains("预约") })
    }

    @Test
    fun `unknown inter city mode falls back to car`() = runTest {
        val odd = multiCity.replace(
            "\"depart\":\"08:00\",\"arrive\":\"08:50\",\"mode\":\"highspeed\"", "\"depart\":\"08:00\",\"arrive\":\"08:50\",\"mode\":\"直升机\"",
        )
        val draft = json.decodeFromString(ItineraryDraft.serializer(), odd)
        val r = convertDraft(draft, "t1", PoiResolver { q, _ -> ResolvedPoi("p", q, LatLng(31.0, 120.0), null) })
        assertEquals(TransportMode.Car, r.tripSkeleton.legs.first { it.id.contains("cross") }.mode)
    }

    @Test
    fun `old single city draft still works with the new fields absent`() = runTest {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), fixture)
        val r = convertDraft(draft, "t1", PoiResolver { q, c -> ResolvedPoi("p", q, LatLng(26.9, 100.2), c) })
        assertEquals("丽江", r.tripSkeleton.name)
        assertEquals("丽江", r.tripSkeleton.days[1].city)
        assertEquals(listOf("高原注意防晒"), r.tripSkeleton.tips)
    }

    @Test
    fun `toTrip keeps confirmed destination and merges meta with skeleton tips`() = runTest {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), multiCity)
        val sk = convertDraft(draft, "t1", PoiResolver { q, _ -> ResolvedPoi("p", q, LatLng(31.0, 120.0), null) }).tripSkeleton
        val trip = sk.toTrip(
            "t1", "上海", null, com.tripreel.core.model.PaceMode.Normal, 2,
            destination = "杭州", meta = com.tripreel.core.model.TripMeta(waypoints = listOf("苏州"), alongRoute = true),
        )
        assertEquals("杭州", trip.destination) // 终点来自用户确认，不是模型起的标题
        assertEquals(listOf("苏州"), trip.meta.waypoints)
        assertTrue(trip.meta.alongRoute)
        assertEquals(sk.tips, trip.meta.tips)
        // 旧调用方式（不传 destination/meta）行为不变
        assertEquals(sk.name, sk.toTrip("t1", null, null, com.tripreel.core.model.PaceMode.Normal, 1).destination)
    }

    @Test
    fun `meal slots appended as unverified stops`() = runTest {
        val draft = json.decodeFromString(ItineraryDraft.serializer(), fixture)
        val r = convertDraft(draft, "t1", PoiResolver { q, _ -> ResolvedPoi("p", q, LatLng(26.9, 100.2), null) })
        val lunch = r.tripSkeleton.days[0].stops.first { it.type == StayType.Restaurant }
        assertFalse(lunch.verified)
        assertTrue(lunch.name.contains("腊排骨"))
        assertTrue(lunch.notes!!.contains("阿妈意"))
        // 餐饮/住宿不产生 Leg
        assertEquals(2, r.tripSkeleton.legs.size)
    }
}

package com.tripreel.core.data.pipeline

import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.amap.RouteResult
import com.tripreel.core.amap.WeatherDaily
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReviseServiceTest {
    private class FakeLlm(private vararg val replies: String) : LlmProvider {
        override val id = "fake"
        val asked = mutableListOf<String>()
        override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String {
            asked += user
            return replies[minOf(asked.size, replies.size) - 1]
        }
    }

    private val shop = AmapPoi("B1", "老街面馆", LatLng(26.871, 100.231), "餐饮服务", "丽江市", null, "七一街", 4.6, 32.0, distanceM = 180)

    private inner class FakeAmap : AMapClient {
        val centers = mutableListOf<LatLng>()
        override suspend fun searchPlace(keywords: String, city: String?, types: String?, limit: Int): List<AmapPoi> = emptyList()
        override suspend fun resolvePoint(name: String, city: String?): LatLng? = null
        override suspend fun routeDriving(origin: LatLng, destination: LatLng, strategy: String): RouteResult = error("unused")
        override suspend fun routeWalking(origin: LatLng, destination: LatLng): RouteResult = error("unused")
        override suspend fun forecast(city: String): List<WeatherDaily> = emptyList()
        override suspend fun searchNearby(center: LatLng, keywords: String?, types: String?, radiusM: Int, limit: Int): List<AmapPoi> {
            centers += center
            return listOf(shop)
        }
    }

    private val here = LatLng(26.8765, 100.2345)
    private val agg = TripAggregate(
        Trip(id = "t", name = "丽江", destination = "丽江", startDate = "2026-05-01", days = 1),
        listOf(Day("d1", "t", 1, date = "2026-05-01")),
        listOf(Stop("a", "d1", 1, "古城", StayType.Attraction, coord = LatLng(26.87, 100.23))),
        emptyList(),
    )
    private val noon = LocalDateTime.of(2026, 5, 1, 12, 5)

    @Test
    fun `问附近先查高德再回答，采纳时用查到的位置`() = runTest {
        val llm = FakeLlm(
            """{"reply":"","ops":[],"search":{"what":"面馆","near":"me"}}""",
            """{"reply":"去老街面馆，180 米","ops":[{"op":"add","day":1,"after":"s1","name":"老街面馆","type":"restaurant"}],"search":null}""",
        )
        val amap = FakeAmap()
        val r = ReviseService(llm, amap).propose(agg, emptyList(), "附近吃什么", AskContext(noon, here))
        assertEquals(listOf(here), amap.centers)
        assertTrue("老街面馆，180米，评分4.6，人均32元" in llm.asked[1])
        assertTrue("12:05，今天是 Day 1" in llm.asked[0])
        assertFalse(llm.asked.any { "26.87" in it }, "坐标不能发给模型")
        val added = r.apply(agg).upserts.single { it.name == "老街面馆" }
        assertEquals(shop.location, added.coord)
        assertTrue(added.verified)
    }

    @Test
    fun `没有位置时不查，且反复要求查询会停下`() = runTest {
        val llm = FakeLlm("""{"reply":"","search":{"what":"厕所","near":"me"}}""")
        val amap = FakeAmap()
        ReviseService(llm, amap).propose(agg, emptyList(), "厕所在哪", AskContext(noon))
        assertTrue(amap.centers.isEmpty())
        assertEquals(3, llm.asked.size)
        assertTrue("不知道位置" in llm.asked[1])
    }
}

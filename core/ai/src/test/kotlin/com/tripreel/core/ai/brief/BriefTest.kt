package com.tripreel.core.ai.brief

import com.tripreel.core.ai.AiParseException
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.prompt.ItineraryPrompts
import com.tripreel.core.model.PaceMode
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 需求简报：一句话 → 卡片 → 修改，以及起终点「是否安排景点」的语义。 */
class BriefTest {

    @Test
    fun `混合交通 解析后不再算全程自驾`() {
        val (_, b) = BriefCodec.parseTurn("{\"brief\":{\"self_driving\":true,\"mixed_transport\":true,\"transport_note\":\"飞成都租车\"}}", TripBrief())
        val n = BriefRules.normalize(b, java.time.LocalDate.of(2026, 1, 1)).first
        assertTrue(n.mixedTransport)
        assertTrue(!n.selfDriving)
        assertTrue(BriefRules.summary(n).contains("混合交通（飞成都租车）"))
    }


    private val today = LocalDate.of(2026, 12, 28)

    private class FakeLlm(vararg replies: String) : LlmProvider {
        override val id = "fake"
        private val queue = ArrayDeque(replies.toList())
        var calls = 0
        var lastUser = ""
        override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String {
            calls++
            lastUser = user
            return queue.removeFirst()
        }
    }

    private val sentenceReply = """
        {"reply":"上海出发，苏州为主，3天，沿途顺路玩。出发日期定了吗？",
         "brief":{"origin":"上海","destination":"苏州","via":[],"origin_has_stops":false,
         "destination_has_stops":true,"along_route":true,"days":"3","start_date":"","travelers":2,
         "pace":"normal","foodie":false,"self_driving":false,"preferences":"苏州重点景点","avoid":[]}}
    """.trimIndent()

    // ---- 一句话成卡 ----

    @Test
    fun `one sentence becomes a brief where the origin is only a departure point`() = runTest {
        val turn = reviseBrief(FakeLlm(sentenceReply), TripBrief(), "我起点上海终点苏州3天行程安排下包括沿途行程和苏州重点景点", today)
        val b = turn.brief
        assertEquals("上海", b.origin)
        assertEquals("苏州", b.destination)
        assertEquals(3, b.days) // 模型把数字写成字符串也要吃
        assertFalse(b.originHasStops, "起点默认只是出发点")
        assertTrue(b.destinationHasStops)
        assertTrue(b.alongRoute)
        assertNull(b.startDate)
        assertTrue(turn.reply.contains("出发日期"))
        assertTrue(b.requirement!!.contains("苏州重点景点"), "原话要留档")
        assertEquals(listOf("苏州"), BriefRules.visitPlan(b).map { it.name })
    }

    @Test
    fun `follow up keeps untouched fields and sends the current brief to the model`() = runTest {
        val current = TripBrief(origin = "上海", destination = "苏州", days = 3, travelers = 2, preferences = "苏州重点景点", requirement = "原话")
        val llm = FakeLlm("""{"reply":"改成4天","brief":{"days":4}}""")
        val turn = reviseBrief(llm, current, "改成4天", today)
        assertEquals(4, turn.brief.days)
        assertEquals("上海", turn.brief.origin)
        assertEquals("苏州重点景点", turn.brief.preferences)
        assertEquals("原话", turn.brief.requirement, "后续修改意见不覆盖首句原话")
        assertTrue(llm.lastUser.contains("\"origin\":\"上海\""), "模型必须拿到当前需求，否则会丢字段")
    }

    // ---- 起点 / 终点是否安排景点 ----

    @Test
    fun `shanghai to beijing plans stops only in beijing`() {
        val b = TripBrief(origin = "上海", destination = "北京", days = 4)
        assertEquals(listOf("北京"), BriefRules.visitPlan(b).map { it.name })
    }

    @Test
    fun `round trip where the destination is only the return leg`() {
        val b = TripBrief(
            origin = "上海", destination = "上海", destinationHasStops = false, days = 4,
            via = listOf(CityVisit("苏州"), CityVisit("杭州", 2)),
        )
        assertEquals(listOf("苏州", "杭州"), BriefRules.visitPlan(b).map { it.name })
        assertNull(BriefRules.blocker(b))
    }

    @Test
    fun `origin can opt in to be visited`() {
        val b = TripBrief(origin = "上海", destination = "杭州", originHasStops = true, days = 3)
        assertEquals(listOf("上海", "杭州"), BriefRules.visitPlan(b).map { it.name })
    }

    @Test
    fun `nothing to plan is blocked with a reason`() {
        val none = TripBrief(origin = "上海", destination = "北京", destinationHasStops = false, days = 3)
        assertNotNull(BriefRules.blocker(none))
        assertNotNull(BriefRules.blocker(TripBrief(origin = "上海", destination = "北京", days = 0)))
        assertNotNull(BriefRules.blocker(TripBrief(origin = "上海")))
        assertNull(BriefRules.blocker(TripBrief(origin = "上海", destination = "北京", days = 3)))
    }

    // ---- 自定义多城市 ----

    @Test
    fun `via accepts plain strings and objects and keeps their order`() = runTest {
        val llm = FakeLlm("""{"reply":"ok","brief":{"origin":"上海","destination":"杭州","via":["苏州",{"name":"无锡","days":1}],"days":5}}""")
        val b = reviseBrief(llm, TripBrief(), "上海出发去苏州无锡杭州", today).brief
        assertEquals(listOf("苏州", "无锡"), b.via.map { it.name })
        assertEquals(listOf(null, 1), b.via.map { it.days })
        assertEquals(listOf("苏州", "无锡", "杭州"), BriefRules.visitPlan(b).map { it.name })
    }

    @Test
    fun `endpoints inside via are removed with a visible warning`() {
        val (b, warns) = BriefRules.normalize(
            TripBrief(origin = "上海", destination = "杭州", days = 3, via = listOf(CityVisit("杭州"), CityVisit("苏州"), CityVisit("苏州"))),
            today,
        )
        assertEquals(listOf("苏州"), b.via.map { it.name })
        assertTrue(warns.any { it.contains("杭州") })
        assertTrue(warns.any { it.contains("苏州") && it.contains("重复") })
    }

    @Test
    fun `per city days beyond the total raise the total and say so`() {
        val (b, warns) = BriefRules.normalize(
            TripBrief(origin = "上海", destination = "杭州", days = 3, via = listOf(CityVisit("苏州", 2), CityVisit("无锡", 2))),
            today,
        )
        assertEquals(4, b.days)
        assertTrue(warns.isNotEmpty())
    }

    @Test
    fun `too many cities or days are clipped with warnings`() {
        val many = (1..10).map { CityVisit("城$it") }
        val (b, warns) = BriefRules.normalize(TripBrief(origin = "a", destination = "b", days = 99, via = many), today)
        assertEquals(8, b.via.size)
        assertEquals(30, b.days)
        assertEquals(2, warns.size)
    }

    // ---- 日期 / 脏值 ----

    @Test
    fun `past or malformed dates are cleared loudly not silently`() {
        val (past, w1) = BriefRules.normalize(TripBrief(origin = "a", destination = "b", days = 2, startDate = "2025-05-01"), today)
        assertNull(past.startDate)
        assertTrue(w1.any { it.contains("过去") })
        val (bad, w2) = BriefRules.normalize(TripBrief(origin = "a", destination = "b", days = 2, startDate = "五一"), today)
        assertNull(bad.startDate)
        assertTrue(w2.any { it.contains("无法识别") })
        val (ok, w3) = BriefRules.normalize(TripBrief(origin = "a", destination = "b", days = 2, startDate = "2027-05-01"), today)
        assertEquals("2027-05-01", ok.startDate)
        assertTrue(w3.isEmpty())
    }

    @Test
    fun `empty start_date string clears a previously set date but null keeps it`() = runTest {
        val current = TripBrief(origin = "上海", destination = "苏州", days = 3, startDate = "2027-01-10")
        assertNull(reviseBrief(FakeLlm("""{"reply":"先留空","brief":{"start_date":""}}"""), current, "日期还没定", today).brief.startDate)
        assertEquals("2027-01-10", reviseBrief(FakeLlm("""{"reply":"","brief":{"start_date":null,"days":4}}"""), current, "改4天", today).brief.startDate)
    }

    @Test
    fun `pace and booleans parse from chinese or english`() = runTest {
        val llm = FakeLlm("""{"reply":"","brief":{"pace":"特种兵","foodie":"true","self_driving":"是","travelers":"3"}}""")
        val b = reviseBrief(llm, TripBrief(origin = "a", destination = "b", days = 2), "特种兵三个人自驾吃货", today).brief
        assertEquals(PaceMode.Blitz, b.pace)
        assertTrue(b.foodie)
        assertTrue(b.selfDriving)
        assertEquals(3, b.travelers)
    }

    @Test
    fun `fields flattened at the top level are accepted`() = runTest {
        val b = reviseBrief(FakeLlm("""{"reply":"ok","origin":"成都","destination":"丽江","days":5}"""), TripBrief(), "成都去丽江5天", today).brief
        assertEquals("成都", b.origin)
        assertEquals(5, b.days)
    }

    // ---- 失败行为 ----

    @Test
    fun `garbage retries once then succeeds`() = runTest {
        val llm = FakeLlm("抱歉我不懂", sentenceReply)
        val turn = reviseBrief(llm, TripBrief(), "上海到苏州3天", today)
        assertEquals(2, llm.calls)
        assertEquals("苏州", turn.brief.destination)
    }

    @Test
    fun `garbage twice surfaces failure and never invents a brief`() = runTest {
        val llm = FakeLlm("not json", "still not json")
        assertFailsWith<AiParseException> { reviseBrief(llm, TripBrief(), "x", today) }
        assertEquals(2, llm.calls)
    }

    // ---- 摘要 / diff / 提示词 ----

    @Test
    fun `summary states the real parameters including endpoint semantics`() {
        val s = BriefRules.summary(
            TripBrief(origin = "上海", destination = "北京", days = 4, startDate = "2027-02-01", via = listOf(CityVisit("天津", 1)), alongRoute = true),
        )
        assertTrue(s.contains("上海（仅出发）"))
        assertTrue(s.contains("天津（1天）"))
        assertTrue(s.contains("4 天"))
        assertTrue(s.contains("沿途"))
        val back = BriefRules.summary(TripBrief(origin = "上海", destination = "上海", destinationHasStops = false, days = 3))
        assertTrue(back.contains("（仅到达，不安排景点）"))
    }

    @Test
    fun `diff names only the fields the model touched`() = runTest {
        val before = TripBrief(origin = "上海", destination = "苏州", days = 3, requirement = "原话")
        val llm = FakeLlm("""{"reply":"","brief":{"days":4,"via":["无锡"]}}""")
        val after = reviseBrief(llm, before, "加无锡改4天", today).brief
        assertEquals(listOf("途经城市", "天数"), BriefDiff.changedFields(before, after))
        assertEquals(emptyList(), BriefDiff.changedFields(after, after))
    }

    @Test
    fun `simple single city trip adds no multi city rules to the prompt`() {
        val simple = ItineraryPrompts.RouteScope("成都", "丽江", listOf(CityVisit("丽江")), false, true, false)
        assertFalse(simple.needsRules())
        assertFalse(ItineraryPrompts.system(PaceMode.Normal, false, false, emptyList(), simple).contains("路线范围规则"))
        assertFalse(ItineraryPrompts.user("成都", "丽江", 3, "日期未定", "2人", null, simple).contains("游览城市"))
    }

    @Test
    fun `scope rules tell the model what the endpoints mean`() {
        val scope = ItineraryPrompts.RouteScope("上海", "北京", listOf(CityVisit("北京")), false, true, true)
        assertTrue(scope.needsRules()) // alongRoute
        val sys = ItineraryPrompts.system(PaceMode.Normal, false, false, emptyList(), scope)
        assertTrue(sys.contains("起点「上海」只是出发点"))
        assertTrue(sys.contains("沿途顺路景点"))
        val back = ItineraryPrompts.RouteScope("北京", "上海", listOf(CityVisit("天津")), false, false, false)
        assertTrue(ItineraryPrompts.system(PaceMode.Normal, false, false, emptyList(), back).contains("终点「上海」只是到达/返程点"))
        val multi = ItineraryPrompts.RouteScope("上海", "杭州", listOf(CityVisit("苏州"), CityVisit("杭州", 2)), false, true, false)
        assertTrue(ItineraryPrompts.user("上海", "杭州", 4, "日期未定", "2人", null, multi).contains("游览城市（按此顺序）：苏州 → 杭州（2天）"))
    }
}

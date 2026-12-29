package com.tripreel.core.ai

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpotGuideTest {
    private class FakeLlm(private val reply: String) : LlmProvider {
        override val id = "fake"
        var user = ""
        override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String {
            this.user = user
            return reply
        }
    }

    @Test
    fun 空值字段按默认处理且存取一致() = runTest {
        val llm = FakeLlm("""{"known":true,"intro":"苍山脚下的古城","highlights":["南城门"],"route":null,"duration":null,"best_time":"傍晚","tips":["石板路，穿平底鞋"]}""")
        val g = generateSpotGuide(llm, "大理古城", "大理", "景点")
        assertTrue(g.usable)
        assertEquals("", g.duration)
        assertEquals(emptyList(), g.route)
        assertTrue("大理古城" in llm.user && "大理" in llm.user)
        assertEquals(g, SpotGuide.decode(g.encode()))
    }

    @Test
    fun 不认识的地方不算可用() = runTest {
        assertFalse(generateSpotGuide(FakeLlm("""{"known":false}"""), "某村小卖部", null, "其他").usable)
    }

    @Test
    fun 说认识却没介绍要报错() = runTest {
        assertFailsWith<AiParseException> { generateSpotGuide(FakeLlm("""{"known":true}"""), "大理古城", "大理", "景点") }
    }
}

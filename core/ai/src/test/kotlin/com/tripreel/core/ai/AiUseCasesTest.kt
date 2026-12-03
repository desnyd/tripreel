package com.tripreel.core.ai

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AiUseCasesTest {

    private class FakeLlm(private val reply: String, var seenSystem: String = "", var seenImages: List<String> = emptyList()) : LlmProvider {
        override val id = "fake"
        override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String {
            seenSystem = system
            seenImages = imageBlocks
            return reply
        }
    }

    @Test
    fun 抄作业解析围栏包裹的JSON() = runTest {
        val llm = FakeLlm("```json\n{\"pois\":[{\"name\":\"大理古城\",\"city\":\"大理\",\"why\":\"日落\",\"suggest_minutes\":90,\"category\":\"景点\"}],\"suggested_days\":3,\"summary\":\"大理3日\"}")
        val draft = generateCopyPaste(llm, "小红书文案...")
        assertEquals(1, draft.pois.size)
        assertEquals("大理古城", draft.pois[0].name)
        assertEquals(90, draft.pois[0].suggestMinutes)
        assertEquals(3, draft.suggestedDays)
    }

    @Test
    fun 打包清单正常返回() = runTest {
        val llm = FakeLlm("{\"items\":[{\"name\":\"防晒霜\",\"reason\":\"高原紫外线\",\"category\":\"防护\",\"essential\":true}]}")
        val draft = generatePacking(llm, "香格里拉5天，海拔3300米")
        assertEquals(1, draft.items.size)
        assertEquals("防晒霜", draft.items[0].name)
        assertEquals(true, draft.items[0].essential)
    }

    @Test
    fun 打包清单空结果抛异常() = runTest {
        val llm = FakeLlm("{\"items\":[]}")
        assertFailsWith<AiParseException> { generatePacking(llm, "x") }
    }

    @Test
    fun 配文带上图片块() = runTest {
        val llm = FakeLlm("{\"caption\":\"雪山下的蓝\",\"tags\":[\"雪山\"]}")
        val c = generateCaption(llm, "蓝月谷", "BASE64")
        assertEquals("雪山下的蓝", c.caption)
        assertEquals(listOf("BASE64"), llm.seenImages)
    }

    @Test
    fun 坏JSON抛序列化异常() = runTest {
        val llm = FakeLlm("对不起我不会")
        assertFailsWith<Exception> { generateCopyPaste(llm, "x") }
    }
}

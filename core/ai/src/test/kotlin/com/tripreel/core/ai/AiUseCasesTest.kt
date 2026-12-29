package com.tripreel.core.ai

import com.tripreel.core.ai.draft.ClimateQuery
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AiUseCasesTest {

    private class FakeLlm(
        private val reply: String,
        var seenSystem: String = "",
        var seenImages: List<String> = emptyList(),
        var seenUser: String = "",
    ) : LlmProvider {
        override val id = "fake"
        override suspend fun completeJson(system: String, user: String, imageBlocks: List<String>, maxTokens: Int, temperature: Double, onEvent: (String) -> Unit): String {
            seenSystem = system
            seenUser = user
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
    fun 气候参考解析且无把握字段为null() = runTest {
        val llm = FakeLlm(
            "```json\n{\"days\":[{\"city\":\"哈尔滨\",\"date\":\"2027-01-10\",\"text\":\"晴\",\"low\":-24,\"high\":-13}," +
                "{\"city\":\"哈尔滨\",\"date\":\"2027-01-11\",\"text\":\"小雪\"}],\"notes\":[\"极寒，手机电池掉电快\"]}",
        )
        val d = generateClimate(llm, listOf(ClimateQuery("哈尔滨", "2027-01-10"), ClimateQuery("哈尔滨", "2027-01-11")))
        assertEquals(2, d.days.size)
        assertEquals(-24, d.days[0].low)
        assertEquals(null, d.days[1].high) // 没把握就是 null，不能被补成 0
        assertEquals(1, d.notes.size)
        assertEquals("哈尔滨｜2027-01-10\n哈尔滨｜2027-01-11", llm.seenUser)
    }

    @Test
    fun 气候参考空查询直接拒绝不烧token() = runTest {
        val llm = FakeLlm("{}")
        assertFailsWith<IllegalArgumentException> { generateClimate(llm, emptyList()) }
        assertEquals("", llm.seenUser)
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

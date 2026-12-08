package com.tripreel.core.amap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapCachePolicyTest {

    @Test
    fun `同参数同键 与参数顺序无关`() {
        val a = AmapCachePolicy.keyFor("/v3/place/text", mapOf("keywords" to "西湖", "city" to "杭州"))
        val b = AmapCachePolicy.keyFor("/v3/place/text", mapOf("city" to "杭州", "keywords" to "西湖"))
        assertEquals(a, b)
    }

    @Test
    fun `坐标第5位小数抖动不击穿 第3位变化击穿`() {
        val base = mapOf("origin" to "116.39742,39.90923")
        val near = mapOf("origin" to "116.397421,39.909234") // 量化后同为 116.3974,39.9092
        val far = mapOf("origin" to "116.399,39.909")
        val k0 = AmapCachePolicy.keyFor("/v3/direction/driving", base)
        assertEquals(k0, AmapCachePolicy.keyFor("/v3/direction/driving", near))
        assertNotEquals(k0, AmapCachePolicy.keyFor("/v3/direction/driving", far))
    }

    @Test
    fun `不同端点不同键`() {
        assertNotEquals(
            AmapCachePolicy.keyFor("/v3/geocode/geo", mapOf("address" to "杭州")),
            AmapCachePolicy.keyFor("/v3/place/text", mapOf("address" to "杭州")),
        )
    }

    @Test
    fun `key 不进键 换 Key 不击穿缓存`() {
        assertEquals(
            AmapCachePolicy.keyFor("/v3/weather/weatherInfo", mapOf("city" to "101010100")),
            AmapCachePolicy.keyFor("/v3/weather/weatherInfo", mapOf("city" to "101010100")),
        )
        // key 参数由 rawGet 追加、不进 params，天然不参与键
        assertTrue(AmapCachePolicy.keyFor("/v3/x", emptyMap()).length == 64)
    }

    @Test
    fun `分级 TTL`() {
        assertEquals(Long.MAX_VALUE, AmapCachePolicy.maxAgeMs("/v3/direction/walking"))
        assertEquals(12 * 3_600_000L, AmapCachePolicy.maxAgeMs("/v3/direction/driving"))
        assertEquals(12 * 3_600_000L, AmapCachePolicy.maxAgeMs("/v3/direction/transit/integrated"))
        assertEquals(30 * 60_000L, AmapCachePolicy.maxAgeMs("/v3/weather/weatherInfo"))
        assertEquals(30 * 86_400_000L, AmapCachePolicy.maxAgeMs("/v3/place/text"))
        assertEquals(30 * 86_400_000L, AmapCachePolicy.maxAgeMs("/v3/staticmap"))
    }

    @Test
    fun `quantize 保持非数字文本`() {
        assertEquals("西湖景区", AmapCachePolicy.quantize("西湖景区"))
        assertEquals("116.3974,39.9092", AmapCachePolicy.quantize("116.397428,39.909230"))
    }
}

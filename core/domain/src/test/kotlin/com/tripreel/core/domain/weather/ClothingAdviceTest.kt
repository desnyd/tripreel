package com.tripreel.core.domain.weather

import com.tripreel.core.model.Provenance
import com.tripreel.core.model.WeatherInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClothingAdviceTest {

    private fun w(text: String, lo: Int?, hi: Int?, src: String = "amap-v3-weather") =
        WeatherInfo(text, lo, hi, Provenance(src))

    @Test
    fun `没数据就没建议 不瞎编`() {
        assertNull(ClothingAdvice.forDay(null))
        assertNull(ClothingAdvice.forDay(w("", null, null)))
    }

    @Test
    fun `温度分档给对应穿衣`() {
        assertTrue(ClothingAdvice.forDay(w("晴", 26, 35))!!.outfit.contains("短袖"))
        assertTrue(ClothingAdvice.forDay(w("多云", 8, 14))!!.outfit.contains("外套"))
        assertTrue(ClothingAdvice.forDay(w("多云", -8, -1))!!.outfit.contains("羽绒"))
    }

    @Test
    fun `分档边界取整点`() {
        // 22 是舒适偏暖的下沿，21 是微凉的上沿
        assertTrue(ClothingAdvice.forDay(w("多云", 15, 22))!!.outfit.contains("薄外套"))
        assertTrue(ClothingAdvice.forDay(w("多云", 15, 21))!!.outfit.contains("针织"))
    }

    @Test
    fun `下雨提示带伞 暴雨提示防水`() {
        assertTrue(ClothingAdvice.forDay(w("小雨", 18, 24))!!.notes.any { it.contains("折叠伞") })
        assertTrue(ClothingAdvice.forDay(w("暴雨", 18, 24))!!.notes.any { it.contains("防水外套") })
    }

    @Test
    fun `昼夜温差大要叠穿`() {
        val a = ClothingAdvice.forDay(w("多云", 6, 20))!!
        assertTrue(a.notes.any { it.contains("温差 14℃") })
    }

    @Test
    fun `早晚很冷白天不热也提示带外套`() {
        val a = ClothingAdvice.forDay(w("晴", 4, 13))!!
        assertTrue(a.notes.any { it.contains("早晚只有 4℃") })
    }

    @Test
    fun `高温晴天提示防晒 高温非晴天提示防中暑`() {
        assertTrue(ClothingAdvice.forDay(w("晴", 24, 34))!!.notes.any { it.contains("防晒") })
        val cloudy = ClothingAdvice.forDay(w("阴", 26, 34))!!
        assertTrue(cloudy.notes.any { it.contains("中暑") })
        assertFalse(cloudy.notes.any { it.contains("防晒霜") })
    }

    @Test
    fun `雪 雷 雾 沙尘 风各有提示`() {
        assertTrue(ClothingAdvice.forDay(w("小雪", -3, 2))!!.notes.any { it.contains("防滑") })
        assertTrue(ClothingAdvice.forDay(w("雷阵雨", 20, 28))!!.notes.any { it.contains("雷暴") })
        assertTrue(ClothingAdvice.forDay(w("大雾", 8, 15))!!.notes.any { it.contains("口罩") })
        assertTrue(ClothingAdvice.forDay(w("沙尘", 8, 18))!!.notes.any { it.contains("护目") })
        assertTrue(ClothingAdvice.forDay(w("大风", 8, 18))!!.notes.any { it.contains("防风") })
        assertFalse(ClothingAdvice.forDay(w("无风", 8, 18))!!.notes.any { it.contains("防风") })
    }

    @Test
    fun `只有最低温也能给出穿衣`() {
        assertNotNull(ClothingAdvice.forDay(w("阴", 3, null)))
    }

    @Test
    fun `只有天气文字没有温度 给出提示但不编穿衣档位`() {
        val a = ClothingAdvice.forDay(w("小雨", null, null))!!
        assertTrue(a.notes.any { it.contains("折叠伞") })
        assertEquals("按当天天气准备", a.outfit)
    }

    @Test
    fun `全程汇总含温度区间 雨雪天数 海拔`() {
        val ws = listOf(w("晴", 2, 12), w("小雨", 5, 18), w("小雪", 0, 3), null)
        val notes = ClothingAdvice.tripNotes(ws, 3400.0)
        assertTrue(notes.any { it.contains("0~18℃") })
        assertTrue(notes.any { it.contains("2 天有雨雪") })
        assertTrue(notes.any { it.contains("海拔约 3400m") })
        assertTrue("温差 18℃ 要提示叠穿", notes.any { it.contains("可叠穿") })
    }

    @Test
    fun `海拔低于2500不提示高反`() {
        assertTrue(ClothingAdvice.tripNotes(listOf(w("晴", 10, 20)), 1800.0).none { it.contains("高反") })
        assertTrue(ClothingAdvice.tripNotes(listOf(w("晴", 10, 20)), null).none { it.contains("高反") })
    }

    @Test
    fun `含气候参考时提醒刷新真实预报 纯预报不提醒`() {
        val ref = ClothingAdvice.tripNotes(listOf(w("晴", 1, 5, WeatherInfo.CLIMATE_SOURCE)), null)
        assertTrue(ref.any { it.contains("气候参考") && it.contains("刷新") })
        val real = ClothingAdvice.tripNotes(listOf(w("晴", 1, 5)), null)
        assertTrue(real.none { it.contains("气候参考") })
    }

    @Test
    fun `没有任何天气时全程汇总为空`() {
        assertTrue(ClothingAdvice.tripNotes(listOf(null, null), null).isEmpty())
    }

    @Test
    fun `气候参考标志由来源前缀派生`() {
        assertEquals(true, w("晴", 1, 2, WeatherInfo.CLIMATE_SOURCE).isClimateReference)
        assertEquals(false, w("晴", 1, 2).isClimateReference)
    }
}

package com.tripreel.core.film

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 车头朝向补偿回归测试（真机 bug：🚗 车头天生朝左，直接 rotate(heading) 差 90°，
 * 用户描述"像立起来走一样"）。语义：最终旋转 = heading + offset，
 * 使字形默认车头方位转到行进方向。
 */
class VehicleGlyphsTest {

    @Test
    fun `左向字形 车头朝左 需补90度`() {
        // 🚗 🚄 🚶 🚌 等 Noto 车头朝左(270°)：heading=0(北) 时旋转 +90 → 车头指北
        assertEquals(90f, VehicleGlyphs.headingOffset("🚗"))
        assertEquals(90f, VehicleGlyphs.headingOffset("🚄"))
        assertEquals(90f, VehicleGlyphs.headingOffset("🚶"))
        assertEquals(90f, VehicleGlyphs.headingOffset("🚌"))
    }

    @Test
    fun `飞机默认朝右上 补负45度`() {
        assertEquals(-45f, VehicleGlyphs.headingOffset("✈️"))
    }

    @Test
    fun `船与自行车默认朝右 补负90度`() {
        assertEquals(-90f, VehicleGlyphs.headingOffset("⛴️"))
        assertEquals(-90f, VehicleGlyphs.headingOffset("🚲"))
    }

    @Test
    fun `补偿后车头恒指向行进方向`() {
        // 车 heading=90(东)：270°默认 + (90+90) = 450 ≡ 90 东 ✓
        val heading = 90f
        val rotation = heading + VehicleGlyphs.headingOffset("🚗")
        assertEquals(90f, ((270f + rotation) % 360f))
    }
}

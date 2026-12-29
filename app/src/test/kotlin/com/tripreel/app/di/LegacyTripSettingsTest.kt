package com.tripreel.app.di

import com.tripreel.core.data.repo.TripSettings
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class LegacyTripSettingsTest {

    @Test
    fun `旧版散落的键按行程归拢 升级后同行人预算和影片微调都还在`() {
        val out = LegacyTripSettings.parse(
            mapOf(
                "travelers.t1" to "我,小王", "budget.t1" to 500_000L, "filmExclude.t1" to "m1|m2",
                "filmOrder.t2" to "s1:m3,m4",
            ),
        )
        assertEquals(TripSettings(companions = "我,小王", budgetCents = 500_000L, filmExclude = "m1|m2"), out["t1"])
        assertEquals("s1:m3,m4", out["t2"]?.filmOrder)
        assertEquals(setOf("t1", "t2"), out.keys)
    }

    @Test
    fun `搬家只认自己的键 搜索历史这类别的设置不能被当成旧键清掉`() {
        assertFalse(LegacyTripSettings.isLegacyKey("poiHistory"))
        assertTrue(LegacyTripSettings.isLegacyKey("budget.t1"))
        assertTrue(LegacyTripSettings.parse(mapOf("poiHistory" to "洱海")).isEmpty())
    }
}

package com.tripreel.core.domain.checkup

import org.junit.Assert.assertEquals
import org.junit.Test

class RoadbookNumbersTest {

    @Test
    fun `km格式 不低于100取整 低于100一位小数`() {
        assertEquals("643km", RoadbookNumbers.km(643.2))
        assertEquals("42.5km", RoadbookNumbers.km(42.53))
        assertEquals("42km", RoadbookNumbers.km(42.0))
        assertEquals("99.6km", RoadbookNumbers.km(99.6))
        assertEquals("100km", RoadbookNumbers.km(99.96))
    }

    @Test
    fun `kmDuration roadbook样式`() {
        assertEquals("643km · 约6.7h", RoadbookNumbers.kmDuration(643.0, 405.0))
        assertEquals("42.5km · 约35min", RoadbookNumbers.kmDuration(42.5, 35.2))
        assertEquals("60km · 约1h", RoadbookNumbers.kmDuration(60.0, 60.0))
    }

    @Test
    fun `clock 分钟转HH MM 跨天归一`() {
        assertEquals("09:30", RoadbookNumbers.clock(570))
        assertEquals("00:00", RoadbookNumbers.clock(0))
        assertEquals("08:00", RoadbookNumbers.clock(1440 + 480))
        assertEquals("23:59", RoadbookNumbers.clock(1439))
    }
}

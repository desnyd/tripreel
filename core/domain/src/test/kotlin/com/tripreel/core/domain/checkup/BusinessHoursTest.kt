package com.tripreel.core.domain.checkup

import com.tripreel.core.domain.checkup.BusinessHours.Window
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

class BusinessHoursTest {

    @Test
    fun `单窗口解析`() {
        assertEquals(listOf(Window(540, 1020)), BusinessHours.windows("09:00-17:00"))
    }

    @Test
    fun `多窗口与备注混排`() {
        val ws = BusinessHours.windows("08:30-12:00,14:00-18:00（17:30停止入场）")
        assertEquals(listOf(Window(510, 720), Window(840, 1080)), ws)
    }

    @Test
    fun `全角冒号与波浪线`() {
        assertEquals(listOf(Window(540, 1260)), BusinessHours.windows("09：00～21：00"))
    }

    @Test
    fun `跨午夜窗口包含两端`() {
        val w = BusinessHours.windows("18:00-02:00").single()
        assertTrue(w.contains(18 * 60))
        assertTrue(w.contains(23 * 60 + 30))
        assertTrue(w.contains(60)) // 凌晨 1 点
        assertFalse(w.contains(3 * 60))
        assertFalse(w.contains(15 * 60))
    }

    @Test
    fun `24小时`() {
        val w = BusinessHours.windows("24小时营业").single()
        assertTrue(w.contains(0))
        assertTrue(w.contains(1439))
    }

    @Test
    fun `解析不出等于空`() {
        assertTrue(BusinessHours.windows(null).isEmpty())
        assertTrue(BusinessHours.windows("详见公告").isEmpty())
    }

    @Test
    fun `单日闭馆`() {
        assertEquals(setOf(DayOfWeek.TUESDAY), BusinessHours.closedDays("09:00-17:00 周二闭馆"))
        assertEquals(setOf(DayOfWeek.MONDAY), BusinessHours.closedDays("每周一休息"))
    }

    @Test
    fun `区间闭馆`() {
        val days = BusinessHours.closedDays("09:00-17:00 周一至周五闭馆")
        assertEquals(
            setOf(
                DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY,
            ),
            days,
        )
    }

    @Test
    fun `无闭馆字样不误报`() {
        assertTrue(BusinessHours.closedDays("09:00-17:00 周一开放").isEmpty())
        assertTrue(BusinessHours.closedDays(null).isEmpty())
    }
}

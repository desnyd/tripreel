package com.tripreel.core.domain.reminder

import com.tripreel.core.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 提醒不能骚扰：每类只发一次、没日期不猜、过期不追。 */
class RemindersTest {

    private val today = LocalDate.of(2027, 3, 10)

    private fun trip(start: String?, days: Int = 3, id: String = "t1") = Trip(id = id, name = "苏州", days = days, startDate = start)

    private fun due(t: Trip, media: Int = 0, sent: Set<String> = emptySet()) =
        Reminders.due(listOf(t), { media }, today, sent)

    @Test
    fun `出发前三天到一天是天气准备`() {
        val r = due(trip("2027-03-13")).single()
        assertEquals(ReminderKind.PrepWeather, r.kind)
        assertTrue(r.title.contains("3 天后"))
        assertEquals(ReminderKind.PrepWeather, due(trip("2027-03-11")).single().kind)
    }

    @Test
    fun `更远的未来和没有日期都不提醒`() {
        assertTrue(due(trip("2027-03-14")).isEmpty())
        assertTrue(due(trip(null)).isEmpty())
    }

    @Test
    fun `坏日期不崩也不提醒`() = assertTrue(due(trip("下周五")).isEmpty())

    @Test
    fun `出发当天提醒带路书`() = assertEquals(ReminderKind.DepartToday, due(trip("2027-03-10")).single().kind)

    @Test
    fun `旅途中不打扰`() = assertTrue(due(trip("2027-03-09")).isEmpty()) // 9/10/11 进行中

    @Test
    fun `行程结束后一周内提醒成片 带照片张数`() {
        val r = due(trip("2027-03-05"), media = 42).single() // 5/6/7 结束，今天是结束后第 3 天
        assertEquals(ReminderKind.PostTripFilm, r.kind)
        assertTrue(r.text.contains("42 张"))
    }

    @Test
    fun `没有照片时提示导入而不是显示0张`() {
        val r = due(trip("2027-03-05"), media = 0).single()
        assertTrue(r.text.contains("导入"))
        assertTrue(!r.text.contains("0 张"))
    }

    @Test
    fun `结束超过一周不再追`() {
        assertTrue(due(trip("2027-02-20")).isEmpty())
        assertEquals(ReminderKind.PostTripFilm, due(trip("2027-03-01")).single().kind) // 结束后第 7 天仍提醒
        assertTrue(due(trip("2027-02-28")).isEmpty())                                  // 第 8 天不再
    }

    @Test
    fun `每类提醒每个行程只发一次`() {
        val first = due(trip("2027-03-12")).single()
        assertEquals("t1:PrepWeather", first.key)
        assertTrue(due(trip("2027-03-12"), sent = setOf(first.key)).isEmpty())
    }

    @Test
    fun `别的行程的已发记录不影响本行程`() {
        assertEquals(1, due(trip("2027-03-12", id = "t2"), sent = setOf("t1:PrepWeather")).size)
    }

    @Test
    fun `多个行程各自判断`() {
        val trips = listOf(trip("2027-03-12", id = "a"), trip("2027-03-10", id = "b"), trip("2027-04-20", id = "c"))
        val out = Reminders.due(trips, { 0 }, today, emptySet())
        assertEquals(listOf("a", "b"), out.map { it.tripId })
    }

    @Test
    fun `单日行程的结束日就是出发日`() {
        val oneDay = trip("2027-03-09", days = 1) // 昨天出发昨天结束
        assertEquals(ReminderKind.PostTripFilm, due(oneDay).single().kind)
    }
}

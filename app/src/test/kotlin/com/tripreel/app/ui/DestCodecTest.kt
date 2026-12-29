package com.tripreel.app.ui

import org.junit.Test
import org.junit.Assert.assertEquals

class DestCodecTest {

    @Test
    fun `系统回收后每种页面都能原样恢复`() {
        val all = listOf(
            Dest.Trips, Dest.Settings, Dest.NewTrip(), Dest.NewTrip("上海:三天,看海"), Dest.CopyPaste, Dest.Footprint, Dest.Web,
            Dest.Editor("t1"), Dest.Map("t1"), Dest.Media("t1"), Dest.Film("t1"), Dest.Bookings("t1"), Dest.YearFilm(2026), Dest.Expense("t1"),
        )
        assertEquals(all, all.map { DestCodec.decode(DestCodec.encode(it)) })
    }

    @Test
    fun `记一笔的弹窗是一次性的 恢复后不再自己弹出来`() {
        assertEquals(Dest.Expense("t1"), DestCodec.decode(DestCodec.encode(Dest.Expense("t1", quickAdd = true))))
    }

    @Test
    fun `认不出的条目丢掉 栈底永远是首页 否则返回键会直接退出或白屏`() {
        assertEquals(listOf(Dest.Trips), DestCodec.decodeStack(listOf("gone:1", "year:abc")))
        assertEquals(listOf(Dest.Trips, Dest.Editor("t1")), DestCodec.decodeStack(listOf("editor:t1")))
        assertEquals(listOf(Dest.Trips, Dest.Editor("t1")), DestCodec.decodeStack(listOf("trips", "editor:t1")))
    }
}

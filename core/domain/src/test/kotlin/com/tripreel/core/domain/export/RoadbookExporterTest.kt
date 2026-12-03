package com.tripreel.core.domain.export

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.Provenance
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import com.tripreel.core.model.Day
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadbookExporterTest {

    private fun assertContains(haystack: String, needle: String) =
        assertTrue("缺少片段: $needle", haystack.contains(needle))

    private val origin = LatLng(26.872, 100.233)
    private val dest = LatLng(26.920, 100.260)

    private fun fixtureTrip() = Trip(
        id = "t1", name = "丽江", origin = "成都", destination = "丽江",
        startDate = "2026-12-01", days = 1, travelers = 2,
    )

    private fun day() = Day(id = "t1-d1", tripId = "t1", index = 1, date = "2026-12-01", title = "古城慢游", city = "丽江")

    private fun stops() = listOf(
        Stop(id = "t1-d1a1", dayId = "t1-d1", order = 0, name = "玉龙雪山", type = StayType.Attraction,
            coord = dest, amapPoiId = "B0FF", verified = true, startMinutes = 540, endMinutes = 720,
            intro = "冰川公园大索道", ticketYuan = 100.0),
        Stop(id = "t1-d1a2", dayId = "t1-d1", order = 1, name = "蓝月谷", type = StayType.Attraction,
            coord = LatLng(27.12, 100.25), amapPoiId = "B0GG", verified = true, startMinutes = 780),
    )

    private fun leg(planned: RouteGeometry?) = Leg(
        id = "leg-t1-d1-0", fromStopId = "t1-d1a1", toStopId = "t1-d1a2",
        mode = TransportMode.Car, planned = planned,
    )

    @Test
    fun `渲染Day标题与时刻`() {
        val html = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), emptyList(), { it }, "2026-11-23")
        assertContains(html, "Day 1")
        assertContains(html, "古城慢游")
        assertContains(html, "09:00")
        assertContains(html, "玉龙雪山")
        assertContains(html, "门票 100元")
        // 无 provenance 的票价必须标注待核实
        assertContains(html, "AI预估，购票前核实")
    }

    @Test
    fun `日图 dataURI 渲染为 img 缺天不渲染`() {
        val html = RoadbookExporter.render(
            fixtureTrip(), listOf(day()), stops(), emptyList(), { it }, "2026-11-24",
            dayImages = mapOf(1 to "data:image/png;base64,QUJD"),
        )
        assertContains(html, "<img src=\"data:image/png;base64,QUJD\"")
        val plain = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), emptyList(), { it }, "2026-11-24")
        assertFalse(plain.contains("<img"))
    }

    @Test
    fun `实测段直显 估算段加约前缀`() {        val measured = RouteGeometry(RouteSource.Planned, listOf(origin, dest), 643.0, 405.0, Provenance("amap-v3-driving", "2026-11-20"))
        val htmlM = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), listOf(leg(measured)), { it }, "g")
        assertContains(htmlM, "643km · 约6.7h")
        assertFalse(htmlM.contains("→ Car 约643km")) // 实测不加「约」
        val est = RouteGeometry(RouteSource.StraightLine, listOf(origin, dest), 12.4, 15.0)
        val htmlE = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), listOf(leg(est)), { it }, "g")
        assertContains(htmlE, "→ Car 约12.4km")
    }

    @Test
    fun `amapuri按钮使用注入的GCJ坐标`() {
        // 注入一个恒定偏移，验证导出确实经过转换而不是直接写 WGS84
        val gcjShift: (LatLng) -> LatLng = { LatLng(it.lat + 0.01, it.lng + 0.01) }
        val html = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), emptyList(), gcjShift, "g")
        assertContains(html, "amapuri://poi/detail?poiname=蓝月谷")
        assertContains(html, "lat=27.13")
        assertContains(html, "lon=100.26")
        assertContains(html, "poiid=B0GG")
    }

    @Test
    fun `缺字段不渲染 转义安全`() {
        val nasty = stops().map { it.copy(name = "<script>&\"x", intro = null, ticketYuan = null) }
        val html = RoadbookExporter.render(fixtureTrip(), listOf(day().copy(title = null, weather = null)), nasty, emptyList(), { it }, "g")
        assertFalse(html.contains("<script>"))
        assertContains(html, "&lt;script&gt;&amp;&quot;x")
        assertFalse(html.contains("门票"))
        assertFalse(html.contains("冰川公园大索道"))
    }

    @Test
    fun `foot列出实测查询日期`() {
        val measured = RouteGeometry(RouteSource.Planned, listOf(origin, dest), 30.0, 40.0, Provenance("amap", "2026-11-21"))
        val html = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), listOf(leg(measured)), { it }, "2026-11-23")
        assertContains(html, "2026-11-21")
        assertContains(html, "tripreel 生成于 2026-11-23")
    }

    @Test
    fun `同输入必同输出`() {
        val a = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), emptyList(), { it }, "g")
        val b = RoadbookExporter.render(fixtureTrip(), listOf(day()), stops(), emptyList(), { it }, "g")
        assertTrue(a == b)
    }
}

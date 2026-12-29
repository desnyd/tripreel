package com.tripreel.core.domain.leg

import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 路段必须跟着站序走：这是「重排/增删后里程、地图、路书不错位」的底线。 */
class LegSyncTest {

    private val d1 = Day("d1", "t", 1)
    private val d2 = Day("d2", "t", 2)
    private val d3 = Day("d3", "t", 3)
    private val here = LatLng(31.23, 121.47)

    private fun stop(id: String, day: String, order: Int, type: StayType = StayType.Attraction, coord: LatLng? = here) =
        Stop(id = id, dayId = day, order = order, name = id, type = type, coord = coord, verified = coord != null)

    private fun measured(from: String, to: String) = Leg(
        id = "old-$from-$to", fromStopId = from, toStopId = to, mode = TransportMode.Walk,
        planned = RouteGeometry(RouteSource.Planned, listOf(here, here), 1.2, 15.0),
    )

    private fun pairs(legs: List<Leg>) = legs.map { it.fromStopId to it.toStopId }

    @Test
    fun `拖拽重排后旧对作废新对待实测`() {
        // 原序 A→B→C，拖成 A→C→B：A-C、C-B 是新对，A-B、B-C 作废
        val stops = listOf(stop("A", "d1", 1), stop("C", "d1", 2), stop("B", "d1", 3))
        val out = LegSync.resync(listOf(d1), stops, listOf(measured("A", "B"), measured("B", "C")))
        assertEquals(listOf("A" to "C", "C" to "B"), pairs(out))
        assertTrue("新对不能沿用旧几何", out.all { it.planned == null })
        assertTrue(out.all { it.note == "待实测" })
    }

    @Test
    fun `仍然相邻的对原样保留实测几何和id和交通方式`() {
        val stops = listOf(stop("A", "d1", 1), stop("B", "d1", 2), stop("C", "d1", 3))
        val keep = measured("A", "B")
        val out = LegSync.resync(listOf(d1), stops, listOf(keep, measured("B", "C")))
        assertEquals(keep, out.first { it.fromStopId == "A" })
    }

    @Test
    fun `站点换了坐标 两侧旧里程作废 实拍轨迹保留 别的段不动`() {
        val gps = RouteGeometry(RouteSource.Gps, listOf(here, here), 1.0, 10.0)
        val out = LegSync.relocated(listOf(measured("A", "B").copy(actual = gps), measured("B", "C"), measured("C", "D")), setOf("B"))
        assertEquals(listOf(true, true, false), out.map { it.planned == null })
        assertEquals(gps, out[0].actual)
    }

    @Test
    fun `GPS实拍轨迹随保留的路段一起保留`() {
        val gps = measured("A", "B").copy(actual = RouteGeometry(RouteSource.Gps, listOf(here, here), 1.0, 10.0))
        val out = LegSync.resync(listOf(d1), listOf(stop("A", "d1", 1), stop("B", "d1", 2)), listOf(gps))
        assertNotNull(out.single().actual)
    }

    @Test
    fun `跨天衔接并跳过空天`() {
        val stops = listOf(stop("A", "d1", 1), stop("B", "d3", 1)) // d2 是空天
        val out = LegSync.resync(listOf(d1, d2, d3), stops, emptyList())
        assertEquals(listOf("A" to "B"), pairs(out))
        assertEquals("跨天，待实测", out.single().note)
    }

    @Test
    fun `按天序而不是传入顺序排链`() {
        val stops = listOf(stop("B", "d2", 1), stop("A", "d1", 1))
        assertEquals(listOf("A" to "B"), pairs(LegSync.resync(listOf(d2, d1), stops, emptyList())))
    }

    @Test
    fun `把站移到别的天后两头都重新衔接`() {
        val stops = listOf(stop("A", "d1", 1), stop("B", "d2", 1), stop("C", "d2", 2))
        val out = LegSync.resync(listOf(d1, d2), stops, listOf(measured("B", "C")))
        assertEquals(listOf("A" to "B", "B" to "C"), pairs(out))
        assertNotNull("B-C 没变，实测不能丢", out.first { it.fromStopId == "B" }.planned)
        assertNull(out.first { it.fromStopId == "A" }.planned)
    }

    @Test
    fun `无坐标餐饮不进游览链 住宿串起前后两天`() {
        val stops = listOf(
            stop("A", "d1", 1),
            stop("lunch", "d1", 2, StayType.Restaurant, coord = null),
            stop("hotel", "d1", 3, StayType.Hotel),
            stop("B", "d2", 1),
        )
        assertEquals(listOf("A" to "hotel", "hotel" to "B"), pairs(LegSync.resync(listOf(d1, d2), stops, emptyList())))
    }

    @Test
    fun `有坐标的餐馆进链 最后一晚住宿不进链`() {
        val stops = listOf(
            stop("A", "d1", 1),
            stop("eat", "d1", 2, StayType.Restaurant),
            stop("hotel", "d1", 3, StayType.Hotel),
        )
        assertEquals(listOf("A" to "eat"), pairs(LegSync.resync(listOf(d1), stops, emptyList())))
    }

    @Test
    fun `次日首站从前一晚住宿出发`() {
        val stops = listOf(stop("A", "d1", 1), stop("hotel", "d1", 2, StayType.Hotel), stop("B", "d2", 1))
        assertEquals(listOf("A" to "hotel", "hotel" to "B"), pairs(LegSync.resync(listOf(d1, d2), stops, emptyList())))
    }

    @Test
    fun `新地点排在住宿前面`() {
        val day = listOf(stop("A", "d1", 1), stop("hotel", "d1", 2, StayType.Hotel))
        val out = LegSync.appendToDay(day, stop("B", "d1", 0))
        assertEquals(listOf("B" to 2, "hotel" to 3), out.map { it.id to it.order })
    }

    @Test
    fun `给了起终点就补出发和到达 出发时间按首站倒推`() {
        val days = listOf(com.tripreel.core.model.Day(id = "d1", tripId = "t", index = 1))
        val trip = com.tripreel.core.model.Trip(id = "t", name = "n", origin = "上海", destination = "杭州", days = 1)
        val spot = com.tripreel.core.model.Stop(
            id = "a", dayId = "d1", order = 1, name = "灵山", type = com.tripreel.core.model.StayType.Attraction,
            coord = com.tripreel.core.model.LatLng(31.4, 120.1), startMinutes = 600,
        )
        val stops = LegSync.withEndpoints(trip, days, listOf(spot), com.tripreel.core.model.LatLng(31.2, 121.5), com.tripreel.core.model.LatLng(30.25, 120.15))
        assertEquals(listOf("从上海出发", "灵山", "抵达杭州"), stops.sortedBy { it.order }.map { it.name })
        assertEquals(stops, LegSync.withEndpoints(trip, days, stops, null, null))
        val legs = LegSync.resync(days, stops, emptyList()).map {
            it.copy(planned = com.tripreel.core.model.RouteGeometry(com.tripreel.core.model.RouteSource.Planned, emptyList(), 150.0, 120.0))
        }
        assertEquals(480, LegSync.timedArrivals(stops, legs, days).first(LegSync::isDeparture).startMinutes)
    }

    @Test
    fun `节假日首日末日最堵 平日不加`() {
        val f = com.tripreel.core.domain.checkup.ChinaHolidays::trafficFactor
        assertEquals(listOf(1.3, 1.5, 1.2, 1.4, 1.0), listOf("2027-04-30", "2027-05-01", "2027-05-03", "2027-05-05", "2027-05-12").map { f(it) })
    }

    @Test
    fun `没定位的景点留在链上等补坐标`() {
        val stops = listOf(stop("A", "d1", 1), stop("X", "d1", 2, coord = null), stop("B", "d1", 3))
        val out = LegSync.resync(listOf(d1), stops, emptyList())
        assertEquals(listOf("A" to "X", "X" to "B"), pairs(out))
    }

    @Test
    fun `删掉中间站后前后站直接衔接`() {
        val out = LegSync.resync(listOf(d1), listOf(stop("A", "d1", 1), stop("C", "d1", 3)), listOf(measured("A", "B"), measured("B", "C")))
        assertEquals(listOf("A" to "C"), pairs(out))
    }

    @Test
    fun `只有一站或没有站时没有路段`() {
        assertTrue(LegSync.resync(listOf(d1), listOf(stop("A", "d1", 1)), emptyList()).isEmpty())
        assertTrue(LegSync.resync(listOf(d1), emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `新路段id由端点决定 重复同步结果稳定`() {
        val stops = listOf(stop("A", "d1", 1), stop("B", "d1", 2))
        val first = LegSync.resync(listOf(d1), stops, emptyList())
        assertEquals("leg-A-B", first.single().id)
        assertEquals(first, LegSync.resync(listOf(d1), stops, first))
    }

    @Test
    fun `远距离默认高铁或飞机 近距离自驾 缺坐标回落自驾`() {
        val sh = stop("sh", "d1", 1, coord = LatLng(31.23, 121.47))
        val bj = stop("bj", "d1", 2, coord = LatLng(39.90, 116.40))     // ≈1070km
        val urumqi = stop("ur", "d1", 3, coord = LatLng(43.82, 87.62))  // 北京→乌鲁木齐 ≈2400km
        val suzhou = stop("sz", "d1", 4, coord = LatLng(31.30, 120.58)) // ≈85km
        val unknown = stop("x", "d1", 5, coord = null)
        assertEquals(TransportMode.HighspeedRail, LegSync.defaultMode(sh, bj))
        assertEquals(TransportMode.Flight, LegSync.defaultMode(bj, urumqi))
        assertEquals(TransportMode.Car, LegSync.defaultMode(sh, suzhou))
        assertEquals(TransportMode.Car, LegSync.defaultMode(sh, unknown))
    }

    @Test
    fun `新建的跨城路段用远距离默认方式`() {
        val stops = listOf(
            stop("sh", "d1", 1, coord = LatLng(31.23, 121.47)),
            stop("bj", "d2", 1, coord = LatLng(39.90, 116.40)),
        )
        assertEquals(TransportMode.HighspeedRail, LegSync.resync(listOf(d1, d2), stops, emptyList()).single().mode)
    }
}

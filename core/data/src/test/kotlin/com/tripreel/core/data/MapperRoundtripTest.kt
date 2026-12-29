package com.tripreel.core.data

import com.tripreel.core.data.mapper.Mappers
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.Provenance
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import com.tripreel.core.model.TripMeta
import com.tripreel.core.model.WeatherInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapperRoundtripTest {
    private val coord = LatLng(26.8721, 100.2296)

    @Test
    fun `stop 往返一致`() {
        val stop = Stop(
            id = "s1", dayId = "t1-d1", order = 1, name = "黑龙潭",
            type = StayType.Attraction, coord = coord, amapPoiId = "B0FFF", verified = true,
            startMinutes = 540, endMinutes = 660,
            ticketYuan = 0.0, notes = "冰川公园",
        )
        val back = Mappers.fromEntity(Mappers.toEntity(stop, "t1"))
        assertEquals(stop, back)
    }

    @Test
    fun `trip meta 往返一致 且默认值不占列`() {
        val meta = TripMeta(
            waypoints = listOf("苏州", "无锡"), originHasStops = false, destinationHasStops = false,
            alongRoute = true, requirement = "上海出发玩苏州无锡再回上海",
            tips = listOf("拙政园要预约"), climateNotes = listOf("梅雨季带伞"),
        )
        val trip = Trip(id = "t1", name = "江南", days = 3, meta = meta)
        assertEquals(trip, Mappers.fromEntity(Mappers.toEntity(trip)))
        // 默认 meta 不写 JSON：旧行（迁移后 NULL）与「新建的默认行」读出来等价
        val plain = Trip(id = "t2", name = "x", days = 1)
        assertNull(Mappers.toEntity(plain).metaJson)
        assertEquals(TripMeta(), Mappers.fromEntity(Mappers.toEntity(plain)).meta)
    }

    @Test
    fun `损坏的 metaJson 回落默认而不是让行程打不开`() {
        val broken = Mappers.toEntity(Trip(id = "t3", name = "x", days = 1)).copy(metaJson = "{not json")
        assertEquals(TripMeta(), Mappers.fromEntity(broken).meta)
        // 字段多出来（新版写、旧版读）也要容忍
        val future = broken.copy(metaJson = """{"waypoints":["苏州"],"somethingNew":1}""")
        assertEquals(listOf("苏州"), Mappers.fromEntity(future).meta.waypoints)
    }

    @Test
    fun `leg 带实测几何往返一致`() {
        val leg = Leg(
            id = "l1", fromStopId = "s1", toStopId = "s2", mode = TransportMode.Car,
            planned = RouteGeometry(
                source = RouteSource.Planned,
                points = listOf(coord, LatLng(26.9, 100.3)),
                distanceKm = 21.4, durationMin = 35.0,
                provenance = Provenance("amap-v3-driving", queriedAt = "2026-11-23"),
            ),
            note = "AI预估 20km（待实测）",
        )
        val back = Mappers.fromEntity(Mappers.toEntity(leg, "t1"))
        assertEquals(leg, back)
        assertEquals(RouteSource.Planned, back.planned!!.source)
        assertEquals(2, back.planned!!.points.size)
        // 经纬度不许互换
        assertEquals(26.8721, back.planned!!.points[0].lat, 1e-9)
        assertEquals(100.2296, back.planned!!.points[0].lng, 1e-9)
    }

    @Test
    fun `trip 往返一致且空 avoid 不破`() {
        val trip = Trip(id = "t1", name = "丽江", origin = "北京", startDate = "2026-11-28", days = 2, revision = 3)
        val back = Mappers.fromEntity(Mappers.toEntity(trip))
        assertEquals(trip, back)
        assertTrue(back.avoidList.isEmpty())
    }

    @Test
    fun `media 未归类池往返`() {
        val m = MediaRef(id = "m1", uri = "content://x/1", kind = MediaKind.Photo)
        val back = Mappers.fromEntity(Mappers.toEntity(m, "t1"))
        assertEquals(m, back)
        assertNull(back.stopId)
    }

    @Test
    fun `day 天气序列化往返`() {
        val day = Day(
            id = "t1-d1", tripId = "t1", index = 1, date = "2026-11-28", title = "抵达", city = "丽江",
            weather = WeatherInfo(text = "晴", lowC = 12, highC = 24, provenance = Provenance("amap-v3-weather", queriedAt = "2026-11-23")),
        )
        val back = Mappers.fromEntity(Mappers.toEntity(day))
        assertEquals(day, back)
        assertEquals("晴", back.weather!!.text)
    }

    @Test
    fun `points 编解码不退化空表`() {
        val pts = listOf(LatLng(1.5, 2.5), LatLng(3.5, 4.5))
        assertEquals(pts, Mappers.decodePoints(Mappers.encodePoints(pts)))
        assertEquals(emptyList<LatLng>(), Mappers.decodePoints("not-json"))
    }
}

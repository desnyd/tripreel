package com.tripreel.core.data.backup

import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.PackingItem
import com.tripreel.core.model.Stop
import com.tripreel.core.model.StayType
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupServiceTest {

    private fun bundle() = TripBundle(
        trip = Trip(id = "tOld", name = "丽江", destination = "丽江", days = 2),
        days = listOf(
            Day(id = "tOld-d1", tripId = "tOld", index = 1, city = "丽江"),
            Day(id = "tOld-d2", tripId = "tOld", index = 2, city = "束河"),
        ),
        stops = listOf(
            Stop(id = "tOld-s1", dayId = "tOld-d1", order = 1, name = "古城", type = StayType.Attraction, coord = LatLng(26.87, 100.23), verified = true),
            Stop(id = "tOld-s2", dayId = "tOld-d2", order = 1, name = "束河古镇", type = StayType.Attraction),
        ),
        legs = listOf(Leg(id = "leg-tOld-0", fromStopId = "tOld-s1", toStopId = "tOld-s2", mode = TransportMode.Car)),
        media = listOf(
            MediaRef(id = "m1", uri = "content://media/1", kind = MediaKind.Photo, stopId = "tOld-s1"),
            MediaRef(id = "m2", uri = "content://media/2", kind = MediaKind.Photo, stopId = null),
        ),
        packing = listOf(PackingItem(id = "pk0", tripId = "tOld", group = "证件", name = "身份证")),
    )

    @Test
    fun `重映射后全部 ID 换新且引用一致`() {
        val r = remapBundle(bundle(), "tNew")
        assertEquals("tNew", r.trip.id)
        assertTrue(r.days.all { it.tripId == "tNew" })
        assertTrue(r.days.none { it.id.startsWith("tOld") })
        assertTrue(r.stops.none { it.id.startsWith("tOld") })
        // 每个 stop 的 dayId 指向新 day 集合
        val dayIds = r.days.map { it.id }.toSet()
        assertTrue(r.stops.all { it.dayId in dayIds })
        // leg 端点指向新 stop 集合
        val stopIds = r.stops.map { it.id }.toSet()
        assertTrue(r.legs.all { it.fromStopId in stopIds && it.toStopId in stopIds })
        // 媒体引用跟随：m1 挂到 s1 的新 ID，m2 保持未归类
        assertEquals(r.stops[0].id, r.media[0].stopId)
        assertNull(r.media[1].stopId)
        assertTrue(r.packing.all { it.tripId == "tNew" })
    }

    @Test
    fun `重映射保留业务字段`() {
        val r = remapBundle(bundle(), "tNew")
        val s = r.stops.first { it.name == "古城" }
        assertNotNull(s.coord)
        assertTrue(s.verified)
        assertEquals(26.87, s.coord!!.lat, 1e-9)
        assertEquals(TransportMode.Car, r.legs.first().mode)
    }

    @Test
    fun `备份文件 JSON 往返`() {
        val file = BackupFile(exportedAt = "2026-11-24T12:00:00", trips = listOf(bundle()))
        val json = BACKUP_JSON.encodeToString(BackupFile.serializer(), file)
        val back = BACKUP_JSON.decodeFromString(BackupFile.serializer(), json)
        assertEquals(1, back.trips.size)
        assertEquals("丽江", back.trips[0].trip.name)
        assertEquals(2, back.trips[0].stops.size)
        assertEquals(2, back.trips[0].media.size)
    }
}

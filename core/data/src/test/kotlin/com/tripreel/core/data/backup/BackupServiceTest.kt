package com.tripreel.core.data.backup

import com.tripreel.core.data.repo.Booking
import com.tripreel.core.data.repo.BookingKind
import com.tripreel.core.data.repo.TripSettings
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
import com.tripreel.core.model.TripMeta
import kotlinx.coroutines.test.runTest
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
    fun `订单跟着新行程走，但不引用原机图片`() {
        val old = Booking("b1", "tOld", BookingKind.Hotel, "古城客栈", date = "2026-05-01", code = "A1", images = listOf("x.jpg"))
        val k = remapBundle(bundle().copy(bookings = listOf(old)), "tNew").bookings.single()
        assertEquals("tNew", k.tripId)
        assertTrue(k.id != "b1")
        assertEquals("A1", k.code)
        assertTrue(k.images.isEmpty())
    }

    @Test
    fun `住宿在入住到退房之间每天都显示，没填日期的不显示`() {
        val k = Booking("b1", "t", BookingKind.Hotel, "客栈", date = "2026-05-01", endDate = "2026-05-03")
        assertEquals(listOf(false, true, true, true, false), listOf("2026-04-30", "2026-05-01", "2026-05-02", "2026-05-03", "2026-05-04").map(k::isFor))
        assertTrue(!k.copy(date = "", endDate = "").isFor("2026-05-01"))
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
    fun `恢复后影片微调仍指向同一批照片，同行人与预算不丢`() {
        val r = remapBundle(
            bundle().copy(settings = TripSettings("我、阿青", 500_000, "m2|gone", "tOld-s1:m2,m1;gone:m1")), "tNew",
        )
        assertEquals("我、阿青", r.settings.companions)
        assertEquals(500_000, r.settings.budgetCents)
        assertEquals(r.media[1].id, r.settings.filmExclude)
        assertEquals("${r.stops[0].id}:${r.media[1].id},${r.media[0].id}", r.settings.filmOrder)
    }

    @Test
    fun `备份带 meta 往返且旧备份缺 meta 字段也能读`() {
        val withMeta = bundle().copy(trip = bundle().trip.copy(meta = TripMeta(waypoints = listOf("束河"), alongRoute = true)))
        val json = BACKUP_JSON.encodeToString(BackupFile.serializer(), BackupFile(exportedAt = "t", trips = listOf(withMeta)))
        assertEquals(listOf("束河"), BACKUP_JSON.decodeFromString(BackupFile.serializer(), json).trips[0].trip.meta.waypoints)
        // 旧版备份里 trip 没有 meta：按默认值读，不能整包恢复失败
        val old = """{"format":"tripreel-backup","exportedAt":"t","trips":[{"trip":{"id":"a","name":"x","days":1},"days":[],"stops":[],"legs":[]}]}"""
        assertEquals(TripMeta(), BACKUP_JSON.decodeFromString(BackupFile.serializer(), old).trips[0].trip.meta)
    }

    @Test
    fun `恢复时失败的行程不占用 ID 且被清理，后面的行程不受影响`() = runTest {
        val b1 = bundle()
        val b2 = bundle().copy(trip = bundle().trip.copy(name = "第二个"))
        val b3 = bundle().copy(trip = bundle().trip.copy(name = "第三个"))
        val saved = mutableListOf<Pair<String, String>>()
        val discarded = mutableListOf<String>()
        val r = restoreBundles(
            listOf(b1, b2, b3), stamp = 1000L,
            save = { id, remapped ->
                if (remapped.trip.name == "第二个") error("磁盘满")
                saved += id to remapped.trip.name
            },
            discard = { discarded += it },
        )
        assertEquals(2, r.imported)
        assertTrue(r.error!!.contains("1 个失败"))
        // ID 来自循环下标：第二个失败后，第三个是 -2 而不是撞上第二个的 -1
        assertEquals(listOf("t1000-0" to "丽江", "t1000-2" to "第三个"), saved)
        assertEquals(listOf("t1000-1"), discarded)
    }

    @Test
    fun `清理自己失败也不拖垮整包恢复`() = runTest {
        val r = restoreBundles(
            listOf(bundle(), bundle()), stamp = 1L,
            save = { id, _ -> if (id.endsWith("-0")) error("坏包") },
            discard = { error("清理也失败") },
        )
        assertEquals(1, r.imported)
    }

    @Test
    fun `恢复时协程取消照常向外传`() = runTest {
        var threw = false
        try {
            restoreBundles(listOf(bundle()), 1L, save = { _, _ -> throw kotlinx.coroutines.CancellationException("取消") }, discard = {})
        } catch (e: kotlinx.coroutines.CancellationException) {
            threw = true
        }
        assertTrue(threw)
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

package com.tripreel.app.web

import com.tripreel.app.data.SampleTrip
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.data.pipeline.TripEditor
import com.tripreel.core.data.pipeline.editVersion
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.web.EditOp
import com.tripreel.core.web.EditResult
import com.tripreel.core.web.WebProblem
import java.lang.reflect.Proxy
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内存里的行程，网页演示脚本也用它。 */
class MemoryTripStore(@Volatile var agg: TripAggregate) : TripStore {
    override suspend fun loadAggregate(tripId: String) = agg.takeIf { it.trip.id == tripId }
    override suspend fun saveAggregate(agg: TripAggregate): Long { this.agg = agg; return 0 }
    override suspend fun upsertLeg(tripId: String, leg: Leg) { agg = agg.copy(legs = agg.legs.filter { it.id != leg.id } + leg) }
}

fun demoBackend(store: MemoryTripStore, keyReady: Boolean, onDateChanged: (String) -> Unit = {}): PhoneWebBackend {
    val amap = Proxy.newProxyInstance(AMapClient::class.java.classLoader, arrayOf(AMapClient::class.java)) { _, m, args ->
        if (m.name != "searchPlace") throw UnsupportedOperationException(m.name)
        listOf(AmapPoi("p1", args[0] as String + "古城", LatLng(25.69, 100.16), "风景名胜;风景名胜", "大理", "大理市", "一塔路", null, null, "08:00-18:00"))
    } as AMapClient
    val editor = TripEditor(store.agg.trip.id, store, CoroutineScope(Dispatchers.Default), { false }, measureTrip = {})
    return PhoneWebBackend(store, { listOf(store.agg.trip) }, { editor }, amap, { keyReady }, { null }, onDateChanged)
}

class PhoneWebBackendTest {
    private val store = MemoryTripStore(SampleTrip.build(LocalDate.parse("2027-02-01")))
    private val id = store.agg.trip.id
    private val redated = ArrayList<String>()
    private val web = demoBackend(store, keyReady = true) { redated += it }

    private fun edit(op: EditOp, version: String = store.agg.editVersion()) = runBlocking { web.edit(id, version, op) }
    private fun view() = runBlocking { web.trip(id)!! }

    @Test
    fun `网页看到的天和站与手机一致 坐标换成高德的 不然地图上会偏几百米`() {
        val v = view()
        assertEquals(store.agg.days.map { it.id }, v.days.map { it.id })
        assertEquals(store.agg.stops.size, v.days.sumOf { it.stops.size })
        val s = v.days.flatMap { it.stops }.first { it.at != null }
        val (lng, lat) = s.at!!
        assertTrue(Math.abs(lng - s.stop.coord!!.lng) in 0.0005..0.01 || Math.abs(lat - s.stop.coord!!.lat) in 0.0005..0.01)
    }

    @Test
    fun `改时间备注时 坐标和营业时间不能被抹掉`() {
        val s = store.agg.stops.first { it.coord != null }
        assertEquals(EditResult.Done, edit(EditOp.SaveStop(s.id, s.dayId, " 新名字 ", StayType.Shopping, 600, null, 12.5, " ")))
        val now = store.agg.stops.first { it.id == s.id }
        assertEquals(s.copy(name = "新名字", type = StayType.Shopping, startMinutes = 600, endMinutes = null, ticketYuan = 12.5, notes = null), now)
    }

    @Test
    fun `搜到的地点能直接加进某天 带坐标和营业时间`() {
        val day = store.agg.days.last().id
        val place = runBlocking { web.searchPlaces("大理", null) }.single()
        assertEquals(StayType.Attraction, place.type)
        edit(EditOp.AddStop(day, "随便", place.type, null, place))
        val s = store.agg.stops.first { it.amapPoiId == "p1" }
        assertEquals("大理古城", s.name)
        assertEquals(place.coord, s.coord)
        assertTrue(s.verified && s.openTime == "08:00-18:00" && s.startMinutes != null)
    }

    @Test
    fun `页面过期或站已被删 都回「已过期」 不能报错也不能改`() {
        val old = store.agg.editVersion()
        val s = store.agg.stops.first()
        edit(EditOp.DeleteStop(s.id))
        val now = store.agg
        assertEquals(EditResult.Stale, edit(EditOp.AddDay, old))
        assertEquals(EditResult.Stale, edit(EditOp.Locate(s.id, null)))
        assertEquals(now, store.agg)
        assertEquals(EditResult.NotFound, runBlocking { web.edit("gone", old, EditOp.AddDay) })
    }

    @Test
    fun `删掉的站撤销后原样回来`() {
        val before = store.agg.stops.sortedBy { it.id }
        val s = store.agg.stops[1]
        edit(EditOp.DeleteStop(s.id))
        edit(EditOp.RestoreStop(s))
        assertEquals(before, store.agg.stops.sortedBy { it.id })
    }

    @Test
    fun `改出发日期要重查天气 日期填错或名称为空给出原因`() {
        edit(EditOp.SetStartDate("2027-05-01"))
        assertEquals("2027-05-01", store.agg.days.minBy { it.index }.date)
        assertEquals(listOf(id), redated)
        assertTrue(runCatching { edit(EditOp.SetStartDate("明天")) }.exceptionOrNull() is WebProblem)
        val s = store.agg.stops.first()
        assertTrue(runCatching { edit(EditOp.SaveStop(s.id, s.dayId, "  ", s.type, null, null, null, null)) }.exceptionOrNull() is WebProblem)
    }

    @Test
    fun `估算的里程要标出来 长路线抽稀后首尾不能丢`() {
        val leg = store.agg.legs.first()
        val pts = List(5000) { LatLng(25.0 + it * 1e-4, 100.0) }
        store.agg = store.agg.copy(legs = listOf(leg.copy(planned = RouteGeometry(RouteSource.StraightLine, pts, 55.0, 60.0), actual = null)))
        val l = view().legs.single()
        assertTrue(l.estimated)
        assertEquals(400, l.path.size)
        assertEquals(25.0, l.path.first()[1], 0.01)
        assertEquals(25.4999, l.path.last()[1], 0.01)
    }

    @Test
    fun `没填高德 Key 时说清楚 不能当成搜不到`() {
        val noKey = demoBackend(store, keyReady = false)
        assertTrue(runCatching { runBlocking { noKey.searchPlaces("a", null) } }.exceptionOrNull() is WebProblem)
        assertFalse(runBlocking { noKey.trip(id)!! }.canMeasure)
        assertNull(noKey.mapKey())
    }
}

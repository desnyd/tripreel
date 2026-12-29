package com.tripreel.core.data.mapper

import com.tripreel.core.data.entity.DayEntity
import com.tripreel.core.data.entity.LegEntity
import com.tripreel.core.data.entity.MediaEntity
import com.tripreel.core.data.entity.PackingEntity
import com.tripreel.core.data.entity.StopEntity
import com.tripreel.core.data.entity.TripEntity
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.MediaMatchMethod
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.PaceMode
import com.tripreel.core.model.PackingItem
import com.tripreel.core.model.Provenance
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import com.tripreel.core.model.TripMeta
import com.tripreel.core.model.WeatherInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * 领域 ↔ 实体映射（纯函数，JVM 可单测）。JSON 列统一走本对象，格式演进集中管理。
 */
object Mappers {
    internal val json = Json { ignoreUnknownKeys = true }

    // ---------- JSON 列编解码 ----------

    fun encodeStringList(items: List<String>): String {
        val arr = JsonArray(items.map { JsonPrimitive(it) })
        return arr.toString()
    }

    fun decodeStringList(raw: String): List<String> = runCatching {
        json.parseToJsonElement(raw).jsonArray.map { it.jsonPrimitive.content }
    }.getOrDefault(emptyList())

    fun encodePoints(points: List<LatLng>): String {
        val arr = JsonArray(points.map { JsonArray(listOf(JsonPrimitive(it.lat), JsonPrimitive(it.lng))) })
        return arr.toString()
    }

    fun decodePoints(raw: String): List<LatLng> = runCatching {
        json.parseToJsonElement(raw).jsonArray.map { el ->
            val pair = el.jsonArray
            LatLng(pair[0].jsonPrimitive.double, pair[1].jsonPrimitive.double)
        }
    }.getOrDefault(emptyList())

    // ---------- Trip ----------

    fun toEntity(t: Trip) = TripEntity(
        id = t.id,
        name = t.name,
        origin = t.origin,
        destination = t.destination,
        startDate = t.startDate,
        days = t.days,
        transportMode = t.transportMode.name,
        paceMode = t.paceMode.name,
        travelers = t.travelers,
        preferencesJson = encodeStringList(t.preferences),
        avoidListJson = encodeStringList(t.avoidList),
        createdAt = t.createdAt,
        updatedAt = t.updatedAt,
        revision = t.revision,
        metaJson = encodeMeta(t.meta),
    )

    /** 默认 meta 不落盘：旧行（NULL）与「刚建的默认行」读出来完全等价。 */
    fun encodeMeta(meta: TripMeta): String? =
        meta.takeIf { it != TripMeta() }?.let { json.encodeToString(TripMeta.serializer(), it) }

    /** 损坏/不认识的 JSON 回落默认值：meta 只是增强信息，不能因它让整个行程打不开。 */
    fun decodeMeta(raw: String?): TripMeta =
        raw?.let { runCatching { json.decodeFromString(TripMeta.serializer(), it) }.getOrNull() } ?: TripMeta()

    fun fromEntity(e: TripEntity) = Trip(
        id = e.id,
        name = e.name,
        origin = e.origin,
        destination = e.destination,
        startDate = e.startDate,
        days = e.days,
        transportMode = enumOrDefault(e.transportMode, TransportMode.Car),
        paceMode = enumOrDefault(e.paceMode, PaceMode.Normal),
        travelers = e.travelers,
        preferences = decodeStringList(e.preferencesJson),
        avoidList = decodeStringList(e.avoidListJson),
        createdAt = e.createdAt,
        updatedAt = e.updatedAt,
        revision = e.revision,
        meta = decodeMeta(e.metaJson),
    )

    // ---------- Day ----------

    fun toEntity(d: Day) = DayEntity(
        id = d.id,
        tripId = d.tripId,
        dayIndex = d.index,
        date = d.date,
        title = d.title,
        city = d.city,
        weatherJson = d.weather?.let { json.encodeToString(WeatherInfo.serializer(), it) },
    )

    fun fromEntity(e: DayEntity) = Day(
        id = e.id,
        tripId = e.tripId,
        index = e.dayIndex,
        date = e.date,
        title = e.title,
        city = e.city,
        weather = e.weatherJson?.let { runCatching { json.decodeFromString(WeatherInfo.serializer(), it) }.getOrNull() },
    )

    // ---------- Stop ----------

    fun toEntity(s: Stop, tripId: String) = StopEntity(
        id = s.id,
        tripId = tripId,
        dayId = s.dayId,
        orderIndex = s.order,
        name = s.name,
        type = s.type.name,
        lat = s.coord?.lat,
        lng = s.coord?.lng,
        amapPoiId = s.amapPoiId,
        verified = s.verified,
        startMinutes = s.startMinutes,
        endMinutes = s.endMinutes,
        intro = s.intro,
        ticketYuan = s.ticketYuan,
        ticketProvenanceJson = s.ticketProvenance?.let { json.encodeToString(Provenance.serializer(), it) },
        notes = s.notes,
        openTime = s.openTime,
        matchedName = s.matchedName,
    )

    fun fromEntity(e: StopEntity) = Stop(
        id = e.id,
        dayId = e.dayId,
        order = e.orderIndex,
        name = e.name,
        type = enumOrDefault(e.type, StayType.Other),
        coord = if (e.lat != null && e.lng != null) LatLng(e.lat, e.lng) else null,
        amapPoiId = e.amapPoiId,
        verified = e.verified,
        startMinutes = e.startMinutes,
        endMinutes = e.endMinutes,
        intro = e.intro,
        ticketYuan = e.ticketYuan,
        ticketProvenance = e.ticketProvenanceJson?.let { runCatching { json.decodeFromString(Provenance.serializer(), it) }.getOrNull() },
        notes = e.notes,
        openTime = e.openTime,
        matchedName = e.matchedName,
    )

    // ---------- Leg ----------

    fun toEntity(l: Leg, tripId: String) = LegEntity(
        id = l.id,
        tripId = tripId,
        fromStopId = l.fromStopId,
        toStopId = l.toStopId,
        mode = l.mode.name,
        plannedSource = l.planned?.source?.name,
        plannedPointsJson = l.planned?.let { encodePoints(it.points) },
        plannedKm = l.planned?.distanceKm,
        plannedMin = l.planned?.durationMin,
        plannedProvenanceJson = l.planned?.provenance?.let { json.encodeToString(Provenance.serializer(), it) },
        actualSource = l.actual?.source?.name,
        actualPointsJson = l.actual?.let { encodePoints(it.points) },
        actualKm = l.actual?.distanceKm,
        actualMin = l.actual?.durationMin,
        note = l.note,
    )

    fun fromEntity(e: LegEntity) = Leg(
        id = e.id,
        fromStopId = e.fromStopId,
        toStopId = e.toStopId,
        mode = enumOrDefault(e.mode, TransportMode.Other),
        planned = routeFrom(e.plannedSource, e.plannedPointsJson, e.plannedKm, e.plannedMin, e.plannedProvenanceJson),
        actual = routeFrom(e.actualSource, e.actualPointsJson, e.actualKm, e.actualMin, null),
        note = e.note,
    )

    private fun routeFrom(
        source: String?,
        pointsJson: String?,
        km: Double?,
        min: Double?,
        provJson: String?,
    ): RouteGeometry? {
        if (source == null) return null
        return RouteGeometry(
            source = enumOrDefault(source, RouteSource.StraightLine),
            points = pointsJson?.let(::decodePoints) ?: emptyList(),
            distanceKm = km,
            durationMin = min,
            provenance = provJson?.let { runCatching { json.decodeFromString(Provenance.serializer(), it) }.getOrNull() },
        )
    }

    // ---------- Media / Packing ----------

    fun toEntity(m: MediaRef, tripId: String) = MediaEntity(
        id = m.id,
        tripId = tripId,
        uri = m.uri,
        kind = m.kind.name,
        stopId = m.stopId,
        takenAt = m.takenAt,
        exifLat = m.exifCoord?.lat,
        exifLng = m.exifCoord?.lng,
        matchMethod = m.matchMethod.name,
        durationMs = m.durationMs,
        aiCaption = m.aiCaption,
    )

    fun fromEntity(e: MediaEntity) = MediaRef(
        id = e.id,
        uri = e.uri,
        kind = enumOrDefault(e.kind, MediaKind.Photo),
        stopId = e.stopId,
        takenAt = e.takenAt,
        exifCoord = if (e.exifLat != null && e.exifLng != null) LatLng(e.exifLat, e.exifLng) else null,
        matchMethod = enumOrDefault(e.matchMethod, MediaMatchMethod.Manual),
        durationMs = e.durationMs,
        aiCaption = e.aiCaption,
    )

    fun toEntity(p: PackingItem) = PackingEntity(p.id, p.tripId, p.group, p.name, p.checked)

    fun fromEntity(e: PackingEntity) = PackingItem(e.id, e.tripId, e.group, e.name, e.checked)

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default
}

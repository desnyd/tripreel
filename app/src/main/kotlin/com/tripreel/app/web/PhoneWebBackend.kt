package com.tripreel.app.web

import com.tripreel.app.ui.checkup.CheckupScore
import com.tripreel.app.ui.nearby.stayTypeOf
import com.tripreel.core.ai.SpotGuide
import com.tripreel.core.web.GuideView
import kotlin.coroutines.cancellation.CancellationException
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.CoordTransform
import com.tripreel.core.data.pipeline.TripChangedException
import com.tripreel.core.data.pipeline.TripEditor
import com.tripreel.core.data.pipeline.editVersion
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.domain.checkup.RoadbookNumbers
import com.tripreel.core.domain.leg.StopLayout
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import com.tripreel.core.model.WeatherInfo
import com.tripreel.core.model.newId
import com.tripreel.core.web.DayView
import com.tripreel.core.web.EditOp
import com.tripreel.core.web.EditResult
import com.tripreel.core.web.LegView
import com.tripreel.core.web.MapKey
import com.tripreel.core.web.Place
import com.tripreel.core.web.StopView
import com.tripreel.core.web.TripView
import com.tripreel.core.web.WebBackend
import com.tripreel.core.web.WebProblem
import java.io.IOException
import java.time.LocalDate

/** 网页的数据来自手机里的行程库；改动和 App 编辑器走同一个 [TripEditor]。 */
class PhoneWebBackend(
    private val store: TripStore,
    private val listTrips: suspend () -> List<Trip>,
    private val editor: (tripId: String) -> TripEditor,
    private val amap: AMapClient,
    private val amapReady: () -> Boolean,
    private val readMapKey: () -> MapKey?,
    /** 换了日期，旧天气不作数，要重查。 */
    private val onDateChanged: (tripId: String) -> Unit,
    private val spotGuide: suspend (Stop, String?, Boolean) -> SpotGuide? = { _, _, _ -> null },
) : WebBackend {

    override suspend fun guide(id: String, stopId: String, generate: Boolean): GuideView? {
        val agg = store.loadAggregate(id) ?: return null
        val stop = agg.stops.firstOrNull { it.id == stopId } ?: return null
        val g = try {
            spotGuide(stop, agg.cityOf(stop), generate)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw WebProblem("攻略没生成出来：${e.message?.take(80)}")
        }
        if (g == null && generate) throw WebProblem("手机上还没配 AI Key")
        return g?.let { GuideView(it.known, it.intro, it.highlights, it.route, it.duration, it.bestTime, it.tips) }
    }

    override suspend fun trips(): List<Trip> = listTrips()

    override suspend fun trip(id: String): TripView? = store.loadAggregate(id)?.toView(amapReady())

    override fun mapKey(): MapKey? = readMapKey()

    override suspend fun searchPlaces(query: String, city: String?): List<Place> {
        if (!amapReady()) throw WebProblem("手机上还没填高德 Web 服务 Key，搜不了地点")
        val found = try {
            amap.searchPlace(query, city, limit = 8)
        } catch (e: IOException) {
            throw WebProblem("手机连不上高德，稍后再试")
        }
        return found.map { Place(it.id, it.name, it.address?.takeIf(String::isNotBlank) ?: it.adName.orEmpty(), it.location, stayTypeOf(it.type), it.openTime) }
    }

    override suspend fun edit(id: String, version: String, op: EditOp): EditResult {
        val cur = store.loadAggregate(id) ?: return EditResult.NotFound
        val editor = editor(id)
        // 版本由 editor 在锁里核对：对得上就说明 cur 仍是最新内容，可以拿它来拼要保存的站
        fun stop(stopId: String) = cur.stops.firstOrNull { it.id == stopId } ?: throw TripChangedException()
        try {
            when (op) {
                is EditOp.Reorder -> editor.reorder(
                    op.days.flatMap { d -> listOf(StopLayout.Item.DayHeader(d.dayId)) + d.stopIds.map { StopLayout.Item.StopRef(it) } }, version,
                )
                is EditOp.SaveStop -> editor.saveStop(
                    stop(op.stopId).copy(
                        name = named(op.name), type = op.type, startMinutes = op.startMinutes, endMinutes = op.endMinutes,
                        ticketYuan = op.ticketYuan, notes = op.notes?.trim()?.ifEmpty { null },
                    ),
                    op.dayId, version,
                )
                is EditOp.Locate -> stop(op.stopId).let { s -> editor.saveStop(op.place?.let { s.locatedAt(it) } ?: s.copy(verified = true), s.dayId, version) }
                is EditOp.AddStop -> editor.addStop(op.dayId, version) { order, auto ->
                    val s = Stop(newId("$id-s"), op.dayId, order, named(op.name), op.type, startMinutes = op.startMinutes ?: auto)
                    op.place?.let { s.locatedAt(it) } ?: s
                }
                is EditOp.DeleteStop -> editor.deleteStop(op.stopId, version)
                is EditOp.RestoreStop -> editor.restoreStop(op.stop)
                is EditOp.SetMode -> editor.setMode(op.legId, op.mode, version)
                EditOp.AddDay -> editor.addDay(version)
                is EditOp.DeleteDay -> editor.deleteDay(op.dayId, version)
                is EditOp.SetStartDate -> {
                    val date = runCatching { LocalDate.parse(op.date) }.getOrNull() ?: throw WebProblem("日期格式不对")
                    editor.setStartDate(date, version)
                    onDateChanged(id)
                }
                EditOp.Measure -> editor.exclusive { editor.measureQuietly(cur.legs.count { it.planned == null }) }
            }
        } catch (e: TripChangedException) {
            return EditResult.Stale
        }
        return EditResult.Done
    }

    private fun named(name: String) = name.trim().ifEmpty { throw WebProblem("名称不能为空") }

    private fun Stop.locatedAt(p: Place) = copy(
        name = p.name.ifBlank { name }, coord = p.coord, amapPoiId = p.id, verified = true, matchedName = p.name,
        openTime = p.openTime, // 换了地点，旧地点的营业时间不能留着
    )
}

internal fun TripAggregate.toView(canMeasure: Boolean): TripView {
    val byId = stops.associateBy { it.id }
    return TripView(
        version = editVersion(),
        name = trip.name,
        route = trip.meta.routeLabel(trip.origin, trip.destination),
        startDate = trip.startDate,
        city = trip.destination,
        days = days.sortedBy { it.index }.map { d ->
            val ds = stops.filter { it.dayId == d.id }.sortedBy { it.order }
            DayView(d.id, d.index, d.date, d.title, d.city, d.weather?.label(), ds.map { StopView(it, it.suspect, it.coord?.lngLat()) })
        },
        legs = legs.map { l ->
            val route = l.actual ?: l.planned
            val km = route?.distanceKm
            val min = route?.durationMin
            LegView(
                l.id, l.fromStopId, l.toStopId, l.mode,
                text = when {
                    km != null && min != null -> RoadbookNumbers.kmDuration(km, min)
                    km != null -> RoadbookNumbers.km(km)
                    else -> null
                },
                estimated = route?.source == RouteSource.StraightLine,
                measurable = byId[l.fromStopId]?.coord != null && byId[l.toStopId]?.coord != null,
                path = route?.points.orEmpty().thin(MAX_PATH_POINTS).map { it.lngLat() },
            )
        },
        findings = CheckupScore.run(this),
        modes = TransportMode.entries.associateWith { it.label },
        canMeasure = canMeasure,
    )
}

private fun WeatherInfo.label() =
    "$text ${lowC?.let { "$it~" } ?: ""}${highC?.let { "$it℃" } ?: ""}".trim() + if (isClimateReference) "（气候参考）" else ""

private fun LatLng.lngLat(): List<Double> = CoordTransform.wgs84ToGcj02(this).let { listOf(it.lng, it.lat) }

/** 屏幕上画线用不着几千个点。首尾必须留着，否则线会和站点脱开。 */
private fun List<LatLng>.thin(max: Int): List<LatLng> {
    if (size <= max) return this
    val step = (size - 1).toDouble() / (max - 1)
    return List(max) { this[Math.round(it * step).toInt()] }
}

private const val MAX_PATH_POINTS = 400

package com.tripreel.core.data.pipeline

import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.domain.leg.LegSync
import com.tripreel.core.domain.leg.StopLayout
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.newId
import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 对方手里的行程已经过期：照着旧内容改会盖掉别处刚做的修改。 */
class TripChangedException : Exception("行程刚在别处改过")

/**
 * 用户能改的那部分内容的指纹。不能用 trip.revision：定向写不会让它增加。
 * 路线核对、天气回填和推算出来的抵达时间不算修改，否则后台一回填，网页上的编辑就全被当成冲突。
 */
fun TripAggregate.editVersion(): String {
    val content = listOf(
        trip.name, trip.startDate,
        days.sortedBy { it.index }.map { Triple(it.id, it.index, it.date) },
        stops.sortedBy { it.id }.map { if (LegSync.isArrival(it) || LegSync.isDeparture(it)) it.copy(startMinutes = null) else it },
        legs.map { it.id to it.mode }.sortedBy { it.first },
    ).toString()
    return MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
}

/**
 * 改站点、路段和天数的唯一入口，App 编辑器和网页共用。每个行程只能有一个实例，锁才管用。
 *
 * 动作都走 [exclusive] 排队，并先停掉正在跑的路线核对——
 * 否则核对结果可能把已被重排掉的路段写回来，或盖掉刚写入的实拍轨迹。
 *
 * expected：调用方看到的 [editVersion]，对不上就抛 [TripChangedException]；null = 不检查。
 */
class TripEditor(
    private val tripId: String,
    private val store: TripStore,
    /** 不跟页面走：离开编辑器或关掉网页，路线照样核对完。 */
    private val scope: CoroutineScope,
    private val canMeasure: () -> Boolean,
    private val measureTrip: suspend () -> Unit,
    /** 查城市坐标；给了它，每次改动后都保证行程从出发地出发、最后一天到达终点。 */
    private val cityCoord: (suspend (String) -> LatLng?)? = null,
) {
    class Edit(val upserts: List<Stop> = emptyList(), val deleteIds: Set<String> = emptySet())

    private val lock = Mutex()
    @Volatile private var measureJob: Job? = null

    suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock {
        val interrupted = measureJob?.isActive == true
        measureJob?.cancelAndJoin()
        measureJob = null
        try {
            block()
        } finally {
            // 这次动作没有另起核对（比如加一天、版本对不上），就把被打断的接着跑完
            if (interrupted && measureJob == null) measureQuietly(1)
        }
    }

    private suspend fun current(expected: String?): TripAggregate? {
        val cur = store.loadAggregate(tripId) ?: return null
        if (expected != null && cur.editVersion() != expected) throw TripChangedException()
        return cur
    }

    /**
     * 站点变更的唯一落库口：按变更后的站序用 LegSync 重算路段，站与路段同一事务写，然后自动核对新路段。
     * [change] 拿到的是库里最新的行程；返回 null 表示不用改。
     * @return 待核对的路段数；没改返回 null
     */
    suspend fun edit(expected: String? = null, change: (TripAggregate) -> Edit?): Int? = exclusive {
        val cur = current(expected) ?: return@exclusive null
        val e = change(cur)
        val legs = if (e == null) cur.legs else {
            val byId = cur.stops.associateBy { it.id } - e.deleteIds + e.upserts.associateBy { it.id }
            val old = cur.stops.associateBy { it.id }
            val relocated = e.upserts.filter { s -> old[s.id]?.let { it.coord != s.coord } == true }.map { it.id }.toSet()
            LegSync.resync(cur.days, byId.values.toList(), LegSync.relocated(cur.legs, relocated))
                .also { store.editStops(tripId, e.upserts, e.deleteIds.toList(), it) }
        }
        val pending = legs.count { it.planned == null }
        measureQuietly(pending)
        if (e == null) null else pending + endpoints()
    }

    /** 补齐出发和到达两站；打开行程时也要调一次。 */
    suspend fun ensureEndpoints() {
        exclusive { endpoints() }
    }

    /** 只能在 [exclusive] 里调。@return 新增的待核对路段数 */
    private suspend fun endpoints(): Int {
        val lookup = cityCoord ?: return 0
        val cur = store.loadAggregate(tripId) ?: return 0
        suspend fun coordOf(city: String?, have: Boolean) = if (have || city.isNullOrBlank()) null else softly { lookup(city) }
        val origin = coordOf(cur.trip.origin, cur.stops.any(LegSync::isDeparture))
        val dest = coordOf(cur.trip.destination, cur.stops.any(LegSync::isArrival))
        val stops = LegSync.withEndpoints(cur.trip, cur.days, cur.stops, origin, dest)
        val old = cur.stops.associateBy { it.id }
        val upserts = stops.filter { it != old[it.id] }
        val deletes = old.keys - stops.map { it.id }.toSet()
        if (upserts.isEmpty() && deletes.isEmpty()) return 0
        val legs = LegSync.resync(cur.days, stops, cur.legs)
        store.editStops(tripId, upserts, deletes.toList(), legs)
        val pending = legs.count { it.planned == null }
        measureQuietly(pending)
        return 0
    }

    /** 失败不打扰：路段仍显示「还没核对路线」，可以手动再来。只能在 [exclusive] 里调。 */
    fun measureQuietly(pending: Int) {
        if (pending <= 0 || !canMeasure()) return
        measureJob = scope.launch { softly { measureTrip() } }
    }

    /** 换成调用方自己的核对任务（要报进度时用）。 */
    suspend fun measureWith(start: () -> Job) = exclusive { measureJob = start() }

    suspend fun awaitMeasured() { measureJob?.join() }

    class Reordered(val crossDay: Boolean, val pending: Int)

    /** 没有变化返回 null。 */
    suspend fun reorder(layout: List<StopLayout.Item>, expected: String? = null): Reordered? {
        var crossDay = false
        val pending = edit(expected) { cur ->
            val changed = StopLayout.assign(layout, cur.stops)
            val oldDay = cur.stops.associate { it.id to it.dayId }
            crossDay = changed.any { oldDay[it.id] != it.dayId }
            changed.takeIf { it.isNotEmpty() }?.let { Edit(upserts = it) }
        } ?: return null
        return Reordered(crossDay, pending)
    }

    suspend fun deleteStop(stopId: String, expected: String? = null) = edit(expected) { Edit(deleteIds = setOf(stopId)) }

    suspend fun restoreStop(stop: Stop) = edit { cur -> if (cur.days.any { it.id == stop.dayId }) Edit(upserts = listOf(stop)) else null }

    /** 保存编辑。换到别的天时挪到那天末尾；其余情况顺序以库里为准。@return 挪到了第几天，没挪返回 null */
    suspend fun saveStop(edited: Stop, toDayId: String, expected: String? = null): Int? {
        var movedTo: Int? = null
        edit(expected) { cur ->
            val now = cur.stops.firstOrNull { it.id == edited.id } ?: return@edit null
            val moved = toDayId != now.dayId
            if (moved && cur.days.none { it.id == toDayId }) return@edit null
            if (moved) movedTo = cur.days.firstOrNull { it.id == toDayId }?.index
            val stop = edited.copy(dayId = toDayId, order = now.order)
            Edit(upserts = if (moved) LegSync.appendToDay(cur.stops.filter { it.dayId == toDayId }, stop) else listOf(stop))
        }
        return movedTo
    }

    /** 加到某天末尾；没填到达时间就接着上一站往后推。 */
    suspend fun addStop(dayId: String, expected: String? = null, make: (order: Int, autoStart: Int) -> Stop) = edit(expected) { cur ->
        if (cur.days.none { it.id == dayId }) return@edit null
        val ds = cur.stops.filter { it.dayId == dayId }
        val last = ds.filterNot { it.type == StayType.Hotel || LegSync.isArrival(it) }.maxByOrNull { it.order }
        val auto = last?.let { it.endMinutes ?: ((it.startMinutes ?: (9 * 60)) + 90) } ?: (9 * 60)
        Edit(upserts = LegSync.appendToDay(ds, make(0, auto)))
    }

    /** 换交通方式：旧的规划路线作废重算；实拍轨迹是真实走过的路，保留。 */
    suspend fun setMode(legId: String, mode: TransportMode, expected: String? = null) = exclusive {
        val cur = current(expected)?.legs?.firstOrNull { it.id == legId } ?: return@exclusive
        if (cur.mode == mode) return@exclusive
        store.upsertLeg(tripId, cur.copy(mode = mode, planned = null, note = "方式已改，待核对"))
        measureQuietly(1)
    }

    suspend fun addDay(expected: String? = null): Day? = exclusive {
        val cur = current(expected) ?: return@exclusive null
        val last = cur.days.maxByOrNull { it.index }
        val idx = (last?.index ?: 0) + 1
        val date = last?.date?.let { runCatching { LocalDate.parse(it).plusDays(1).toString() }.getOrNull() }
        Day(id = newId("$tripId-d"), tripId = tripId, index = idx, date = date, city = last?.city)
            .also { store.appendDay(cur.trip.copy(days = idx), it); endpoints() }
    }

    /** 删掉整一天（连同当天地点），后面的天和日期往前接。至少留一天。@return 删没删 */
    suspend fun deleteDay(dayId: String, expected: String? = null): Boolean = exclusive {
        val cur = current(expected) ?: return@exclusive false
        if (cur.days.size <= 1 || cur.days.none { it.id == dayId }) return@exclusive false
        val start = cur.trip.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val days = cur.days.filter { it.id != dayId }.sortedBy { it.index }.mapIndexed { i, d ->
            val date = start?.plusDays(i.toLong())?.toString() ?: d.date
            d.copy(index = i + 1, date = date, weather = d.weather.takeIf { date == d.date })
        }
        val stops = cur.stops.filter { it.dayId != dayId }
        val legs = LegSync.resync(days, stops, cur.legs)
        store.saveAggregate(cur.copy(trip = cur.trip.copy(days = days.size), days = days, stops = stops, legs = legs))
        measureQuietly(legs.count { it.planned == null })
        endpoints()
        true
    }

    suspend fun setDayTimes(start: Int, end: Int?) = exclusive {
        val cur = current(null) ?: return@exclusive
        store.updateTripMeta(tripId, cur.trip.meta.copy(dayStart = start, dayEnd = end))
    }

    suspend fun setStartDate(start: LocalDate, expected: String? = null) = exclusive {
        val cur = current(expected) ?: return@exclusive
        store.setStartDate(
            cur.trip.copy(startDate = start.toString()),
            cur.days.map { d ->
                val date = start.plusDays((d.index - 1).toLong()).toString()
                d.copy(date = date, weather = d.weather.takeIf { date == d.date }) // 换了日子，旧天气就不作数了
            },
        )
        measureQuietly(cur.legs.count { it.planned == null })
    }
}

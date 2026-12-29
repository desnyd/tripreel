package com.tripreel.core.data.repo

import com.tripreel.core.domain.leg.LegSync
import com.tripreel.core.data.dao.BookingDao
import com.tripreel.core.data.dao.CityPinDao
import com.tripreel.core.data.dao.ExpenseDao
import com.tripreel.core.data.dao.MediaDao
import com.tripreel.core.data.dao.PackingDao
import com.tripreel.core.data.dao.PaymentDao
import com.tripreel.core.data.dao.TripDao
import com.tripreel.core.data.dao.TripWithChildren
import com.tripreel.core.data.entity.BookingEntity
import com.tripreel.core.data.entity.CityPinEntity
import com.tripreel.core.data.entity.ExpenseEntity
import com.tripreel.core.data.entity.PaymentEntity
import com.tripreel.core.data.entity.TripSettingsEntity
import com.tripreel.core.data.mapper.Mappers
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.PackingItem
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import com.tripreel.core.model.TripMeta
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 行程聚合：Trip + Days + Stops + Legs 一起进出（v1 简单粗暴，性能足够）。 */
data class TripAggregate(
    val trip: Trip,
    val days: List<Day>,
    val stops: List<Stop>,
    val legs: List<Leg>,
) {
    /** 这个地点所在的城市：当天写了城市用当天的，否则用目的地。 */
    fun cityOf(stop: Stop): String? = days.firstOrNull { it.id == stop.dayId }?.city ?: trip.destination
}

enum class BookingKind(val label: String) { Hotel("住宿"), Transport("车票机票"), Ticket("门票"), Other("其他") }

/** 一张订单/预约。date、endDate 为 yyyy-MM-dd，空串 = 没填；endDate 是退房日。 */
@kotlinx.serialization.Serializable
data class Booking(
    val id: String,
    val tripId: String,
    val kind: BookingKind,
    val title: String,
    val date: String = "",
    val endDate: String = "",
    val startMinutes: Int? = null,
    val code: String = "",
    val note: String = "",
    val images: List<String> = emptyList(),
) {
    /** 这天用不用得上：当天，或住宿期间（含退房日）。 */
    fun isFor(day: String): Boolean = date == day || (date.isNotEmpty() && endDate.isNotEmpty() && day in date..endDate)
}

/** 足迹屏：城市坐标缓存读写窄接口。 */
data class CityPin(
    val name: String,
    val province: String,
    val city: String,
    val lat: Double,
    val lng: Double,
)

interface CityPinStore {
    fun watchPins(): Flow<List<CityPin>>
    suspend fun allPins(): List<CityPin>
    suspend fun upsertPin(pin: CityPin)
}

/** 支出台账：一笔开销（金额「分」整数；payer/stopId 空串=未记）。v5：分摊方式+外币。 */
@kotlinx.serialization.Serializable
data class Expense(
    val id: String,
    val tripId: String,
    val category: String,
    val amountCents: Long,
    val payer: String,
    val note: String,
    val date: String,
    val stopId: String,
    val splitMode: String = "EQUAL",
    val participantNames: String = "",
    val sharesText: String = "",
    val currency: String = "CNY",
    val rateToCny: Double = 1.0,
) {
    /** 折人民币分（外币按录入时汇率；CNY 即原值）。 */
    val cnyCents: Long get() = if (currency == "CNY") amountCents else (amountCents * rateToCny).toLong()
}

/** 结算记录：fromName 已给 toName 转了 amountCents（把 AA 净额往下冲）。 */
@kotlinx.serialization.Serializable
data class Payment(
    val id: String,
    val tripId: String,
    val fromName: String,
    val toName: String,
    val amountCents: Long,
    val date: String,
    val note: String,
)

/** 行程的用户设置：同行人名单（原文）、预算、影片微调（格式由影片页定义，这里只存取）。 */
@kotlinx.serialization.Serializable
data class TripSettings(
    val companions: String = "我",
    val budgetCents: Long = 0,
    val filmExclude: String = "",
    val filmOrder: String = "",
)

interface ExpenseStore {
    fun watchExpenses(tripId: String): Flow<List<Expense>>
    suspend fun addExpense(expense: Expense)
    suspend fun updateExpense(expense: Expense)
    suspend fun deleteExpense(id: String)
    suspend fun replaceExpenses(tripId: String, expenses: List<Expense>)
    fun watchPayments(tripId: String): Flow<List<Payment>>
    suspend fun addPayment(payment: Payment)
    suspend fun deletePayment(id: String)
    suspend fun replacePayments(tripId: String, payments: List<Payment>)
}

/**
 * 本地优先仓库（ADR-0001）。无网络依赖；网络同步在 v2 以接口扩展。
 */
class TripRepository(
    private val tripDao: TripDao,
    private val mediaDao: MediaDao,
    private val packingDao: PackingDao,
    private val cityPinDao: CityPinDao,
    private val expenseDao: ExpenseDao,
    private val paymentDao: PaymentDao,
    private val bookingDao: BookingDao,
) : TripStore, CityPinStore, ExpenseStore {
    fun watchTrips(): Flow<List<Trip>> = tripDao.watchTrips().map { list -> list.map(Mappers::fromEntity) }

    suspend fun trip(id: String): Trip? = tripDao.trip(id)?.let(Mappers::fromEntity)

    override suspend fun loadAggregate(tripId: String): TripAggregate? = tripDao.full(tripId)?.toAggregate()

    /** 持续观察一个行程：任何写入（编辑、实测回填、天气回填）都会推来最新聚合，页面不必自己记得重载。 */
    fun watchAggregate(tripId: String): Flow<TripAggregate?> = tripDao.watchFull(tripId).map { it?.toAggregate() }

    private fun TripWithChildren.toAggregate(): TripAggregate {
        val legs = legs.map(Mappers::fromEntity)
        val days = days.sortedBy { it.dayIndex }.map(Mappers::fromEntity)
        val trip = Mappers.fromEntity(trip)
        return TripAggregate(
            trip = trip,
            days = days,
            stops = LegSync.timedArrivals(stops.sortedBy { it.orderIndex }.map(Mappers::fromEntity), legs, days, trip.meta.dayStart),
            legs = legs,
        )
    }

    /** 聚合保存：整体替换子表 + revision 自增（调用方给出未自增的 trip）。 */
    override suspend fun saveAggregate(agg: TripAggregate): Long {
        val newRevision = agg.trip.revision + 1
        val bumped = agg.trip.copy(revision = newRevision, updatedAt = System.currentTimeMillis())
        tripDao.saveTrip(
            trip = Mappers.toEntity(bumped),
            days = agg.days.map(Mappers::toEntity),
            stops = agg.stops.map { Mappers.toEntity(it, agg.trip.id) },
            legs = agg.legs.map { Mappers.toEntity(it, agg.trip.id) },
        )
        return newRevision
    }

    /** 单段更新：路线实测后回填一条 Leg（改一处重测一段）。 */
    override suspend fun upsertLeg(tripId: String, leg: Leg) = tripDao.upsertLeg(Mappers.toEntity(leg, tripId))

    /** P1-2 定向写：编辑/新增单站 O(1)，不重插全行程。 */
    suspend fun updateStop(tripId: String, stop: Stop) = tripDao.updateStops(listOf(Mappers.toEntity(stop, tripId)))

    suspend fun upsertStop(tripId: String, stop: Stop) = tripDao.upsertStop(Mappers.toEntity(stop, tripId))

    /**
     * 站点编辑的原子写：改增 [upserts]、删 [deleteIds]，路段换成与新站序一致的 [legs]
     * （调用方用 LegSync 算好）。一个事务，读者不会看到「站变了路段没跟上」的半成品。
     */
    override suspend fun editStops(tripId: String, upserts: List<Stop>, deleteIds: List<String>, legs: List<Leg>) =
        tripDao.editStops(
            tripId,
            upserts.map { Mappers.toEntity(it, tripId) },
            deleteIds,
            legs.map { Mappers.toEntity(it, tripId) },
        )

    /** 定向写 trip 一行（名称/meta 等），不碰子表。 */
    suspend fun updateTrip(trip: Trip) = tripDao.upsertTrip(Mappers.toEntity(trip))

    /** 只写天气一列：回填用的是请求前的 Day 快照，整行写会把期间改的日期/标题盖回去。 */
    override suspend fun updateDayWeather(tripId: String, days: List<Day>) =
        tripDao.setDaysWeather(days.associate { it.id to Mappers.toEntity(it).weatherJson })

    override suspend fun updateTripMeta(tripId: String, meta: TripMeta) =
        tripDao.setTripMeta(tripId, Mappers.encodeMeta(meta))

    /** P1-2 定向写：设出发日期=trip 一行 + days 若干行，不碰 stops/legs。 */
    override suspend fun setStartDate(trip: Trip, days: List<Day>) =
        tripDao.updateTripAndDays(Mappers.toEntity(trip), days.map(Mappers::toEntity))

    /** P1-2 定向写：＋一天=trip 计数一行 + 新 day 一行。 */
    override suspend fun appendDay(trip: Trip, day: Day) = tripDao.appendDay(Mappers.toEntity(trip), Mappers.toEntity(day))

    /** 全部子表由外键级联清理（v8）。 */
    suspend fun deleteTrip(tripId: String) = tripDao.deleteTrip(tripId)

    // ---------- 行程设置（同行人/预算/影片微调） ----------

    fun watchSettings(tripId: String): Flow<TripSettings> = tripDao.watchSettings(tripId).map { e ->
        e?.let { TripSettings(it.companions, it.budgetCents, it.filmExclude, it.filmOrder) } ?: TripSettings()
    }

    /** 读改写排队执行：连续输入时后写的一定覆盖先写的，也不会冲掉别的设置项。 */
    suspend fun updateSettings(tripId: String, change: (TripSettings) -> TripSettings) =
        settingsLock.withLock { saveSettings(tripId, change(watchSettings(tripId).first())) }

    private val settingsLock = Mutex()

    suspend fun saveSettings(tripId: String, s: TripSettings) =
        tripDao.upsertSettings(TripSettingsEntity(tripId, s.companions, s.budgetCents, s.filmExclude, s.filmOrder))

    // ---------- Media ----------

    fun watchMedia(tripId: String): Flow<List<MediaRef>> =
        mediaDao.watchMedia(tripId).map { list -> list.map(Mappers::fromEntity) }

    fun watchUnassigned(tripId: String): Flow<List<MediaRef>> =
        mediaDao.watchUnassigned(tripId).map { list -> list.map(Mappers::fromEntity) }

    /** 一次性读取全部媒体（年度总结合成聚合用）。 */
    suspend fun mediaOnce(tripId: String): List<MediaRef> =
        mediaDao.mediaOnce(tripId).map(Mappers::fromEntity)

    /** 按 uri 在本行程内去重（重复选择同一张照片不产生新行；别的行程用过这张照片不影响）。 */
    suspend fun importMedia(tripId: String, media: List<MediaRef>) {
        if (media.isEmpty()) return
        val existing = mediaDao.urisOf(tripId).toSet()
        val fresh = media.filterNot { it.uri in existing }
        if (fresh.isNotEmpty()) mediaDao.insertAll(fresh.map { Mappers.toEntity(it, tripId) })
    }

    suspend fun assignMedia(tripId: String, media: MediaRef, stopId: String?, method: com.tripreel.core.model.MediaMatchMethod) {
        mediaDao.update(Mappers.toEntity(media.copy(stopId = stopId, matchMethod = method), tripId))
    }

    suspend fun updateMediaCaption(tripId: String, media: MediaRef, caption: String?) {
        mediaDao.update(Mappers.toEntity(media.copy(aiCaption = caption), tripId))
    }

    // ---------- Packing ----------

    fun watchPacking(tripId: String): Flow<List<PackingItem>> =
        packingDao.watchItems(tripId).map { list -> list.map(Mappers::fromEntity) }

    suspend fun replacePacking(tripId: String, items: List<PackingItem>) =
        packingDao.replace(tripId, items.map(Mappers::toEntity))

    suspend fun setPackingChecked(id: String, checked: Boolean) = packingDao.setChecked(id, checked)

    // ---------- 订单证件 ----------

    fun watchBookings(tripId: String): Flow<List<Booking>> = bookingDao.watchForTrip(tripId).map { list ->
        list.map { e ->
            Booking(
                e.id, e.tripId, BookingKind.entries.firstOrNull { it.name == e.kind } ?: BookingKind.Other, e.title,
                e.date, e.endDate, e.startMinutes, e.code, e.note, e.images.split('|').filter { it.isNotEmpty() },
            )
        }
    }

    suspend fun saveBookings(bookings: List<Booking>) = bookingDao.upsert(
        bookings.map { BookingEntity(it.id, it.tripId, it.kind.name, it.title, it.date, it.endDate, it.startMinutes, it.code, it.note, it.images.joinToString("|")) },
    )

    suspend fun deleteBooking(id: String) = bookingDao.delete(id)

    /** 所有行程还在用的订单图片文件名。 */
    suspend fun bookingImages(): Set<String> = bookingDao.allImages().flatMap { it.split('|') }.toSet()

    // ---------- City pins（足迹） ----------

    override fun watchPins(): Flow<List<CityPin>> =
        cityPinDao.watchAll().map { list -> list.map { CityPin(it.name, it.province, it.city, it.lat, it.lng) } }

    override suspend fun allPins(): List<CityPin> =
        cityPinDao.all().map { CityPin(it.name, it.province, it.city, it.lat, it.lng) }

    override suspend fun upsertPin(pin: CityPin) = cityPinDao.upsert(
        CityPinEntity(pin.name, pin.province, pin.city, pin.lat, pin.lng, System.currentTimeMillis()),
    )

    // ---------- Expenses（支出台账） ----------

    override fun watchExpenses(tripId: String): Flow<List<Expense>> =
        expenseDao.watchForTrip(tripId).map { list -> list.map { it.toModel() } }

    override suspend fun addExpense(expense: Expense) = expenseDao.insert(expense.toEntity())

    override suspend fun updateExpense(expense: Expense) = expenseDao.update(
        expense.id, expense.category, expense.amountCents, expense.payer, expense.note, expense.date, expense.stopId,
        expense.splitMode, expense.participantNames, expense.sharesText, expense.currency, expense.rateToCny,
    )

    override suspend fun deleteExpense(id: String) = expenseDao.delete(id)

    override suspend fun replaceExpenses(tripId: String, expenses: List<Expense>) =
        expenseDao.replace(tripId, expenses.map { it.toEntity() })

    // ---------- Payments（结算记录） ----------

    override fun watchPayments(tripId: String): Flow<List<Payment>> =
        paymentDao.watchForTrip(tripId).map { list ->
            list.map { Payment(it.id, it.tripId, it.fromName, it.toName, it.amountCents, it.date, it.note) }
        }

    override suspend fun addPayment(payment: Payment) = paymentDao.insert(
        PaymentEntity(payment.id, payment.tripId, payment.fromName, payment.toName, payment.amountCents, payment.date, payment.note, System.currentTimeMillis()),
    )

    override suspend fun deletePayment(id: String) = paymentDao.delete(id)

    override suspend fun replacePayments(tripId: String, payments: List<Payment>) {
        paymentDao.replace(
            tripId,
            payments.map { PaymentEntity(it.id, it.tripId, it.fromName, it.toName, it.amountCents, it.date, it.note, System.currentTimeMillis()) },
        )
    }
}

private fun ExpenseEntity.toModel(): Expense =
    Expense(id, tripId, category, amountCents, payer, note, date, stopId, splitMode, participantNames, sharesText, currency, rateToCny)

private fun Expense.toEntity(): ExpenseEntity =
    ExpenseEntity(id, tripId, category, amountCents, payer, note, date, stopId, System.currentTimeMillis(), splitMode, participantNames, sharesText, currency, rateToCny)

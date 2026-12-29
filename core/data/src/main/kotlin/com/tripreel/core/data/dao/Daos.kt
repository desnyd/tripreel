package com.tripreel.core.data.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import com.tripreel.core.data.entity.BookingEntity
import com.tripreel.core.data.entity.CityPinEntity
import com.tripreel.core.data.entity.DayEntity
import com.tripreel.core.data.entity.ExpenseEntity
import com.tripreel.core.data.entity.LegEntity
import com.tripreel.core.data.entity.MediaEntity
import com.tripreel.core.data.entity.PackingEntity
import com.tripreel.core.data.entity.PaymentEntity
import com.tripreel.core.data.entity.StopEntity
import com.tripreel.core.data.entity.TripEntity
import com.tripreel.core.data.entity.TripSettingsEntity
import kotlinx.coroutines.flow.Flow

/** 行程聚合的一次性快照（关联表不保证顺序，由仓库排序）。 */
data class TripWithChildren(
    @Embedded val trip: TripEntity,
    @Relation(parentColumn = "id", entityColumn = "tripId") val days: List<DayEntity>,
    @Relation(parentColumn = "id", entityColumn = "tripId") val stops: List<StopEntity>,
    @Relation(parentColumn = "id", entityColumn = "tripId") val legs: List<LegEntity>,
)

@Dao
interface TripDao {
    @Query("SELECT * FROM trips ORDER BY updatedAt DESC")
    fun watchTrips(): Flow<List<TripEntity>>

    @Query("SELECT * FROM trips WHERE id = :id")
    suspend fun trip(id: String): TripEntity?

    /** 必须是 @Upsert：REPLACE 会先删父行，外键级联会把整个行程的子表一起清空。 */
    @Upsert
    suspend fun upsertTrip(trip: TripEntity)

    /** 行程与日/站/段在同一事务里读，任何一张表变了都会重发：不会读到「站变了路段没跟上」。 */
    @Transaction
    @Query("SELECT * FROM trips WHERE id = :id")
    fun watchFull(id: String): Flow<TripWithChildren?>

    @Transaction
    @Query("SELECT * FROM trips WHERE id = :id")
    suspend fun full(id: String): TripWithChildren?

    @Query("DELETE FROM days WHERE tripId = :tripId")
    suspend fun deleteDays(tripId: String)

    @Query("DELETE FROM stops WHERE tripId = :tripId")
    suspend fun deleteStops(tripId: String)

    @Query("DELETE FROM legs WHERE tripId = :tripId")
    suspend fun deleteLegs(tripId: String)

    @Insert
    suspend fun insertDays(days: List<DayEntity>)

    @Insert
    suspend fun insertStops(stops: List<StopEntity>)

    @Insert
    suspend fun insertLegs(legs: List<LegEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLeg(leg: LegEntity)

    // P1-2 定向写：编辑/新增单站不再全删重插整个行程（replaceTripChildren 保留给拖拽重排/删天/导入）
    @Update
    suspend fun updateStops(stops: List<StopEntity>)

    @Update
    suspend fun updateDays(days: List<DayEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStop(stop: StopEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStops(stops: List<StopEntity>)

    @Query("DELETE FROM stops WHERE id IN (:ids)")
    suspend fun deleteStopsByIds(ids: List<String>)

    /**
     * 站点编辑的原子写（拖拽重排 / 跨天移动 / 增删站 / 撤销删除）：删 [deleteIds]、改增 [upserts]，
     * 路段整体换成与新站序一致的 [legs]——一个事务，读者永远看不到「站变了路段没跟上」的中间态。
     */
    @Transaction
    suspend fun editStops(tripId: String, upserts: List<StopEntity>, deleteIds: List<String>, legs: List<LegEntity>) {
        if (deleteIds.isNotEmpty()) deleteStopsByIds(deleteIds)
        if (upserts.isNotEmpty()) upsertStops(upserts)
        deleteLegs(tripId)
        if (legs.isNotEmpty()) insertLegs(legs)
    }

    @Transaction
    suspend fun replaceTripChildren(tripId: String, days: List<DayEntity>, stops: List<StopEntity>, legs: List<LegEntity>) {
        deleteDays(tripId)
        deleteStops(tripId)
        deleteLegs(tripId)
        insertDays(days)
        insertStops(stops)
        insertLegs(legs)
    }

    /** 聚合整体保存：trip 与子表同一事务，中途失败不留「行程在、站点没了」。 */
    @Transaction
    suspend fun saveTrip(trip: TripEntity, days: List<DayEntity>, stops: List<StopEntity>, legs: List<LegEntity>) {
        upsertTrip(trip)
        replaceTripChildren(trip.id, days, stops, legs)
    }

    @Transaction
    suspend fun updateTripAndDays(trip: TripEntity, days: List<DayEntity>) {
        upsertTrip(trip)
        updateDays(days)
    }

    @Transaction
    suspend fun appendDay(trip: TripEntity, day: DayEntity) {
        upsertTrip(trip)
        insertDays(listOf(day))
    }

    @Query("UPDATE days SET weatherJson = :weatherJson WHERE id = :dayId")
    suspend fun setDayWeather(dayId: String, weatherJson: String?)

    @Transaction
    suspend fun setDaysWeather(weatherByDay: Map<String, String?>) {
        weatherByDay.forEach { (id, json) -> setDayWeather(id, json) }
    }

    @Query("UPDATE trips SET metaJson = :metaJson WHERE id = :tripId")
    suspend fun setTripMeta(tripId: String, metaJson: String?)

    @Query("SELECT * FROM trip_settings WHERE tripId = :tripId")
    fun watchSettings(tripId: String): Flow<TripSettingsEntity?>

    @Upsert
    suspend fun upsertSettings(settings: TripSettingsEntity)

    /** 子表（日/站/段/照片引用/清单/台账/结算/设置）由外键级联清理。 */
    @Query("DELETE FROM trips WHERE id = :tripId")
    suspend fun deleteTrip(tripId: String)
}

@Dao
interface MediaDao {
    @Query("SELECT * FROM media WHERE tripId = :tripId ORDER BY takenAt")
    fun watchMedia(tripId: String): Flow<List<MediaEntity>>

    @Query("SELECT * FROM media WHERE tripId = :tripId AND stopId IS NULL ORDER BY takenAt")
    fun watchUnassigned(tripId: String): Flow<List<MediaEntity>>

    /** 一次性读取（年度总结合成聚合用，不走 Flow）。 */
    @Query("SELECT * FROM media WHERE tripId = :tripId ORDER BY takenAt")
    suspend fun mediaOnce(tripId: String): List<MediaEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(media: List<MediaEntity>)

    @Update
    suspend fun update(media: MediaEntity)

    @Query("DELETE FROM media WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM media WHERE uri = :uri")
    suspend fun countByUri(uri: String): Int

    /** 去重只看本行程：同一张照片可以属于两个行程（恢复备份产生的副本就是这样）。 */
    @Query("SELECT uri FROM media WHERE tripId = :tripId")
    suspend fun urisOf(tripId: String): List<String>
}

@Dao
interface PackingDao {
    @Query("SELECT * FROM packing WHERE tripId = :tripId")
    fun watchItems(tripId: String): Flow<List<PackingEntity>>

    @Query("DELETE FROM packing WHERE tripId = :tripId")
    suspend fun clear(tripId: String)

    @Insert
    suspend fun insertAll(items: List<PackingEntity>)

    @Transaction
    suspend fun replace(tripId: String, items: List<PackingEntity>) {
        clear(tripId)
        insertAll(items)
    }

    @Query("UPDATE packing SET checked = :checked WHERE id = :id")
    suspend fun setChecked(id: String, checked: Boolean)
}

@Dao
interface CityPinDao {
    @Query("SELECT * FROM city_pins")
    fun watchAll(): Flow<List<CityPinEntity>>

    @Query("SELECT * FROM city_pins")
    suspend fun all(): List<CityPinEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pin: CityPinEntity)
}

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expenses WHERE tripId = :tripId ORDER BY date, createdAt")
    fun watchForTrip(tripId: String): Flow<List<ExpenseEntity>>

    @Insert
    suspend fun insert(expense: ExpenseEntity)

    @Query("UPDATE expenses SET category = :category, amountCents = :amountCents, payer = :payer, note = :note, date = :date, stopId = :stopId, splitMode = :splitMode, participantNames = :participantNames, sharesText = :sharesText, currency = :currency, rateToCny = :rateToCny WHERE id = :id")
    suspend fun update(id: String, category: String, amountCents: Long, payer: String, note: String, date: String, stopId: String, splitMode: String, participantNames: String, sharesText: String, currency: String, rateToCny: Double)

    @Query("DELETE FROM expenses WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM expenses WHERE tripId = :tripId")
    suspend fun clear(tripId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(expenses: List<ExpenseEntity>)

    @Transaction
    suspend fun replace(tripId: String, expenses: List<ExpenseEntity>) {
        clear(tripId)
        insertAll(expenses)
    }
}

@Dao
interface BookingDao {
    @Query("SELECT * FROM bookings WHERE tripId = :tripId ORDER BY date = '', date, startMinutes")
    fun watchForTrip(tripId: String): Flow<List<BookingEntity>>

    @Upsert
    suspend fun upsert(bookings: List<BookingEntity>)

    @Query("DELETE FROM bookings WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT images FROM bookings WHERE images != ''")
    suspend fun allImages(): List<String>
}

@Dao
interface PaymentDao {
    @Query("SELECT * FROM payments WHERE tripId = :tripId ORDER BY date, createdAt")
    fun watchForTrip(tripId: String): Flow<List<PaymentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(payment: PaymentEntity)

    @Query("DELETE FROM payments WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM payments WHERE tripId = :tripId")
    suspend fun clear(tripId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(payments: List<PaymentEntity>)

    @Transaction
    suspend fun replace(tripId: String, payments: List<PaymentEntity>) {
        clear(tripId)
        insertAll(payments)
    }
}

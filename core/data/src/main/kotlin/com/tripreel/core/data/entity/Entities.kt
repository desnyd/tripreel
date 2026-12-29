package com.tripreel.core.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room 实体层 —— 与领域模型解耦（JSON 列存复杂结构，字段演进只加迁移）。
 * 坐标存 WGS-84；里程/几何为 null 表示未实测（体检引擎据此告警）。
 */
@Entity(
    tableName = "trips",
    indices = [Index("updatedAt")],
)
data class TripEntity(
    @PrimaryKey val id: String,
    val name: String,
    val origin: String?,
    val destination: String?,
    val startDate: String?,
    val days: Int,
    val transportMode: String,
    val paceMode: String,
    val travelers: Int,
    /** JSON: List<String> */
    val preferencesJson: String = "[]",
    /** JSON: List<String> */
    val avoidListJson: String = "[]",
    val createdAt: Long,
    val updatedAt: Long,
    val revision: Long,
    /** JSON: TripMeta（途经城市 / 起终点是否安排景点 / 注意事项）。null = 默认值，旧行与默认行等价、不占存储。 */
    val metaJson: String? = null,
)

@Entity(
    tableName = "days",
    indices = [Index("tripId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class DayEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val dayIndex: Int,
    val date: String?,
    val title: String?,
    val city: String?,
    val weatherJson: String? = null,
)

@Entity(
    tableName = "stops",
    indices = [Index("dayId"), Index("tripId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class StopEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val dayId: String,
    val orderIndex: Int,
    val name: String,
    val type: String,
    val lat: Double?,
    val lng: Double?,
    val amapPoiId: String?,
    val verified: Boolean,
    val startMinutes: Int?,
    val endMinutes: Int?,
    val intro: String?,
    val ticketYuan: Double?,
    val ticketProvenanceJson: String? = null,
    val notes: String?,
    val openTime: String? = null,
    val matchedName: String? = null,
)

@Entity(
    tableName = "legs",
    indices = [Index("tripId"), Index("fromStopId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class LegEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val fromStopId: String,
    val toStopId: String,
    val mode: String,
    /** planned/actual 的几何与数字（null = 未实测）。points 为 JSON List<[Double,Double]>（WGS-84）。 */
    val plannedSource: String? = null,
    val plannedPointsJson: String? = null,
    val plannedKm: Double? = null,
    val plannedMin: Double? = null,
    val plannedProvenanceJson: String? = null,
    val actualSource: String? = null,
    val actualPointsJson: String? = null,
    val actualKm: Double? = null,
    val actualMin: Double? = null,
    val note: String? = null,
)

@Entity(
    tableName = "media",
    indices = [Index("tripId"), Index("stopId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class MediaEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val uri: String,
    val kind: String,
    val stopId: String? = null,
    val takenAt: Long? = null,
    val exifLat: Double? = null,
    val exifLng: Double? = null,
    val matchMethod: String = "Manual",
    val durationMs: Long? = null,
    val aiCaption: String? = null,
)

@Entity(
    tableName = "packing",
    indices = [Index("tripId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class PackingEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val group: String,
    val name: String,
    val checked: Boolean,
)

/** 足迹屏：城市名 → 省份+坐标（高德地理编码解析一次即缓存；坐标 WGS-84）。 */
@Entity(tableName = "city_pins")
data class CityPinEntity(
    @PrimaryKey val name: String,
    val province: String,
    val city: String,
    val lat: Double,
    val lng: Double,
    val resolvedAt: Long,
)

/**
 * 支出台账：一笔旅行开销。金额用「分」存整数避免浮点误差；payer 空=未记垫付人（不参与 AA）。
 * v5 分账升级：splitMode EQUAL/EXACT/SHARE/SELF；participantNames 逗号名单（空=全员，兼容旧数据）；
 * sharesText 与名单对齐（SHARE=权重，EXACT=精确分）。currency+rateToCny 支持外币（amountCents 存原币分）。
 */
@Entity(
    tableName = "expenses",
    indices = [Index("tripId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class ExpenseEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val category: String,
    val amountCents: Long,
    val payer: String,
    val note: String,
    val date: String,
    val stopId: String,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "EQUAL") val splitMode: String = "EQUAL",
    @ColumnInfo(defaultValue = "") val participantNames: String = "",
    @ColumnInfo(defaultValue = "") val sharesText: String = "",
    @ColumnInfo(defaultValue = "CNY") val currency: String = "CNY",
    @ColumnInfo(defaultValue = "1.0") val rateToCny: Double = 1.0,
)

/** 订单证件（v9）：酒店/车票/门票。images 是私有目录里的文件名，「|」分隔。 */
@Entity(
    tableName = "bookings",
    indices = [Index("tripId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class BookingEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val kind: String,
    val title: String,
    val date: String,
    val endDate: String,
    val startMinutes: Int?,
    val code: String,
    val note: String,
    val images: String,
)

/** 结算记录（v5）：fromName 给 toName 转了 amountCents，用于把 AA 净额往下冲。 */
@Entity(
    tableName = "payments",
    indices = [Index("tripId")],
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class PaymentEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val fromName: String,
    val toName: String,
    val amountCents: Long,
    val date: String,
    val note: String,
    val createdAt: Long,
)

/**
 * 行程的用户设置（v8，原存 SharedPreferences）：同行人名单、预算、影片微调。
 * 单独成表而不是加进 trips：台账/影片页改设置时不会和编辑器整行写 trip 互相覆盖。
 */
@Entity(
    tableName = "trip_settings",
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
)
data class TripSettingsEntity(
    @PrimaryKey val tripId: String,
    val companions: String,
    val budgetCents: Long,
    val filmExclude: String,
    val filmOrder: String,
)

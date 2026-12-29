package com.tripreel.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tripreel.core.data.dao.AmapCacheDao
import com.tripreel.core.data.dao.BookingDao
import com.tripreel.core.data.dao.CityPinDao
import com.tripreel.core.data.dao.ExpenseDao
import com.tripreel.core.data.dao.MediaDao
import com.tripreel.core.data.dao.PackingDao
import com.tripreel.core.data.dao.PaymentDao
import com.tripreel.core.data.dao.TripDao
import com.tripreel.core.data.entity.AmapCacheEntity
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

@Database(
    entities = [
        TripEntity::class,
        DayEntity::class,
        StopEntity::class,
        LegEntity::class,
        MediaEntity::class,
        PackingEntity::class,
        CityPinEntity::class,
        ExpenseEntity::class,
        PaymentEntity::class,
        AmapCacheEntity::class,
        TripSettingsEntity::class,
        BookingEntity::class,
    ],
    version = 9,
    exportSchema = true,
)
abstract class TripDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao
    abstract fun mediaDao(): MediaDao
    abstract fun packingDao(): PackingDao
    abstract fun cityPinDao(): CityPinDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun paymentDao(): PaymentDao
    abstract fun amapCacheDao(): AmapCacheDao
    abstract fun bookingDao(): BookingDao

    companion object {
        @Volatile
        private var instance: TripDatabase? = null

        /** v1→v2 只加 city_pins 表；手写迁移保用户行程数据（destructive 会清空，验收期绝不可）。 */
        private val MIG_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `city_pins` (" +
                        "`name` TEXT NOT NULL, `province` TEXT NOT NULL, `city` TEXT NOT NULL, " +
                        "`lat` REAL NOT NULL, `lng` REAL NOT NULL, `resolvedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`name`))",
                )
            }
        }

        /** v2→v3 只加 expenses 表（支出台账）。 */
        private val MIG_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `expenses` (" +
                        "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `category` TEXT NOT NULL, " +
                        "`amountCents` INTEGER NOT NULL, `payer` TEXT NOT NULL, `note` TEXT NOT NULL, " +
                        "`date` TEXT NOT NULL, `stopId` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_tripId` ON `expenses` (`tripId`)")
            }
        }

        /** v3→v4 stops 加 openTime 列（高德营业时间原文，体检 B7）。 */
        private val MIG_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `stops` ADD COLUMN `openTime` TEXT")
            }
        }

        /** v4→v5 分账升级：expenses 加分摊/币种列，新表 payments（结算记录）。 */
        private val MIG_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `splitMode` TEXT NOT NULL DEFAULT 'EQUAL'")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `participantNames` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `sharesText` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `currency` TEXT NOT NULL DEFAULT 'CNY'")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `rateToCny` REAL NOT NULL DEFAULT 1.0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `payments` (" +
                        "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `fromName` TEXT NOT NULL, " +
                        "`toName` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, `date` TEXT NOT NULL, " +
                        "`note` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_payments_tripId` ON `payments` (`tripId`)")
            }
        }

        /** v5→v6 只加 amap_cache 表（高德响应缓存 P0-2）。 */
        private val MIG_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `amap_cache` (" +
                        "`key` TEXT NOT NULL, `body` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`key`))",
                )
            }
        }

        /** v6→v7 trips 加 metaJson 列：规划范围与贴士（多城市/起终点语义/注意事项）。旧行 NULL = 默认语义。 */
        private val MIG_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `metaJson` TEXT")
            }
        }

        /**
         * v7→v8 子表加外键级联 + trip_settings 表。SQLite 不能给现有表补外键，只能「建新表→搬数据→换名」。
         * 只搬行程仍存在的行：以前删行程不清照片引用/清单/台账，那些孤儿行在这里一并清掉。
         */
        internal val MIG_7_8 = object : Migration(7, 8) {
            private val fk = "FOREIGN KEY(`tripId`) REFERENCES `trips`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE"

            private fun rebuild(db: SupportSQLiteDatabase, table: String, columns: String, vararg indexed: String) {
                val names = columns.split(", ").joinToString(", ") { it.substringBefore(' ') }
                db.execSQL("CREATE TABLE `${table}_new` ($columns, PRIMARY KEY(`id`), $fk)")
                db.execSQL("INSERT INTO `${table}_new` ($names) SELECT $names FROM `$table` WHERE `tripId` IN (SELECT `id` FROM `trips`)")
                db.execSQL("DROP TABLE `$table`")
                db.execSQL("ALTER TABLE `${table}_new` RENAME TO `$table`")
                indexed.forEach { db.execSQL("CREATE INDEX IF NOT EXISTS `index_${table}_$it` ON `$table` (`$it`)") }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                rebuild(
                    db, "days",
                    "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `dayIndex` INTEGER NOT NULL, `date` TEXT, `title` TEXT, " +
                        "`city` TEXT, `weatherJson` TEXT",
                    "tripId",
                )
                rebuild(
                    db, "stops",
                    "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `dayId` TEXT NOT NULL, `orderIndex` INTEGER NOT NULL, " +
                        "`name` TEXT NOT NULL, `type` TEXT NOT NULL, `lat` REAL, `lng` REAL, `amapPoiId` TEXT, " +
                        "`verified` INTEGER NOT NULL, `startMinutes` INTEGER, `endMinutes` INTEGER, `intro` TEXT, " +
                        "`ticketYuan` REAL, `ticketProvenanceJson` TEXT, `notes` TEXT, `openTime` TEXT",
                    "dayId", "tripId",
                )
                db.execSQL("ALTER TABLE `stops` ADD COLUMN `matchedName` TEXT") // 高德命中名：区分「匹配/疑似」
                rebuild(
                    db, "legs",
                    "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `fromStopId` TEXT NOT NULL, `toStopId` TEXT NOT NULL, " +
                        "`mode` TEXT NOT NULL, `plannedSource` TEXT, `plannedPointsJson` TEXT, `plannedKm` REAL, " +
                        "`plannedMin` REAL, `plannedProvenanceJson` TEXT, `actualSource` TEXT, `actualPointsJson` TEXT, " +
                        "`actualKm` REAL, `actualMin` REAL, `note` TEXT",
                    "tripId", "fromStopId",
                )
                rebuild(
                    db, "media",
                    "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `uri` TEXT NOT NULL, `kind` TEXT NOT NULL, `stopId` TEXT, " +
                        "`takenAt` INTEGER, `exifLat` REAL, `exifLng` REAL, `matchMethod` TEXT NOT NULL, `durationMs` INTEGER, " +
                        "`aiCaption` TEXT",
                    "tripId", "stopId",
                )
                rebuild(
                    db, "packing",
                    "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `group` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`checked` INTEGER NOT NULL",
                    "tripId",
                )
                rebuild(
                    db, "expenses",
                    "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `category` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, " +
                        "`payer` TEXT NOT NULL, `note` TEXT NOT NULL, `date` TEXT NOT NULL, `stopId` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `splitMode` TEXT NOT NULL DEFAULT 'EQUAL', " +
                        "`participantNames` TEXT NOT NULL DEFAULT '', `sharesText` TEXT NOT NULL DEFAULT '', " +
                        "`currency` TEXT NOT NULL DEFAULT 'CNY', `rateToCny` REAL NOT NULL DEFAULT 1.0",
                    "tripId",
                )
                rebuild(
                    db, "payments",
                    "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `fromName` TEXT NOT NULL, `toName` TEXT NOT NULL, " +
                        "`amountCents` INTEGER NOT NULL, `date` TEXT NOT NULL, `note` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL",
                    "tripId",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `trip_settings` (" +
                        "`tripId` TEXT NOT NULL, `companions` TEXT NOT NULL, `budgetCents` INTEGER NOT NULL, " +
                        "`filmExclude` TEXT NOT NULL, `filmOrder` TEXT NOT NULL, PRIMARY KEY(`tripId`), $fk)",
                )
            }
        }

        /** v8→v9 只加 bookings 表（订单证件）。 */
        internal val MIG_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bookings` (" +
                        "`id` TEXT NOT NULL, `tripId` TEXT NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`date` TEXT NOT NULL, `endDate` TEXT NOT NULL, `startMinutes` INTEGER, `code` TEXT NOT NULL, " +
                        "`note` TEXT NOT NULL, `images` TEXT NOT NULL, PRIMARY KEY(`id`), " +
                        "FOREIGN KEY(`tripId`) REFERENCES `trips`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookings_tripId` ON `bookings` (`tripId`)")
            }
        }

        fun get(context: Context): TripDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, TripDatabase::class.java, "tripreel.db")
                    .addMigrations(MIG_1_2, MIG_2_3, MIG_3_4, MIG_4_5, MIG_5_6, MIG_6_7, MIG_7_8, MIG_8_9)
                    // 不设 destructive 兜底：漏写迁移宁可启动报错，也不能静默清空用户的行程
                    .build()
                    .also { instance = it }
            }
    }
}

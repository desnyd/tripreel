package com.tripreel.core.data.backup

import com.tripreel.core.data.repo.Booking
import com.tripreel.core.data.repo.Expense
import com.tripreel.core.data.repo.Payment
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripRepository
import com.tripreel.core.data.repo.TripSettings
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.PackingItem
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 行程备份/恢复（本地优先的数据安全垫）：单文件 JSON，含全部行程数据。
 * 媒体只存 URI 引用——SAF 持久权限不跨设备，换机恢复后照片需重新挂接（UI 需说明）。
 */

@Serializable
data class TripBundle(
    val trip: Trip,
    val days: List<Day>,
    val stops: List<Stop>,
    val legs: List<Leg>,
    val media: List<MediaRef> = emptyList(),
    val packing: List<PackingItem> = emptyList(),
    val expenses: List<Expense> = emptyList(),
    val payments: List<Payment> = emptyList(),
    /** 旧备份没有这一段：回落默认值。 */
    val settings: TripSettings = TripSettings(),
    /** 只有文字；订单截图不进备份文件。 */
    val bookings: List<Booking> = emptyList(),
)

@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = 1,
    val exportedAt: String,
    val trips: List<TripBundle>,
) {
    companion object {
        const val FORMAT = "tripreel-backup"
    }
}

data class ImportResult(val imported: Int, val error: String? = null)

internal val BACKUP_JSON = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

class BackupService(private val repo: TripRepository) {

    suspend fun exportAll(): String {
        val trips = repo.watchTrips().first()
        val bundles = trips.mapNotNull { t ->
            val agg = repo.loadAggregate(t.id) ?: return@mapNotNull null
            TripBundle(
                trip = agg.trip,
                days = agg.days,
                stops = agg.stops,
                legs = agg.legs,
                media = repo.watchMedia(t.id).first(),
                packing = repo.watchPacking(t.id).first(),
                expenses = repo.watchExpenses(t.id).first(),
                payments = repo.watchPayments(t.id).first(),
                settings = repo.watchSettings(t.id).first(),
                bookings = repo.watchBookings(t.id).first().map { it.copy(images = emptyList()) },
            )
        }
        return BACKUP_JSON.encodeToString(
            BackupFile.serializer(),
            BackupFile(exportedAt = java.time.LocalDateTime.now().toString(), trips = bundles),
        )
    }

    /** 恢复 = 全部按新 ID 入库（同文件重复导入产生副本，不覆盖现有行程——宁多勿丢）。 */
    suspend fun import(json: String): ImportResult {
        val file = runCatching { BACKUP_JSON.decodeFromString(BackupFile.serializer(), json) }
            .getOrElse { return ImportResult(0, "无法解析备份文件：${it.message?.take(80)}") }
        if (file.format != BackupFile.FORMAT) return ImportResult(0, "不是 tripreel 备份文件（format=${file.format}）")
        if (file.trips.isEmpty()) return ImportResult(0, "备份文件里没有行程")
        return restoreBundles(
            bundles = file.trips,
            stamp = System.currentTimeMillis(),
            save = { newTripId, remapped ->
                repo.saveAggregate(TripAggregate(remapped.trip, remapped.days, remapped.stops, remapped.legs))
                if (remapped.media.isNotEmpty()) repo.importMedia(newTripId, remapped.media)
                if (remapped.packing.isNotEmpty()) repo.replacePacking(newTripId, remapped.packing)
                if (remapped.expenses.isNotEmpty()) repo.replaceExpenses(newTripId, remapped.expenses)
                if (remapped.payments.isNotEmpty()) repo.replacePayments(newTripId, remapped.payments)
                repo.saveSettings(newTripId, remapped.settings)
                repo.saveBookings(remapped.bookings)
            },
            discard = { newTripId -> repo.deleteTrip(newTripId) },
        )
    }
}

/**
 * 逐个行程恢复（抽成函数只为可注入失败的 save/discard 做单测）。
 * - 新 ID = 「时间戳-循环下标」，**不是**成功计数：前一个失败后成功计数不涨，下一个行程会拿到同一个 ID，
 *   把数据写进上一个半成品里。
 * - 某个行程入库中途失败：尽力 discard 已写入的部分再计失败，不留「行程在、记账缺一半」的半成品。
 * - 协程取消照常向外传，不当作「这个行程坏了」。
 */
internal suspend fun restoreBundles(
    bundles: List<TripBundle>,
    stamp: Long,
    save: suspend (newTripId: String, remapped: TripBundle) -> Unit,
    discard: suspend (newTripId: String) -> Unit,
): ImportResult {
    var ok = 0
    var failed = 0
    for ((idx, b) in bundles.withIndex()) {
        val newTripId = "t$stamp-$idx"
        try {
            save(newTripId, remapBundle(b, newTripId))
            ok++
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed++
            // 单个行程失败不拖垮整包恢复（宁多勿丢，坏包跳过并计数）；清理本身失败也不再抛
            try {
                discard(newTripId)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
            }
        }
    }
    return ImportResult(ok, if (failed > 0) "恢复 $ok 个行程，$failed 个失败（文件可能部分损坏）" else null)
}
/** 纯函数：整包换发新 ID 并重写全部引用（dayId/stopId/legId/端点/media.stopId/packing.tripId）。 */
fun remapBundle(b: TripBundle, newTripId: String): TripBundle {
    val dayMap = b.days.withIndex().associate { (i, d) -> d.id to "$newTripId-d${d.index}-${i}" }
    val stopMap = b.stops.withIndex().associate { (i, s) -> s.id to "$newTripId-s$i" }
    val legMap = b.legs.withIndex().associate { (i, l) -> l.id to "leg-$newTripId-$i" }
    val mediaMap = b.media.withIndex().associate { (i, m) -> m.id to "md-$newTripId-$i" }
    return TripBundle(
        trip = b.trip.copy(id = newTripId),
        days = b.days.map { it.copy(id = dayMap[it.id] ?: it.id, tripId = newTripId) },
        stops = b.stops.map { it.copy(id = stopMap[it.id] ?: it.id, dayId = dayMap[it.dayId] ?: it.dayId) },
        legs = b.legs.map {
            it.copy(
                id = legMap[it.id] ?: it.id,
                fromStopId = stopMap[it.fromStopId] ?: it.fromStopId,
                toStopId = stopMap[it.toStopId] ?: it.toStopId,
            )
        },
        media = b.media.mapIndexed { i, m ->
            m.copy(id = "md-$newTripId-$i", stopId = m.stopId?.let { stopMap[it] })
        },
        packing = b.packing.mapIndexed { i, p -> p.copy(id = "pk-$newTripId-$i", tripId = newTripId) },
        expenses = b.expenses.mapIndexed { i, e ->
            val remappedStop = e.stopId.takeIf { it.isNotEmpty() }?.let { stopMap[it] }.orEmpty()
            e.copy(id = "ex-$newTripId-$i", tripId = newTripId, stopId = remappedStop)
        },
        payments = b.payments.mapIndexed { i, p -> p.copy(id = "pm-$newTripId-$i", tripId = newTripId) },
        settings = b.settings.copy(
            filmExclude = remapFilmExclude(b.settings.filmExclude, mediaMap),
            filmOrder = remapFilmOrder(b.settings.filmOrder, stopMap, mediaMap),
        ),
        bookings = b.bookings.mapIndexed { i, k -> k.copy(id = "bk-$newTripId-$i", tripId = newTripId, images = emptyList()) },
    )
}

/** 影片微调存的是 ID 原文（格式见 FilmStudioScreen）：「mediaId|mediaId」。 */
private fun remapFilmExclude(raw: String, mediaMap: Map<String, String>): String =
    raw.split('|').mapNotNull { mediaMap[it] }.joinToString("|")

/** 「stopId:mediaId,mediaId;stopId:…」。指向已不存在的站/照片的条目直接丢弃。 */
private fun remapFilmOrder(raw: String, stopMap: Map<String, String>, mediaMap: Map<String, String>): String =
    raw.split(';').mapNotNull { entry ->
        val stop = stopMap[entry.substringBefore(':', "")] ?: return@mapNotNull null
        val media = entry.substringAfter(':', "").split(',').mapNotNull { mediaMap[it] }
        if (media.isEmpty()) null else "$stop:${media.joinToString(",")}"
    }.joinToString(";")

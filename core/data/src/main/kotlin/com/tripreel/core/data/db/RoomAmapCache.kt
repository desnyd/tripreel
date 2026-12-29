package com.tripreel.core.data.db

import com.tripreel.core.amap.AmapCache
import com.tripreel.core.data.dao.AmapCacheDao
import com.tripreel.core.data.entity.AmapCacheEntity
import kotlinx.coroutines.CancellationException

/**
 * AmapCache 的 Room 实现（P0-2）。写入侧顺带清理 90 天前的条目，避免缓存表无限增长
 * （读取侧本就有 TTL 过滤，清理只是回收空间）。
 *
 * 清理时机 = 每个进程的**首次写入** + 之后每 50 次写入。只靠「每 50 次」不够：计数器是内存变量，
 * 每次启动归零，每个会话少于 50 次新写入的用户永远不会清理，静态图 base64 会一直攒着。
 */
class RoomAmapCache(private val dao: AmapCacheDao) : AmapCache {

    private val writes = java.util.concurrent.atomic.AtomicInteger()

    override suspend fun get(key: String, maxAgeMs: Long): String? {
        val newerThan = if (maxAgeMs == Long.MAX_VALUE) Long.MIN_VALUE else System.currentTimeMillis() - maxAgeMs
        return softly { dao.body(key, newerThan) }
    }

    override suspend fun put(key: String, value: String) {
        softly { dao.put(AmapCacheEntity(key, value, System.currentTimeMillis())) }
        val n = writes.getAndIncrement()
        if (n == 0 || (n + 1) % PRUNE_EVERY == 0) {
            softly { dao.prune(System.currentTimeMillis() - PRUNE_AFTER_MS) }
        }
    }

    /** 缓存读写失败一律降级为「没缓存」（不能因缓存坏了让高德请求也失败），但不吞协程取消。 */
    private suspend inline fun <T> softly(block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private companion object {
        const val PRUNE_AFTER_MS = 90L * 24 * 3_600_000L
        const val PRUNE_EVERY = 50
    }
}

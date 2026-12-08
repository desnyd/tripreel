package com.tripreel.core.data.db

import com.tripreel.core.amap.AmapCache
import com.tripreel.core.data.dao.AmapCacheDao
import com.tripreel.core.data.entity.AmapCacheEntity

/**
 * AmapCache 的 Room 实现（P0-2）。写入侧顺带做低频清理：每 50 次写入删掉 90 天前的条目，
 * 避免缓存表无限增长（读取侧本就有 TTL 过滤，清理只是回收空间）。
 */
class RoomAmapCache(private val dao: AmapCacheDao) : AmapCache {

    private val writes = java.util.concurrent.atomic.AtomicInteger()

    override suspend fun get(key: String, maxAgeMs: Long): String? {
        val newerThan = if (maxAgeMs == Long.MAX_VALUE) Long.MIN_VALUE else System.currentTimeMillis() - maxAgeMs
        return runCatching { dao.body(key, newerThan) }.getOrNull()
    }

    override suspend fun put(key: String, value: String) {
        runCatching { dao.put(AmapCacheEntity(key, value, System.currentTimeMillis())) }
        if (writes.incrementAndGet() % 50 == 0) {
            runCatching { dao.prune(System.currentTimeMillis() - PRUNE_AFTER_MS) }
        }
    }

    private companion object {
        const val PRUNE_AFTER_MS = 90L * 24 * 3_600_000L
    }
}

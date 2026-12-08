package com.tripreel.core.amap

import java.security.MessageDigest
import java.util.Locale

/**
 * 高德响应缓存（P0-2）：幂等键 + 分级 TTL。重复操作（重测/重进编辑器/重导出/重抄同一笔记）零请求命中缓存。
 * 存储由宿主注入（core:data 的 Room 实现），core:amap 不依赖数据库。
 */
interface AmapCache {
    /** maxAgeMs=Long.MAX_VALUE 表示永久条目。 */
    suspend fun get(key: String, maxAgeMs: Long): String?
    suspend fun put(key: String, value: String)
}

/** 键与 TTL 策略，纯函数 JVM 可测。 */
object AmapCachePolicy {

    private const val MINUTE = 60_000L
    private const val HOUR = 3_600_000L
    private const val DAY = 86_400_000L

    /** 小数坐标量化到 4 位（≈11m）再入键：同一行程的起终点像素级抖动不应击穿缓存。 */
    private val DECIMAL = Regex("-?\\d+\\.\\d+")

    fun keyFor(path: String, params: Map<String, String>): String {
        val sb = StringBuilder(path)
        params.toSortedMap().forEach { (k, v) -> sb.append('|').append(k).append('=').append(quantize(v)) }
        val digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun quantize(v: String): String = DECIMAL.replace(v) { m ->
        m.value.toDoubleOrNull()?.let { String.format(Locale.US, "%.4f", it) } ?: m.value
    }

    /** 分级 TTL：步行永久；驾车/公交半天（含路况成分）；天气 30 分钟；POI/地理编码/静态图 30 天。 */
    fun maxAgeMs(path: String): Long = when {
        path.contains("/direction/walking") -> Long.MAX_VALUE
        path.contains("/direction/driving") || path.contains("/direction/transit") -> 12 * HOUR
        path.contains("/weather") -> 30 * MINUTE
        else -> 30 * DAY
    }
}

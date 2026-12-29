package com.tripreel.app.di

import com.tripreel.core.data.repo.TripSettings

/**
 * 旧版把同行人、预算、影片微调按 `名称.行程ID` 存在 SharedPreferences 里，备份带不走、删行程也清不掉。
 * v8 起进库；这里把旧键按行程归拢，启动时搬一次。
 */
internal object LegacyTripSettings {
    const val PREFS = "tripreel_trip_cfg"
    private val NAMES = listOf("travelers", "budget", "filmExclude", "filmOrder")

    fun isLegacyKey(key: String): Boolean = NAMES.any { key.startsWith("$it.") }

    fun parse(prefs: Map<String, *>): Map<String, TripSettings> =
        prefs.keys.filter(::isLegacyKey).map { it.substringAfter('.') }.distinct().associateWith { id ->
            TripSettings(
                companions = prefs["travelers.$id"] as? String ?: "我",
                budgetCents = prefs["budget.$id"] as? Long ?: 0L,
                filmExclude = prefs["filmExclude.$id"] as? String ?: "",
                filmOrder = prefs["filmOrder.$id"] as? String ?: "",
            )
        }
}

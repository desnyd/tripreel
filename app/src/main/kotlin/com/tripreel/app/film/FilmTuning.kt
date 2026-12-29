package com.tripreel.app.film

import com.tripreel.core.data.repo.TripSettings

/** 场景微调在 [TripSettings] 里的文字格式（id 不含 | ; : , 字符）。沿用旧版格式，老数据搬过来直接能用。 */
internal object FilmTuning {
    fun excluded(s: TripSettings): Set<String> = s.filmExclude.split('|').filter { it.isNotBlank() }.toSet()

    fun order(s: TripSettings): Map<String, List<String>> = s.filmOrder.split(';').mapNotNull { entry ->
        val stopId = entry.substringBefore(':', "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val ids = entry.substringAfter(':').split(',').filter { it.isNotBlank() }
        if (ids.isEmpty()) null else stopId to ids
    }.toMap()

    /** 移出 / 放回。 */
    fun toggle(s: TripSettings, mediaId: String): TripSettings {
        val cur = excluded(s)
        return s.copy(filmExclude = (if (mediaId in cur) cur - mediaId else cur + mediaId).joinToString("|"))
    }

    fun withOrder(s: TripSettings, stopId: String, mediaIds: List<String>): TripSettings =
        s.copy(filmOrder = (order(s) + (stopId to mediaIds)).entries.joinToString(";") { (id, ids) -> "$id:" + ids.joinToString(",") })
}

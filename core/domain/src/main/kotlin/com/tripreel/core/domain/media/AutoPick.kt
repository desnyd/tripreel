package com.tripreel.core.domain.media

import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind

/**
 * 自动代表照挑选（重点特色功能核心：按日期读相册 → 每个主要景点挑一张代表照）。
 *
 * 两遍策略：
 *  1) 有 EXIF 坐标：命中半径内最近的站；同站多张比"代表分"（照片优先于视频、像素面积大者优先）。
 *  2) 无坐标/未命中：按拍摄日期归入当天，顺次补给当天还没有代表照的站（每站一张，宁缺勿滥）。
 */
data class PhotoCandidate(
    val uri: String,
    val kind: MediaKind,
    val coord: LatLng?,
    val takenAtMs: Long?,
    val areaPx: Long,
    val durationMs: Long? = null,
)

data class AutoPickStop(val stopId: String, val name: String, val coord: LatLng, val dayIndex: Int)

object AutoPick {

    /** @param dayRanges dayIndex -> [0点ms, 次日0点ms)，用于无坐标照片按日归属 */
    fun pickByStop(
        candidates: List<PhotoCandidate>,
        stops: List<AutoPickStop>,
        dayRanges: Map<Int, Pair<Long, Long>>,
        radiusKm: Double = 5.0,
    ): Map<String, PhotoCandidate> {
        if (stops.isEmpty()) return emptyMap()
        val picks = HashMap<String, PhotoCandidate>()
        val bestRank = HashMap<String, Double>()
        val leftovers = ArrayList<PhotoCandidate>()

        // 第一遍：坐标命中最近站，同站取代表分最高
        for (c in candidates) {
            val cc = c.coord
            if (cc == null) {
                leftovers += c
                continue
            }
            var hit: AutoPickStop? = null
            var hitKm = Double.MAX_VALUE
            for (s in stops) {
                val km = Geo.haversineKm(cc, s.coord)
                if (km <= radiusKm && km < hitKm) {
                    hit = s
                    hitKm = km
                }
            }
            if (hit == null) {
                leftovers += c
                continue
            }
            val r = rank(c)
            if (r > (bestRank[hit.stopId] ?: Double.NEGATIVE_INFINITY)) {
                bestRank[hit.stopId] = r
                picks[hit.stopId] = c
            }
        }

        // 第二遍：无坐标/未命中按拍摄日顺次补给当天缺照的站
        val stopsByDay = stops.groupBy { it.dayIndex }
        val leftByDay = HashMap<Int, MutableList<PhotoCandidate>>()
        for (c in leftovers) {
            val t = c.takenAtMs ?: continue
            val day = dayRanges.entries.firstOrNull { (_, r) -> t in r.first until r.second }?.key ?: continue
            leftByDay.getOrPut(day) { ArrayList() } += c
        }
        for ((day, list) in leftByDay) {
            val free = stopsByDay[day].orEmpty().filter { it.stopId !in picks }
            val sorted = list.sortedBy { it.takenAtMs }
            for (i in free.indices) {
                if (i >= sorted.size) break
                picks[free[i].stopId] = sorted[i]
            }
        }
        return picks
    }

    /** 代表分：照片压倒视频（+1e12），同类比像素面积。 */
    private fun rank(c: PhotoCandidate): Double =
        (if (c.kind == MediaKind.Photo) 1e12 else 0.0) + c.areaPx.toDouble()
}

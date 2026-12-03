package com.tripreel.core.domain.media

import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.LatLng

/**
 * 照片→站点自动吸附（决策 Q8）。
 *
 * 规则（保守，宁缺勿错挂）：
 *  1) EXIF 坐标距站 ≤ [radiusKm]（默认 3km）；
 *  2) 若拍摄时间已知且该站有起止时间窗 → 时间须落在 [startMin - padMin, endMin + padMin]；
 *     站没有时间窗时只按距离。
 *  命中多个站取距离最近者；不命中 → 未归类池（用户手动挂站，硬性兜底路径）。
 *
 * 时间均为"当日 0 点起分钟"，调用方负责把跨天时间戳折算到 Day 语境。
 */
data class MatchStop(
    val stopId: String,
    val coord: LatLng,
    val dayIndex: Int,
    val startMinutes: Int?,
    val endMinutes: Int?,
)

data class MatchCandidate(
    val uri: String,
    val exifCoord: LatLng?,
    /** 当日 0 点起分钟；null = EXIF 时间不可用。 */
    val takenMinutesOfDay: Int?,
    /** 与站时间窗比对时允许的容差分钟。 */
    val dayIndexHint: Int? = null,
)

enum class AutoMatch { Attached, Unassigned }

data class MatchResult(val uri: String, val stopId: String?, val decision: AutoMatch)

object MediaMatcher {

    fun match(
        candidate: MatchCandidate,
        stops: List<MatchStop>,
        radiusKm: Double = 3.0,
        padMin: Int = 60,
    ): MatchResult {
        val c = candidate.exifCoord
            ?: return MatchResult(candidate.uri, null, AutoMatch.Unassigned)
        var best: MatchStop? = null
        var bestKm = Double.MAX_VALUE
        for (s in stops) {
            val coord = s.coord
            val d = Geo.haversineKm(c, coord)
            if (d > radiusKm || d >= bestKm) continue
            if (!timeFits(candidate.takenMinutesOfDay, s, padMin)) continue
            best = s
            bestKm = d
        }
        return if (best == null) {
            MatchResult(candidate.uri, null, AutoMatch.Unassigned)
        } else {
            MatchResult(candidate.uri, best.stopId, AutoMatch.Attached)
        }
    }

    private fun timeFits(taken: Int?, s: MatchStop, padMin: Int): Boolean {
        val start = s.startMinutes ?: return true
        val end = s.endMinutes ?: return true
        if (taken == null) return true
        return taken >= start - padMin && taken <= end + padMin
    }
}

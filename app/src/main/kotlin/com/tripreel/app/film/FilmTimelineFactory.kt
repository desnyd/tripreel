package com.tripreel.app.film

import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.film.CameraGrammar
import com.tripreel.core.film.FilmDay
import com.tripreel.core.film.FilmMedia
import com.tripreel.core.film.FilmStop
import com.tripreel.core.film.Timeline
import com.tripreel.core.film.TravelLegInput
import com.tripreel.core.film.buildTripTimeline
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.TransportMode
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.track.PolylineOps

/**
 * TripAggregate → 影片时间轴。规则：
 * - 参与拍摄的站 = 有坐标的站（未校验无坐标的站被剔除并计数，UI 提示）；
 * - 段折线 = planned 实测折线平滑（resample 120 + 滑窗2轮），缺实测退两点直线；
 * - 段里程 = 实测优先，缺则直线距离兜底（字幕不带"实测"口径）；
 * - 媒体按拍摄时间排序挂在站上；未归类池不进片。
 */
object FilmTimelineFactory {

    data class Prepared(
        val timeline: Timeline,
        val mediaUris: Map<String, Pair<String, MediaKind>>,
        val dayPillBySceneKey: Map<String, Int>,
        val skippedStops: Int,
        val usedMedia: Int,
        /** 每站最多 3 条（拍摄时间最早），超出部分不进片——守住 30–90s 成片预算。 */
        val skippedMedia: Int,
        val tripName: String,
        val tripSub: String?,
    )

    fun prepare(
        agg: TripAggregate,
        media: List<com.tripreel.core.model.MediaRef>,
        shortEdgePx: Int,
        pace: Double = 1.0,
        /** 场景微调：用户从影片里移除的媒体（prefs 持久，非破坏——挂载关系不动）。 */
        excludeIds: Set<String> = emptySet(),
        /** 场景微调：站内手动顺序（stopId → 媒体 id 顺序表）。缺省按拍摄时间。 */
        stopOrder: Map<String, List<String>> = emptyMap(),
    ): Prepared? {
        val legBetween = agg.legs.associateBy { it.fromStopId }
        val mediaByStop = HashMap<String, MutableList<FilmMedia>>()
        val mediaUris = HashMap<String, Pair<String, MediaKind>>()
        var skipped = 0
        var used = 0
        var skippedMedia = 0
        val filmDays = ArrayList<FilmDay>()

        for (day in agg.days.sortedBy { it.index }) {
            val dayStops = agg.stops
                .filter { it.dayId == day.id && it.coord != null }
                .sortedBy { it.order }
            if (dayStops.isEmpty()) continue
            skipped += agg.stops.count { it.dayId == day.id && it.coord == null }
            val fStops = dayStops.map { FilmStop(it.id, it.name, it.coord!!) }
            val legs = ArrayList<TravelLegInput>()
            for (i in 0 until fStops.size - 1) {
                val a = dayStops[i]
                val b = dayStops[i + 1]
                val leg = legBetween[a.id]?.take { it.toStopId == b.id }
                // Q17：实拍 GPS 轨迹优先于规划路线（GPX 导入写 actual）
                val geo = leg?.actual?.takeIf { it.points.size >= 2 }
                    ?: leg?.planned?.takeIf { it.points.size >= 2 }
                val path = if (geo != null) PolylineOps.smooth(PolylineOps.resample(geo.points, 120), 2, 3) else listOf(a.coord!!, b.coord!!)
                val dist = geo?.distanceKm ?: Geo.haversineKm(a.coord!!, b.coord!!)
                legs += TravelLegInput(
                    id = leg?.id ?: "syn-${a.id}",
                    mode = leg?.mode ?: TransportMode.Car,
                    distanceKm = dist,
                    durationMin = geo?.durationMin,
                    path = path,
                )
            }
            filmDays += FilmDay(day.index, day.city, fStops, legs)
            fStops.forEach { fs ->
                val manual = stopOrder[fs.id]
                val stopMedia = media
                    .filter { it.stopId == fs.id && it.id !in excludeIds }
                    .let { list ->
                        if (manual == null) list.sortedBy { it.takenAt ?: Long.MAX_VALUE }
                        // 手动顺序优先；表里没有的排后面按拍摄时间兜底
                        else list.sortedWith(
                            compareBy({ manual.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } },
                                { it.takenAt ?: Long.MAX_VALUE }),
                        )
                    }
                skippedMedia += (stopMedia.size - 3).coerceAtLeast(0)
                stopMedia.take(3)
                    .forEach { m ->
                        mediaByStop.getOrPut(fs.id) { ArrayList() } +=
                            FilmMedia(m.id, m.kind, m.durationMs, m.aiCaption)
                        mediaUris[m.id] = m.uri to m.kind
                        used++
                    }
            }
        }
        if (filmDays.isEmpty()) return null

        val dayPill = HashMap<String, Int>()
        for (d in filmDays) {
            d.stops.forEach { dayPill[it.id] = d.index }
            d.legs.forEach { dayPill[it.id] = d.index }
        }
        // 30–90s 成片预算（设计树 Q15）：超预算逐条裁媒体重建，直到达标或无可裁。
        var selection: Map<String, List<FilmMedia>> = mediaByStop
        var timeline = buildTripTimeline(filmDays, selection, shortEdgePx, pace = pace)
        while (timeline.totalMs > BUDGET_MS) {
            val victim = pickTrimCandidate(selection) ?: break
            selection = selection
                .mapValues { (stopId, list) -> if (stopId == victim.first) list.dropLast(1) else list }
                .filterValues { it.isNotEmpty() }
            used--
            skippedMedia++
            timeline = buildTripTimeline(filmDays, selection, shortEdgePx, pace = pace)
        }
        return Prepared(
            timeline, mediaUris, dayPill, skipped, used, skippedMedia,
            tripName = agg.trip.name,
            tripSub = listOfNotNull(agg.trip.origin, agg.trip.destination)
                .filter { it.isNotBlank() }.joinToString(" → ").ifBlank { null },
        )
    }

    /** 预算裁剪候选：优先从媒体最多的站丢最后一条（优先级最低）；全是单条则丢展示时长最长者。
     *  并列按 stopId 除歧（maxByOrNull 取首个=HashMap 迭代序不定，同输入必须同输出）。 */
    private fun pickTrimCandidate(sel: Map<String, List<FilmMedia>>): Pair<String, String>? {
        val multi = sel.entries.filter { it.value.size >= 2 }
        if (multi.isNotEmpty()) {
            val e = multi.sortedWith(compareByDescending<Map.Entry<String, List<FilmMedia>>> { it.value.size }
                .thenBy { it.key }).first()
            return e.key to e.value.last().id
        }
        val single = sel.entries.filter { it.value.size == 1 }
            .sortedWith(compareByDescending<Map.Entry<String, List<FilmMedia>>> { showcaseMs(it.value.first()) }
                .thenBy { it.key }).firstOrNull() ?: return null
        return single.key to single.value.first().id
    }

    private fun showcaseMs(m: FilmMedia): Long =
        if (m.kind == MediaKind.Video) CameraGrammar.videoShowcaseMs(m.durationMs) else CameraGrammar.IMAGE_MS

    private const val BUDGET_MS = 90_000L

    private inline fun <T> T.take(predicate: (T) -> Boolean): T? = if (predicate(this)) this else null
}

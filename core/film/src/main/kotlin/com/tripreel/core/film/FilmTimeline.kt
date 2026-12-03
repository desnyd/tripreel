package com.tripreel.core.film

import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.TransportKind
import com.tripreel.core.model.TransportMode
import com.tripreel.core.track.PolylineOps

/**
 * 虚拟时钟时间轴（ADR-0003，全盘采纳 Travel-Story 镜头语法，Q15）。
 *
 * 铁律：cameraAt/vehicleAt/traveledPathAt 是 t 的纯函数——预览与导出逐帧一致，
 * 永不掉帧错帧（渲染慢就让它慢，逻辑时间不受墙钟影响）。
 *
 * 运镜定律（Travel-Story）：
 *  - bearing 恒 0（锁正北）；pitch 恒 42°
 *  - zoom 按段距推导，使路线跨度约占视口短边 52%；下限 9.2
 *  - >150km 的段不再按段距推 zoom，用固定概览；>800km 切地球投影
 *  - 镜头切段用 jumpCamera（lag=1 精确咬合，不做段间插值）
 */
object CameraGrammar {
    const val INTRO_MS = 2400L
    const val DAY_CARD_MS = 1600L
    const val MEDIA_LEAD_MS = 3800L
    const val IMAGE_MS = 2600L
    const val NO_MEDIA_MS = 2200L
    const val OUTRO_MS = 2600L
    const val GROUND_LEG_MS = 3000L
    const val AIR_LEG_MS = 3200L
    const val VIDEO_CAP_MS = 15_000L
    const val VIDEO_PAD_MS = 500L

    const val PITCH = 42.0
    const val ZOOM_FLOOR = 9.2
    const val ZOOM_STREET = 15.5
    const val ZOOM_LONG_LEG = 7.5
    const val ZOOM_GLOBE = 3.4
    const val LONG_LEG_KM = 150.0
    const val GLOBE_KM = 800.0

    /** 短边占比 52% 定律：路线跨度 viewSpan 映射到短边 52%。 */
    const val SPAN_VIEW_FRACTION = 0.52

    private const val EQUATOR_M = 40_075_016.686
    private const val TILE_PX = 256.0

    fun videoShowcaseMs(videoDurationMs: Long?): Long =
        (videoDurationMs?.coerceAtMost(VIDEO_CAP_MS) ?: VIDEO_CAP_MS) + VIDEO_PAD_MS

    /**
     * 段距 → zoom。km≤0 或超短段给街道级。
     * metersPerPixel(z,lat) = EQUATOR*cos(lat)/(TILE*2^z)；
     * 令 shortEdgePx * mpp = spanM / 0.52 → z = log2(EQUATOR*cos(lat)*shortEdgePx*0.52/(TILE*spanM))
     */
    fun zoomForSpan(spanKm: Double, lat: Double, shortEdgePx: Int): Double {
        if (spanKm <= 0.0) return ZOOM_STREET
        val cosLat = Math.cos(Math.toRadians(lat)).coerceAtLeast(0.05)
        val spanM = spanKm * 1000.0
        val z = Math.log(EQUATOR_M * cosLat * shortEdgePx * SPAN_VIEW_FRACTION / (TILE_PX * spanM)) / Math.log(2.0)
        return z.coerceIn(ZOOM_FLOOR, ZOOM_STREET + 0.5)
    }
}

// ---------- 场景 ----------

sealed interface Scene {
    val durationMs: Long
}

/** 开场：全行程概览。 */
data class IntroScene(override val durationMs: Long = CameraGrammar.INTRO_MS) : Scene

/** 每日标题卡。 */
data class DayCardScene(
    val dayIndex: Int,
    val city: String?,
    val dayCenter: LatLng,
    val daySpanKm: Double,
    override val durationMs: Long = CameraGrammar.DAY_CARD_MS,
) : Scene

/** 媒体前的滑行（上一位置 → 本站）。 */
data class LeadScene(
    val stopId: String,
    val from: LatLng,
    val to: LatLng,
    override val durationMs: Long = CameraGrammar.MEDIA_LEAD_MS,
) : Scene

/** 站点媒体展示（mediaId=null 为无媒体停留占位）。 */
data class ShowcaseScene(
    val stopId: String,
    val name: String,
    val center: LatLng,
    val mediaId: String?,
    val mediaKind: MediaKind?,
    val caption: String?,
    override val durationMs: Long,
) : Scene

/** 段旅行：载具沿 path 行进。 */
data class TravelScene(
    val legId: String,
    val fromName: String,
    val toName: String,
    val mode: TransportMode,
    val distanceKm: Double,
    val durationMin: Double?,
    val path: List<LatLng>,
    override val durationMs: Long,
) : Scene

/** 收尾：回到全行程概览渐隐。 */
data class OutroScene(override val durationMs: Long = CameraGrammar.OUTRO_MS) : Scene

// ---------- 输入 ----------

data class FilmStop(val id: String, val name: String, val coord: LatLng)

data class FilmMedia(val id: String, val kind: MediaKind, val durationMs: Long?, val caption: String?)

/** 一天的素材：stops 已按游览顺序；legs[i] 连接 stops[i]→stops[i+1]（长度=stops-1）。 */
data class FilmDay(val index: Int, val city: String?, val stops: List<FilmStop>, val legs: List<TravelLegInput>)

data class TravelLegInput(
    val id: String,
    val mode: TransportMode,
    val distanceKm: Double,
    val durationMin: Double? = null,
    /** 已平滑的折线（调用方负责 PolylineOps.smooth(resample(...))）；null 时退化为两点直线。 */
    val path: List<LatLng>?,
)

// ---------- 时间轴 ----------

data class CameraState(
    val center: LatLng,
    val zoom: Double,
    val pitch: Double,
    val bearing: Double,
    val globe: Boolean,
)

data class VehicleState(val pos: LatLng, val headingDeg: Double, val kind: TransportKind, val visible: Boolean)

class Timeline internal constructor(
    /** (scene, startMs)。 */
    val scenes: List<Pair<Scene, Long>>,
    val totalMs: Long,
    val overviewCenter: LatLng,
    val overviewSpanKm: Double,
    val shortEdgePx: Int,
) {
    fun sliceAt(tMs: Long): Pair<Scene, Long> {
        val t = tMs.coerceIn(0L, maxOf(totalMs - 1, 0L))
        var last = scenes.first()
        for (s in scenes) {
            if (t < s.second + s.first.durationMs) return s
            last = s
        }
        return last
    }

    fun cameraAt(tMs: Long): CameraState {
        val (scene, start) = sliceAt(tMs)
        val f = ((tMs - start).toDouble() / scene.durationMs).coerceIn(0.0, 1.0)
        return when (scene) {
            is IntroScene, is OutroScene -> CameraState(overviewCenter, zoomOverview(), CameraGrammar.PITCH, 0.0, overviewSpanKm > CameraGrammar.GLOBE_KM)
            is DayCardScene -> CameraState(
                scene.dayCenter,
                zoomFit(scene.daySpanKm, scene.dayCenter.lat),
                CameraGrammar.PITCH, 0.0, scene.daySpanKm > CameraGrammar.GLOBE_KM,
            )
            is LeadScene -> {
                val mid = LatLng((scene.from.lat + scene.to.lat) / 2, (scene.from.lng + scene.to.lng) / 2)
                val span = Geo.haversineKm(scene.from, scene.to)
                val c = LatLng(scene.from.lat + (scene.to.lat - scene.from.lat) * f, scene.from.lng + (scene.to.lng - scene.from.lng) * f)
                CameraState(c, zoomFit(span, mid.lat), CameraGrammar.PITCH, 0.0, span > CameraGrammar.GLOBE_KM)
            }
            is ShowcaseScene -> CameraState(scene.center, CameraGrammar.ZOOM_STREET, CameraGrammar.PITCH, 0.0, false)
            is TravelScene -> {
                val mid = scene.path.getOrNull(scene.path.size / 2) ?: scene.path.first()
                CameraState(
                    mid,
                    if (scene.distanceKm > CameraGrammar.LONG_LEG_KM) {
                        if (scene.distanceKm > CameraGrammar.GLOBE_KM) CameraGrammar.ZOOM_GLOBE else CameraGrammar.ZOOM_LONG_LEG
                    } else {
                        CameraGrammar.zoomForSpan(scene.distanceKm, mid.lat, shortEdgePx)
                    },
                    CameraGrammar.PITCH, 0.0, scene.distanceKm > CameraGrammar.GLOBE_KM,
                )
            }
        }
    }

    fun vehicleAt(tMs: Long): VehicleState {
        val (scene, start) = sliceAt(tMs)
        return when (scene) {
            is TravelScene -> {
                val f = ((tMs - start).toDouble() / scene.durationMs).coerceIn(0.0, 1.0)
                val path = scene.path
                VehicleState(PolylineOps.pointAt(path, f), PolylineOps.bearingAt(path, f), scene.mode.kind, true)
            }
            else -> VehicleState(overviewCenter, 0.0, TransportKind.Road, false)
        }
    }

    /** t 之前已走过的路径（含当前段部分），用于"已旅行"亮线。 */
    fun traveledPathAt(tMs: Long): List<LatLng> {
        if (tMs <= 0) return emptyList()
        val out = ArrayList<LatLng>()
        for ((scene, start) in scenes) {
            val end = start + scene.durationMs
            if (scene !is TravelScene) {
                if (start >= tMs) break
                continue
            }
            if (start >= tMs) break
            val path = scene.path
            if (tMs >= end) {
                path.forEach { if (out.lastOrNull() != it) out += it }
            } else {
                val f = ((tMs - start).toDouble() / scene.durationMs).coerceIn(0.0, 1.0)
                val cum = DoubleArray(path.size)
                for (i in 1 until path.size) cum[i] = cum[i - 1] + Geo.haversineKm(path[i - 1], path[i])
                val target = cum.last() * f
                var k = 0
                while (k < path.size - 2 && cum[k + 1] < target) k++
                for (i in 0..k) if (out.lastOrNull() != path[i]) out += path[i]
                val p = PolylineOps.pointAt(path, f)
                if (out.lastOrNull() != p) out += p
            }
        }
        return out
    }

    private fun zoomOverview(): Double {
        val lat = overviewCenter.lat
        if (overviewSpanKm > CameraGrammar.GLOBE_KM) return CameraGrammar.ZOOM_GLOBE
        if (overviewSpanKm > CameraGrammar.LONG_LEG_KM) return CameraGrammar.ZOOM_LONG_LEG
        return zoomFit(overviewSpanKm, lat)
    }

    private fun zoomFit(spanKm: Double, lat: Double): Double {
        if (spanKm <= 0.0) return CameraGrammar.ZOOM_STREET - 1
        val eff = if (spanKm > CameraGrammar.LONG_LEG_KM) return CameraGrammar.ZOOM_LONG_LEG else spanKm
        return CameraGrammar.zoomForSpan(eff, lat, shortEdgePx)
    }
}

/**
 * 组装时间轴。mediaByStop 决定展示密度；缺媒体不失败（2200ms 站点占位，
 * 这是"EXIF 读不到也要成立"的时间轴级体现）。
 */
fun buildTripTimeline(
    days: List<FilmDay>,
    mediaByStop: Map<String, List<FilmMedia>>,
    shortEdgePx: Int = 1080,
    includeDayCards: Boolean = true,
    /** 节奏倍率：<1 更紧凑（全场景等比缩短），>1 更从容。用户反馈默认偏长。 */
    pace: Double = 1.0,
): Timeline {
    fun sc(ms: Long): Long = (ms * pace).toLong().coerceAtLeast(300L)
    require(days.isNotEmpty()) { "没有可拍摄的行程天" }
    val allCoords = days.flatMap { it.stops }.map { it.coord }

    // 概览：全站点最大两两距离（≤50 站暴力两两足够）
    var maxKm = 0.0
    var center = allCoords.first()
    if (allCoords.size > 1) {
        for (i in allCoords.indices) for (j in (i + 1) until allCoords.size) {
            val d = Geo.haversineKm(allCoords[i], allCoords[j])
            if (d > maxKm) maxKm = d
        }
        val latAvg = allCoords.sumOf { it.lat } / allCoords.size
        val lngAvg = allCoords.sumOf { it.lng } / allCoords.size
        center = LatLng(latAvg, lngAvg)
    } else maxKm = 10.0

    val scenes = ArrayList<Pair<Scene, Long>>()
    var t = 0L
    fun push(s: Scene) {
        scenes += s to t
        t += s.durationMs
    }

    push(IntroScene(durationMs = sc(CameraGrammar.INTRO_MS)))
    var lastPos: LatLng? = null

    for (day in days) {
        if (includeDayCards && days.size > 1) {
            val daySpan = day.stops.run {
                if (size < 2) 5.0 else maxOf(
                    5.0,
                    (0 until size).maxOf { i -> (i + 1 until size).maxOfOrNull { j -> Geo.haversineKm(this[i].coord, this[j].coord) } ?: 5.0 },
                )
            }
            push(
                DayCardScene(
                    dayIndex = day.index,
                    city = day.city,
                    dayCenter = LatLng(day.stops.map { it.coord.lat }.average(), day.stops.map { it.coord.lng }.average()),
                    daySpanKm = daySpan,
                    durationMs = sc(CameraGrammar.DAY_CARD_MS),
                ),
            )
        }
        for ((i, stop) in day.stops.withIndex()) {
            val medias = mediaByStop[stop.id].orEmpty()
            if (medias.isEmpty()) {
                val prev = lastPos
                if (prev != null && Geo.haversineKm(prev, stop.coord) > 0.05) push(LeadScene(stop.id, prev, stop.coord, sc(CameraGrammar.MEDIA_LEAD_MS)))
                push(ShowcaseScene(stop.id, stop.name, stop.coord, null, null, null, sc(CameraGrammar.NO_MEDIA_MS)))
            } else {
                medias.forEachIndexed { mi, m ->
                    val prev = if (mi == 0) lastPos else medias[mi - 1].let { stop.coord }
                    if (mi == 0 && prev != null && Geo.haversineKm(prev, stop.coord) > 0.05) {
                        push(LeadScene(stop.id, prev, stop.coord, sc(CameraGrammar.MEDIA_LEAD_MS)))
                    }
                    val dur = when (m.kind) {
                        MediaKind.Photo -> sc(CameraGrammar.IMAGE_MS)
                        MediaKind.Video -> sc(CameraGrammar.videoShowcaseMs(m.durationMs))
                    }
                    push(ShowcaseScene(stop.id, stop.name, stop.coord, m.id, m.kind, m.caption, dur))
                }
            }
            lastPos = stop.coord
            // 段旅行
            day.legs.getOrNull(i)?.let { leg ->
                val next = day.stops.getOrNull(i + 1) ?: return@let
                val path = leg.path?.takeIf { it.size >= 2 } ?: listOf(stop.coord, next.coord)
                push(
                    TravelScene(
                        legId = leg.id,
                        fromName = stop.name,
                        toName = next.name,
                        mode = leg.mode,
                        distanceKm = leg.distanceKm,
                        durationMin = leg.durationMin,
                        path = path,
                        durationMs = sc(if (leg.mode.kind == TransportKind.Air) CameraGrammar.AIR_LEG_MS else CameraGrammar.GROUND_LEG_MS),
                    ),
                )
                lastPos = next.coord
            }
        }
    }
    push(OutroScene(durationMs = sc(CameraGrammar.OUTRO_MS)))

    return Timeline(scenes, t, center, maxKm, shortEdgePx)
}

/** 把 Timeline 折算为帧数（默认 30fps，向上取整）。 */
fun Timeline.frameCount(fps: Int = 30): Int = ((totalMs * fps + 999) / 1000).toInt()

/** 帧时间戳（ms），第 i 帧 = i*1000/fps，避免整数步长漂移。 */
fun Timeline.frameTimes(fps: Int = 30): List<Long> = (0 until frameCount(fps)).map { it * 1000L / fps }

/** 场景首尾淡入淡出系数（媒体窗弹出不再生硬）；ramp 默认 260ms。 */
fun fadeAlpha(tMs: Long, sceneStartMs: Long, durationMs: Long, rampMs: Long = 260L): Float {
    if (rampMs <= 0 || durationMs <= rampMs * 2) return 1f
    val inMs = tMs - sceneStartMs
    val outMs = sceneStartMs + durationMs - tMs
    return (minOf(inMs, outMs).toFloat() / rampMs).coerceIn(0f, 1f)
}

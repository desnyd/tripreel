package com.tripreel.core.track

import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.TransportMode

/**
 * GPX 轨迹解析（Q10：v1 导入 GPX，App 内录制 v1.5）。
 * 载具分档：优先行程段交通方式；无标注时按移动均速推断
 * （>250≈飞机、150–250≈高铁、40–150≈公路、12–40≈自行车、<12≈步行）。
 */
data class TrackPoint(val coord: LatLng, val eleM: Double? = null, val epochMs: Long? = null)

data class Track(
    val name: String?,
    val points: List<TrackPoint>,
    val distanceKm: Double,
    /** 移动均速 km/h：剔除停留段（段速 < 2km/h）后的距离/时间。无时间戳为 null。 */
    val movingAvgKmh: Double?,
) {
    val durationHours: Double?
        get() {
            val t = points.mapNotNull { it.epochMs }
            if (t.size < 2) return null
            return (t.last() - t.first()) / 3_600_000.0
        }

    /** 无行程标注时的载具推断。 */
    val inferredMode: TransportMode
        get() {
            val v = movingAvgKmh ?: return TransportMode.Car
            return when {
                v > 250.0 -> TransportMode.Flight
                v >= 150.0 -> TransportMode.HighspeedRail
                v >= 40.0 -> TransportMode.Car
                v >= 12.0 -> TransportMode.Bicycle
                else -> TransportMode.Walk
            }
        }
}

object GpxParser {

    /**
     * 解析 GPX（仅取 trk/trkseg/trkpt；忽略 wpt/rte，行后轨迹场景足够）。
     * 抛 IllegalArgumentException 于空轨迹——绝不静默返回空片。
     */
    fun parse(xml: String): Track {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            // 防 XXE：外部实体一律关闭
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val doc = factory.newDocumentBuilder().parse(xml.byteInputStream())
        val name = doc.getElementsByTagName("trk").item(0)
            ?.let { trk ->
                val n = (trk as org.w3c.dom.Element).getElementsByTagName("name").item(0)
                n?.textContent?.trim()?.takeIf { it.isNotEmpty() }
            }

        val pts = ArrayList<TrackPoint>()
        val nodes = doc.getElementsByTagName("trkpt")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as org.w3c.dom.Element
            val lat = el.getAttribute("lat").toDoubleOrNull() ?: continue
            val lng = el.getAttribute("lon").toDoubleOrNull() ?: continue
            var ele: Double? = null
            var ms: Long? = null
            val kids = el.childNodes
            for (k in 0 until kids.length) {
                val c = kids.item(k) as? org.w3c.dom.Element ?: continue
                when (c.tagName) {
                    "ele" -> ele = c.textContent.trim().toDoubleOrNull()
                    "time" -> ms = parseIso(c.textContent.trim())
                }
            }
            pts += TrackPoint(LatLng(lat, lng), ele, ms)
        }
        require(pts.size >= 2) { "GPX 中没有有效轨迹点（找到 ${pts.size} 个）" }

        var dist = 0.0
        var movingMs = 0L
        for (i in 1 until pts.size) {
            val d = Geo.haversineKm(pts[i - 1].coord, pts[i].coord)
            dist += d
            val ta = pts[i - 1].epochMs
            val tb = pts[i].epochMs
            if (ta != null && tb != null && tb > ta) {
                val segKmh = d / ((tb - ta) / 3_600_000.0)
                if (segKmh >= 2.0) movingMs += tb - ta
            }
        }
        val durH = run {
            val t = pts.mapNotNull { it.epochMs }
            if (t.size < 2) null else (t.last() - t.first()) / 3_600_000.0
        }
        return Track(
            name = name,
            points = pts,
            distanceKm = dist,
            movingAvgKmh = if (durH != null && movingMs > 0) dist / (movingMs / 3_600_000.0) else null,
        )
    }

    private fun parseIso(s: String): Long? = try {
        java.time.OffsetDateTime.parse(if (s.endsWith("Z")) s else s + "Z").toInstant().toEpochMilli()
    } catch (e: Exception) {
        try {
            java.time.LocalDateTime.parse(s).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        } catch (e2: Exception) {
            null
        }
    }
}

/** 折线几何工具（Travel-Story 同款：弧长重采样 120 点 + 2 轮滑动平均 R=3）。 */
object PolylineOps {

    /** 弧长等距重采样为 n 点（保起终点）。n<2 时原样返回。 */
    fun resample(points: List<LatLng>, n: Int = 120): List<LatLng> {
        if (points.size < 2 || n < 2) return points
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) cum[i] = cum[i - 1] + Geo.haversineKm(points[i - 1], points[i])
        val total = cum.last()
        if (total <= 0.0) return listOf(points.first(), points.last())
        val out = ArrayList<LatLng>(n)
        var src = 0
        for (s in 0 until n) {
            val target = total * s / (n - 1)
            while (src < points.size - 2 && cum[src + 1] < target) src++
            val segLen = cum[src + 1] - cum[src]
            val t = if (segLen <= 0) 0.0 else (target - cum[src]) / segLen
            val a = points[src]
            val b = points[src + 1]
            out += LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
        }
        return out
    }

    /** 滑动平均平滑（保端点），默认 2 轮 R=3。 */
    fun smooth(points: List<LatLng>, passes: Int = 2, radius: Int = 3): List<LatLng> {
        var cur = points
        repeat(passes) {
            if (cur.size < 3) return@repeat
            val next = ArrayList<LatLng>(cur.size)
            next += cur.first()
            for (i in 1 until cur.size - 1) {
                var lat = 0.0
                var lng = 0.0
                var cnt = 0
                for (k in -radius..radius) {
                    val j = i + k
                    if (j in cur.indices) {
                        lat += cur[j].lat
                        lng += cur[j].lng
                        cnt++
                    }
                }
                next += LatLng(lat / cnt, lng / cnt)
            }
            next += cur.last()
            cur = next
        }
        return cur
    }

    /** 沿折线的弧长分数位置（frac∈[0,1]，线性插值）。 */
    fun pointAt(points: List<LatLng>, frac: Double): LatLng {
        if (points.isEmpty()) throw IllegalArgumentException("空折线")
        if (points.size == 1) return points[0]
        val f = frac.coerceIn(0.0, 1.0)
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) cum[i] = cum[i - 1] + Geo.haversineKm(points[i - 1], points[i])
        val target = cum.last() * f
        var src = 0
        while (src < points.size - 2 && cum[src + 1] < target) src++
        val segLen = cum[src + 1] - cum[src]
        val t = if (segLen <= 0) 0.0 else (target - cum[src]) / segLen
        val a = points[src]
        val b = points[src + 1]
        return LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
    }

    /** 弧长分数处的切线方位角（度，0=正北）。用于载具朝向。 */
    fun bearingAt(points: List<LatLng>, frac: Double): Double {
        if (points.size < 2) return 0.0
        val p = pointAt(points, frac)
        val ahead = pointAt(points, (frac + 0.01).coerceAtMost(1.0))
        val dLng = Math.toRadians(ahead.lng - p.lng)
        val y = Math.sin(dLng) * Math.cos(Math.toRadians(ahead.lat))
        val x = Math.cos(Math.toRadians(p.lat)) * Math.sin(Math.toRadians(ahead.lat)) -
            Math.sin(Math.toRadians(p.lat)) * Math.cos(Math.toRadians(ahead.lat)) * Math.cos(dLng)
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
    }

    /**
     * 按弧长占比列表把折线切成若干段（占比自动归一化）。
     * GPX→Leg.actual 的分配规则：每段行程按实测里程占比吃轨迹，
     * 切点插值且相邻段共享，保证段间视觉首尾相接。
     */
    fun splitByFractions(points: List<LatLng>, fractions: List<Double>): List<List<LatLng>> {
        require(points.size >= 2) { "折线不足两点" }
        require(fractions.isNotEmpty()) { "占比列表为空" }
        val sum = fractions.sum()
        require(sum > 0.0) { "占比全为零" }
        val cuts = mutableListOf<Double>()
        var acc = 0.0
        cuts += 0.0
        for (f in fractions) {
            acc += f / sum
            cuts += acc.coerceAtMost(1.0)
        }
        return (0 until fractions.size).map { i ->
            sliceBetween(points, cuts[i], cuts[i + 1])
        }
    }

    private fun sliceBetween(points: List<LatLng>, fromFrac: Double, toFrac: Double): List<LatLng> {
        val a = pointAt(points, fromFrac)
        val b = pointAt(points, toFrac)
        if (toFrac - fromFrac <= 0.0) return listOf(a)
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) cum[i] = cum[i - 1] + Geo.haversineKm(points[i - 1], points[i])
        val total = cum.last()
        if (total <= 0.0) return listOf(a, b)
        val mid = points.withIndex()
            .filter { (idx, _) -> idx > 0 && idx < points.size - 1 && cum[idx] > total * fromFrac && cum[idx] < total * toFrac }
            .map { it.value }
        return (listOf(a) + mid + listOf(b)).distinct()
    }
}

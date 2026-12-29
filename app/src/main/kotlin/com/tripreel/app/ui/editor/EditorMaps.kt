package com.tripreel.app.ui.editor

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.tripreel.app.di.AppContainer
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.LatLng
import com.tripreel.core.track.Track
import com.tripreel.core.track.TrackPoint
import java.io.File

/**
 * 路书地图版：逐天抓高德静态地图 PNG → dayIndex → data URI。
 * 无坐标站的天跳过（该天回退纯文字）；单站天出单点图（zoom 12）；markers 编号与路书站点顺序一致（上限 9 个）。
 */
internal suspend fun buildDayMaps(container: AppContainer, a: TripAggregate): Map<Int, String> {
    val stopsByDay = a.stops.groupBy { it.dayId }
    val legFrom = a.legs.associateBy { it.fromStopId }
    val out = mutableMapOf<Int, String>()
    for (d in a.days.sortedBy { it.index }) {
        val ds = stopsByDay[d.id].orEmpty().sortedBy { it.order }.mapNotNull { s -> s.coord?.let { s to it } }
        if (ds.isEmpty()) continue
        val gcjPts = ds.map { container.toGcj(it.second) }
        val latMin = gcjPts.minOf { it.lat }; val latMax = gcjPts.maxOf { it.lat }
        val lngMin = gcjPts.minOf { it.lng }; val lngMax = gcjPts.maxOf { it.lng }
        val center = LatLng((latMin + latMax) / 2, (lngMin + lngMax) / 2)
        val zoom = if (ds.size == 1) 12 else {
            val spanM = maxOf(
                Geo.haversineKm(LatLng(latMin, center.lng), LatLng(latMax, center.lng)),
                Geo.haversineKm(LatLng(center.lat, lngMin), LatLng(center.lat, lngMax)),
            ) * 1000.0 * 1.35 // 留 35% 边距
            kotlin.math.log2(156543.03392 * kotlin.math.cos(kotlin.math.PI / 180 * center.lat) * 1024.0 / spanM)
                .toInt().coerceIn(5, 13)
        }
        val markers = gcjPts.take(9).mapIndexed { i, p -> "mid,0xE4572E,${i + 1}:${fmt6(p.lng)},${fmt6(p.lat)}" }
        val paths = mutableListOf<String>()
        for ((s, coord) in ds) {
            val leg = legFrom[s.id] ?: continue
            val pts = (leg.actual?.takeIf { it.points.size >= 2 } ?: leg.planned)?.points ?: continue
            if (Geo.haversineKm(coord, pts.first()) > 0.5) continue // 折线不属于这一站起点
            val dec = decimate(pts, 120).map { container.toGcj(it) }
            if (dec.size >= 2) paths += "4,0x26211A,0.9:" + dec.joinToString(";") { "${fmt6(it.lng)},${fmt6(it.lat)}" }
        }
        val png = softly { container.amap.staticMapPng(center, zoom, markers, paths) } ?: continue
        if (png.size < 200) continue
        out[d.index] = "data:image/png;base64," + android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)
    }
    return out
}

private fun fmt6(v: Double): String = String.format(java.util.Locale.US, "%.6f", v)

/**
 * 旅程回放预览图。GL 地图嵌 AlertDialog 必黑（弹窗窗口 TextureView 拿不到 Surface，
 * 与影片导出白片同根），改高德静态图；无 Key/抓取失败退纸感示意线（纯 Canvas 离线可看）。
 */
@Composable
internal fun WizardPreview(container: AppContainer, tr: Track) {
    var bmp by remember(tr) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(tr) {
        val png = if (container.amapConfigured()) softly { buildWizardPreviewMap(container, tr) } else null
        bmp = png?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) } ?: schematicTrackBitmap(tr)
    }
    val b = bmp
    if (b != null) {
        Image(
            bitmap = b.asImageBitmap(),
            contentDescription = "回放轨迹预览",
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
        )
    } else {
        Box(
            Modifier.fillMaxWidth().height(200.dp).background(Color(0x11000000), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("预览加载中…", style = MaterialTheme.typography.labelMedium) }
    }
}

private suspend fun buildWizardPreviewMap(container: AppContainer, tr: Track): ByteArray? {
    val gcjPts = tr.points.map { container.toGcj(it.coord) }
    if (gcjPts.size < 2) return null
    val latMin = gcjPts.minOf { it.lat }; val latMax = gcjPts.maxOf { it.lat }
    val lngMin = gcjPts.minOf { it.lng }; val lngMax = gcjPts.maxOf { it.lng }
    val center = LatLng((latMin + latMax) / 2, (lngMin + lngMax) / 2)
    val spanM = maxOf(
        Geo.haversineKm(LatLng(latMin, center.lng), LatLng(latMax, center.lng)),
        Geo.haversineKm(LatLng(center.lat, lngMin), LatLng(center.lat, lngMax)),
    ) * 1000.0 * 1.35
    val zoom = kotlin.math.log2(156543.03392 * kotlin.math.cos(kotlin.math.PI / 180 * center.lat) * 1024.0 / spanM)
        .toInt().coerceIn(4, 12)
    val dec = decimate(gcjPts, 100)
    if (dec.size < 2) return null
    val path = "4,0xE4572E,0.9:" + dec.joinToString(";") { "${fmt6(it.lng)},${fmt6(it.lat)}" }
    return softly { container.amap.staticMapPng(center, zoom, emptyList(), listOf(path), "1024*600") }?.takeIf { it.size >= 200 }
}

/** 示意线：等距投影把轨迹画到纸色底上，起点墨点终点橙点，只为确认形状。 */
private fun schematicTrackBitmap(tr: Track): android.graphics.Bitmap {
    val w = 1024
    val h = 600
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    c.drawColor(android.graphics.Color.parseColor("#F6F1E4"))
    val pts = tr.points.map { it.coord }
    val latMin = pts.minOf { it.lat }; val latMax = pts.maxOf { it.lat }
    val lngMin = pts.minOf { it.lng }; val lngMax = pts.maxOf { it.lng }
    val pad = 48f
    val s = minOf(
        (w - 2 * pad) / ((lngMax - lngMin).coerceAtLeast(1e-6)),
        (h - 2 * pad) / ((latMax - latMin).coerceAtLeast(1e-6)),
    ).toFloat()
    val offX = ((w - 2 * pad) - (lngMax - lngMin) * s) / 2
    val offY = ((h - 2 * pad) - (latMax - latMin) * s) / 2
    fun xy(p: LatLng) =
        floatArrayOf((pad + offX + (p.lng - lngMin) * s).toFloat(), (pad + offY + (latMax - p.lat) * s).toFloat())
    val path = android.graphics.Path()
    pts.forEachIndexed { i, p ->
        val a = xy(p)
        if (i == 0) path.moveTo(a[0], a[1]) else path.lineTo(a[0], a[1])
    }
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.parseColor("#E4572E")
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 6f
        strokeJoin = android.graphics.Paint.Join.ROUND
        strokeCap = android.graphics.Paint.Cap.ROUND
    }
    c.drawPath(path, paint)
    paint.style = android.graphics.Paint.Style.FILL
    val f = xy(pts.first())
    val l = xy(pts.last())
    paint.color = android.graphics.Color.parseColor("#26211A")
    c.drawCircle(f[0], f[1], 14f, paint)
    paint.color = android.graphics.Color.parseColor("#E4572E")
    c.drawCircle(l[0], l[1], 14f, paint)
    return bmp
}

/** 海报总览图：全部带坐标站一个框，编号 1..9，实测/规划折线全画。 */
internal suspend fun buildOverviewMap(container: AppContainer, a: TripAggregate): ByteArray? {
    val pts = a.stops.mapNotNull { it.coord }.ifEmpty { return null }
    val gcjPts = pts.map { container.toGcj(it) }
    val latMin = gcjPts.minOf { it.lat }; val latMax = gcjPts.maxOf { it.lat }
    val lngMin = gcjPts.minOf { it.lng }; val lngMax = gcjPts.maxOf { it.lng }
    val center = LatLng((latMin + latMax) / 2, (lngMin + lngMax) / 2)
    val zoom = if (pts.size == 1) 11 else {
        val spanM = maxOf(
            Geo.haversineKm(LatLng(latMin, center.lng), LatLng(latMax, center.lng)),
            Geo.haversineKm(LatLng(center.lat, lngMin), LatLng(center.lat, lngMax)),
        ) * 1000.0 * 1.4
        kotlin.math.log2(156543.03392 * kotlin.math.cos(kotlin.math.PI / 180 * center.lat) * 1024.0 / spanM)
            .toInt().coerceIn(4, 12)
    }
    val markers = gcjPts.take(9).mapIndexed { i, p -> "mid,0xE4572E,${i + 1}:${fmt6(p.lng)},${fmt6(p.lat)}" }
    val paths = a.legs.mapNotNull { leg ->
        val geo = leg.actual?.takeIf { it.points.size >= 2 } ?: leg.planned ?: return@mapNotNull null
        val dec = decimate(geo.points, 100).map { container.toGcj(it) }
        if (dec.size < 2) null else "4,0x26211A,0.9:" + dec.joinToString(";") { "${fmt6(it.lng)},${fmt6(it.lat)}" }
    }
    return softly { container.amap.staticMapPng(center, zoom, markers, paths, "1024*768") }?.takeIf { it.size >= 200 }
}

internal fun sharePoster(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "分享路书海报").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun decimate(pts: List<LatLng>, maxN: Int): List<LatLng> {
    if (pts.size <= maxN) return pts
    val step = pts.size / maxN + 1
    val out = ArrayList<LatLng>(maxN + 2)
    var i = 0
    while (i < pts.size) {
        out += pts[i]
        i += step
    }
    if (out.last() != pts.last()) out += pts.last()
    return out
}

/** 旅程回放向导：按天站序、站间实测>规划路线拼一条完整轨迹（无 GPX 也能让影片沿真实线走）。 */
internal fun buildWizardTrack(a: TripAggregate): Track? {
    val stopsByDay = a.stops.groupBy { it.dayId }
    val legBetween = a.legs.associateBy { it.fromStopId }
    val pts = ArrayList<TrackPoint>()
    for (day in a.days.sortedBy { it.index }) {
        val ds = stopsByDay[day.id].orEmpty().sortedBy { it.order }.filter { it.coord != null }
        for (i in ds.indices) {
            pts += TrackPoint(ds[i].coord!!)
            if (i < ds.size - 1) {
                val leg = legBetween[ds[i].id]?.takeIf { it.toStopId == ds[i + 1].id }
                val geo = leg?.actual?.takeIf { it.points.size >= 2 } ?: leg?.planned?.takeIf { it.points.size >= 2 }
                geo?.points?.forEach { pts += TrackPoint(it) }
            }
        }
    }
    if (pts.size < 2) return null
    val dist = pts.zipWithNext { x, y -> Geo.haversineKm(x.coord, y.coord) }.sum()
    return Track(name = "旅程回放", points = pts, distanceKm = dist, movingAvgKmh = null)
}

internal fun shareRoadbook(context: Context, tripId: String, html: String) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val file = File(dir, "roadbook-$tripId.html")
    file.writeText(html)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/html"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "分享路书").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

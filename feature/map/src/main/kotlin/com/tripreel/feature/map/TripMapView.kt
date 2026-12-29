package com.tripreel.feature.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.DisplayMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tripreel.core.model.LatLng
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * 行程地图（ADR-0002）：MapLibre GL 渲染 + 高德栅格瓦片。坐标出口统一 GCJ 转换。
 * 编号圆点 = 站点顺序；折线 = 实测路径（无实测退化为直线，调用方决定退化与标注）。
 */
data class StopMarker(
    val number: Int,
    val name: String,
    val coord: LatLng,
    val id: String = "",
    val label: String = number.toString(),
    val color: String = "#E4572E",
)

/** 高德栅格中文底图（导出/预览共用；MapLibre 走 WGS84 数学，瓦片内容是 GCJ，坐标系在喂数据处转换）。 */
const val AMAP_STYLE_JSON = """
{"version":8,
 "sources":{"amap":{"type":"raster",
   "tiles":[
     "https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
     "https://webrd02.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
     "https://webrd03.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
     "https://webrd04.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}"],
   "tileSize":256,"minzoom":3,"maxzoom":18}},
 "layers":[{"id":"amap-raster","type":"raster","source":"amap"}]}
"""

@Composable
fun TripMapView(
    markers: List<StopMarker>,
    routes: List<List<LatLng>>,
    toGcj: (LatLng) -> LatLng,
    modifier: Modifier = Modifier,
    onMarkerClick: (StopMarker) -> Unit = {},
) {
    val context = LocalContext.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).also { it.onCreate(null) } // 必须：maplibreMap 仅在 onCreate 创建，否则 getMapAsync 永不回调
    }
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }

    AndroidView(factory = { mapView }, modifier = modifier)

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        // 两条路径都可能让地图销毁：Activity 的 ON_DESTROY，以及页面被 Compose 移除（onDispose，
        // 此时 Activity 往往仍是 STARTED，不补 onStop 会漏掉）。重复 onDestroy 会崩/泄漏，
        // 所以用标志位保证 onStop / onDestroy 各只调一次，且销毁前一定先 stop。
        var started = false
        var destroyed = false
        fun stop() {
            if (started) { started = false; mapView.onStop() }
        }
        fun destroy() {
            stop()
            if (!destroyed) { destroyed = true; mapView.onDestroy() }
        }
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!started && !destroyed) { started = true; mapView.onStart() }
                Lifecycle.Event.ON_STOP -> stop()
                Lifecycle.Event.ON_DESTROY -> destroy()
                else -> Unit
            }
        }
        // 已处于 STARTED 的 owner 加观察者时，LifecycleRegistry 会补发 ON_START，无需手动 start
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            destroy()
        }
    }

    val latestMarkers by rememberUpdatedState(markers)
    val latestClick by rememberUpdatedState(onMarkerClick)
    LaunchedEffect(Unit) {
        val map = suspendCancellableCoroutine { cont ->
            mapView.getMapAsync { m -> cont.resume(m, null) }
        }
        mapLibreMap = map
        map.addOnMapClickListener { at ->
            val p = map.projection.toScreenLocation(at)
            val r = 12 * context.resources.displayMetrics.density // 手指比圆点粗，四周放宽一圈
            val hit = map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), "stop-dots", "stop-names")
                .firstNotNullOfOrNull { f -> latestMarkers.getOrNull(f.getNumberProperty("index").toInt()) }
            hit?.let { latestClick(it) }
            hit != null
        }
        map.setStyle(org.maplibre.android.maps.Style.Builder().fromJson(AMAP_STYLE_JSON)) { style ->
            if (style != null) styleReady = true
        }
    }

    LaunchedEffect(styleReady, markers, routes) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        renderTrip(map, markers, routes, toGcj, context.resources.displayMetrics)
    }
}

private val INK = "#26211A"
private val PAPER = "#F6F1E4"

private fun renderTrip(
    map: MapLibreMap,
    markers: List<StopMarker>,
    routes: List<List<LatLng>>,
    toGcj: (LatLng) -> LatLng,
    metrics: DisplayMetrics,
) {
    val style = map.style ?: return
    // 幂等重建
    listOf("stop-dots", "stop-names", "route-line").forEach { id ->
        if (style.getLayer(id) != null) style.removeLayer(id)
    }
    listOf("stops", "route-src").forEach { id ->
        if (style.getSourceAs<GeoJsonSource>(id) != null) style.removeSource(id)
    }
    if (markers.isEmpty()) return

    val routeFeatures = routes.filter { it.size >= 2 }
        .map { line -> Feature.fromGeometry(LineString.fromLngLats(line.map { p -> val g = toGcj(p); Point.fromLngLat(g.lng, g.lat) })) }
    style.addSource(GeoJsonSource("route-src", FeatureCollection.fromFeatures(routeFeatures)))
    style.addLayer(
        LineLayer("route-line", "route-src").withProperties(
            PropertyFactory.lineColor(INK),
            PropertyFactory.lineWidth(3f),
            PropertyFactory.lineOpacity(0.85f),
        ),
    )

    // 编号和地名都画成图片：底图样式没有字体源，用 textField 什么都显示不出来
    val stopFeatures = markers.mapIndexed { i, m ->
        val g = toGcj(m.coord)
        val dot = "dot-${m.color}-${m.label}"
        val name = "name-${m.name}"
        style.addImage(dot, dotBitmap(m.label, m.color, metrics))
        style.addImage(name, nameBitmap(m.name, metrics))
        Feature.fromGeometry(Point.fromLngLat(g.lng, g.lat)).apply {
            addNumberProperty("index", i)
            addStringProperty("dot", dot)
            addStringProperty("name", name)
        }
    }
    style.addSource(GeoJsonSource("stops", FeatureCollection.fromFeatures(stopFeatures)))
    style.addLayer(
        SymbolLayer("stop-names", "stops").withProperties(
            PropertyFactory.iconImage(Expression.get("name")),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_TOP),
            PropertyFactory.iconOffset(arrayOf(0f, 15f)), // 挤在一起时地名自动让位，放大再出来
        ),
    )
    style.addLayer(
        SymbolLayer("stop-dots", "stops").withProperties(
            PropertyFactory.iconImage(Expression.get("dot")),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ),
    )

    // 视野包住全部站点。LatLngBounds.build() 要求至少 2 个不同的点，否则抛 InvalidLatLngBoundsException
    // （只有 1 个站、或全部站同坐标时必闪退）——这种情况改成直接定位到该点。
    val points = markers
        .map { m -> toGcj(m.coord).let { g -> org.maplibre.android.geometry.LatLng(g.lat, g.lng) } }
        .distinct()
    if (points.size < 2) {
        map.easeCamera(CameraUpdateFactory.newLatLngZoom(points.first(), 11.0), 600)
    } else {
        val bounds = LatLngBounds.Builder()
        points.forEach { bounds.include(it) }
        map.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 120), 600)
    }
}

private fun dotBitmap(label: String, color: String, dm: DisplayMetrics): Bitmap {
    val size = (30 * dm.density).toInt()
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { density = dm.densityDpi }
    val c = Canvas(bmp)
    val mid = size / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = Color.parseColor(PAPER)
    c.drawCircle(mid, mid, mid, paint)
    paint.color = Color.parseColor(color)
    c.drawCircle(mid, mid, mid - 2 * dm.density, paint)
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.CENTER
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textSize = 13 * dm.density
    c.drawText(label, mid, mid - (paint.ascent() + paint.descent()) / 2, paint)
    return bmp
}

private fun nameBitmap(name: String, dm: DisplayMetrics): Bitmap {
    val text = if (name.length > 10) name.take(9) + "…" else name
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * dm.density; typeface = Typeface.DEFAULT_BOLD }
    val pad = 3 * dm.density
    val w = (paint.measureText(text) + pad * 2).toInt().coerceAtLeast(1)
    val h = (paint.descent() - paint.ascent() + pad * 2).toInt()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { density = dm.densityDpi }
    val c = Canvas(bmp)
    val y = pad - paint.ascent()
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 3 * dm.density
    paint.strokeJoin = Paint.Join.ROUND
    paint.color = Color.WHITE
    c.drawText(text, pad, y, paint)
    paint.style = Paint.Style.FILL
    paint.color = Color.parseColor(INK)
    c.drawText(text, pad, y, paint)
    return bmp
}

package com.tripreel.feature.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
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
data class StopMarker(val number: Int, val name: String, val coord: LatLng)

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

    LaunchedEffect(Unit) {
        val map = suspendCancellableCoroutine { cont ->
            mapView.getMapAsync { m -> cont.resume(m, null) }
        }
        mapLibreMap = map
        map.setStyle(org.maplibre.android.maps.Style.Builder().fromJson(AMAP_STYLE_JSON)) { style ->
            if (style != null) styleReady = true
        }
    }

    LaunchedEffect(styleReady, markers, routes) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        renderTrip(map, markers, routes, toGcj)
    }
}

private val INK = "#26211A"
private val ACCENT = "#E4572E"
private val PAPER = "#F6F1E4"

private fun renderTrip(
    map: MapLibreMap,
    markers: List<StopMarker>,
    routes: List<List<LatLng>>,
    toGcj: (LatLng) -> LatLng,
) {
    val style = map.style ?: return
    // 幂等重建
    listOf("stop-labels", "stop-circles", "route-line").forEach { id ->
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

    val stopFeatures = markers.map { m ->
        val g = toGcj(m.coord)
        Feature.fromGeometry(Point.fromLngLat(g.lng, g.lat)).apply {
            addStringProperty("num", m.number.toString())
        }
    }
    style.addSource(GeoJsonSource("stops", FeatureCollection.fromFeatures(stopFeatures)))
    style.addLayer(
        CircleLayer("stop-circles", "stops").withProperties(
            PropertyFactory.circleColor(ACCENT),
            PropertyFactory.circleRadius(13f),
            PropertyFactory.circleStrokeColor(PAPER),
            PropertyFactory.circleStrokeWidth(2f),
        ),
    )
    style.addLayer(
        SymbolLayer("stop-labels", "stops").withProperties(
            PropertyFactory.textField("{num}"),
            PropertyFactory.textSize(11f),
            PropertyFactory.textColor("#FFFFFF"),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true),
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

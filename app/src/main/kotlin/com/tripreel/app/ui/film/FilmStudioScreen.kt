package com.tripreel.app.ui.film

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import android.content.Context
import android.view.View
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.tripreel.app.di.AppContainer
import com.tripreel.app.film.FilmTimelineFactory
import com.tripreel.app.film.FilmTuning
import com.tripreel.app.film.MediaFrames
import com.tripreel.core.amap.CoordTransform
import com.tripreel.core.data.repo.TripSettings
import com.tripreel.core.domain.checkup.RoadbookNumbers
import com.tripreel.core.film.DayCardScene
import com.tripreel.core.film.FilmOverlay
import com.tripreel.core.film.IntroScene
import com.tripreel.core.film.LeadScene
import com.tripreel.core.film.OutroScene
import com.tripreel.core.film.ShowcaseScene
import com.tripreel.core.film.Timeline
import com.tripreel.core.film.TravelScene
import com.tripreel.core.film.fadeAlpha
import com.tripreel.feature.map.AMAP_STYLE_JSON
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilmStudioScreen(tripId: String, container: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val agg by remember(tripId) { container.repo.watchAggregate(tripId) }.collectAsState(initial = null)
    // remember：watchXxx() 每次调用都是新 Flow，不包就会每次重组重订阅
    val media by remember(tripId) { container.repo.watchMedia(tripId) }.collectAsState(initial = emptyList())
    val settings by remember(tripId) { container.repo.watchSettings(tripId) }.collectAsState(initial = TripSettings())
    // 场景微调：移出/站内顺序随行程存库（非破坏，挂载关系不动），字幕直接改库
    val excludeIds = remember(settings) { FilmTuning.excluded(settings) }
    val stopOrder = remember(settings) { FilmTuning.order(settings) }
    val options = remember { FilmOptions() }
    var showTuning by remember { mutableStateOf(false) }
    var captionTarget by remember { mutableStateOf<com.tripreel.core.model.MediaRef?>(null) }

    val prepared = remember(agg, media, options.pace, excludeIds, stopOrder) {
        agg?.let { runCatching { FilmTimelineFactory.prepare(it, media, 1080, options.pace, excludeIds, stopOrder) }.getOrNull() }
    }
    fun tune(change: (TripSettings) -> TripSettings) {
        container.appScope.launch { container.repo.updateSettings(tripId, change) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("旅行影片") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { pad ->
        val a = agg
        if (a == null || prepared == null) {
            Text(
                if (a == null) "加载中…" else "还不能成片：至少需要一个已定位的地点。去「行前」给地点定位，再到「回忆」挂照片。",
                modifier = Modifier.padding(pad).padding(24.dp),
            )
            return@Scaffold
        }
        FilmWorkbench(
            exportKey = tripId,
            trip = a.trip,
            prepared = prepared,
            options = options,
            container = container,
            note = listOfNotNull(
                "还没有挂照片，会生成纯路线影片".takeIf { prepared.usedMedia == 0 },
                "${prepared.skippedStops} 个没定位的地点不会出现".takeIf { prepared.skippedStops > 0 },
                "每站最多放 3 张，另有 ${prepared.skippedMedia} 张没用上".takeIf { prepared.skippedMedia > 0 },
                "影片偏长，可在「高级」里移出几张照片".takeIf { prepared.timeline.totalMs > 120_000 },
            ).joinToString("；").ifEmpty { null },
            onTuning = { showTuning = true },
            modifier = Modifier.padding(pad),
        )
    }

    // ---- 场景微调面板：移出/放回、站内置首、点文字改字幕 ----
    if (showTuning && agg != null) {
        val a = agg!!
        val dayIdxByStop = a.stops.associate { st ->
            st.id to (a.days.firstOrNull { it.id == st.dayId }?.index ?: 0)
        }
        val stopById = a.stops.associateBy { it.id }
        val stopsWithMedia = media.mapNotNull { it.stopId }.distinct()
            .mapNotNull { stopById[it] }
            .sortedWith(compareBy({ dayIdxByStop[it.id] ?: 0 }, { it.order }))
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = { showTuning = false },
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
                item {
                    Text(
                        "每站最多 3 条入片。「移出」只影响影片不动挂载；点字幕文字可改文案。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                stopsWithMedia.forEach { s ->
                    val manual = stopOrder[s.id]
                    val list = effectiveMediaOrder(media.filter { it.stopId == s.id }, manual)
                    val inFilm = list.count { it.id !in excludeIds }
                    item(key = "h-${s.id}") {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "DAY ${dayIdxByStop[s.id] ?: 0} · ${s.name}",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text("$inFilm 入片", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(list, key = { it.id }) { m ->
                        val excluded = m.id in excludeIds
                        Row(
                            Modifier.fillMaxWidth().alpha(if (excluded) 0.4f else 1f).padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MediaThumb(m.uri, m.kind)
                            Spacer(Modifier.width(10.dp))
                            Column(
                                Modifier.weight(1f).clickable { captionTarget = m },
                            ) {
                                Text(
                                    m.aiCaption?.takeIf { it.isNotBlank() } ?: lastUriSegment(m.uri),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    if (excluded) "已移出影片" else "在片中 · 点文字改字幕",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!excluded && inFilm > 1) {
                                TextButton(onClick = {
                                    val cur = effectiveMediaOrder(
                                        media.filter { it.stopId == s.id && it.id !in excludeIds },
                                        stopOrder[s.id],
                                    )
                                    val ids = listOf(m.id) + cur.filter { it.id != m.id }.map { it.id }
                                    tune { FilmTuning.withOrder(it, s.id, ids) }
                                }) { Text("置首") }
                            }
                            TextButton(onClick = {
                                tune { FilmTuning.toggle(it, m.id) }
                            }) { Text(if (excluded) "放回" else "移出") }
                        }
                    }
                }
                if (stopsWithMedia.isEmpty()) {
                    item { Text("还没有挂到站点的照片/视频。", modifier = Modifier.padding(vertical = 16.dp)) }
                }
            }
        }
    }

    captionTarget?.let { m ->
        var draft by remember(m.id) { mutableStateOf(m.aiCaption ?: "") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { captionTarget = null },
            title = { Text("改字幕") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("留空 = 不显示字幕") },
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        runCatching { container.repo.updateMediaCaption(tripId, m, draft.trim().ifBlank { null }) }
                    }
                    captionTarget = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { captionTarget = null }) { Text("取消") } },
        )
    }
}

/** 与 FilmTimelineFactory 同口径：手动顺序优先，表外按拍摄时间兜底。 */
private fun effectiveMediaOrder(list: List<com.tripreel.core.model.MediaRef>, manual: List<String>?): List<com.tripreel.core.model.MediaRef> =
    if (manual == null) list.sortedBy { it.takenAt ?: Long.MAX_VALUE }
    else list.sortedWith(
        compareBy({ manual.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.takenAt ?: Long.MAX_VALUE }),
    )

private fun lastUriSegment(uri: String): String = uri.substringAfterLast('/').substringAfterLast('%').take(28)

/** 微调面板缩略图：MediaBitmap 带 EXIF 转正，读不到回落 emoji。 */
@Composable
private fun MediaThumb(uri: String, kind: com.tripreel.core.model.MediaKind) {
    val ctx = LocalContext.current
    val bmp by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, uri) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.tripreel.core.media.MediaBitmap.decodeScaled(ctx, android.net.Uri.parse(uri), 220) }.getOrNull()
        }
    }
    Box(
        Modifier.width(52.dp).height(52.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let {
            androidx.compose.foundation.Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } ?: Text(if (kind == com.tripreel.core.model.MediaKind.Video) "🎬" else "🖼️")
    }
}

/** 预览舞台：屏内 MapView（虚拟时钟驱动相机）+ 同一份 FilmOverlay 绘制，预览=导出。 */
@Composable
internal fun FilmPreview(
    timeline: Timeline,
    prepared: FilmTimelineFactory.Prepared,
    container: AppContainer,
    portrait: Boolean,
    playing: Boolean,
    tMs: Long,
    onTick: (Long) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    org.maplibre.android.MapLibre.getInstance(context)
    var map by remember { mutableStateOf<org.maplibre.android.maps.MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var mapTimedOut by remember { mutableStateOf(false) }
    LaunchedEffect(styleReady) {
        if (!styleReady) {
            delay(8000)
            if (!styleReady) mapTimedOut = true
        }
    }
    var mapViewRef by remember { mutableStateOf<org.maplibre.android.maps.MapView?>(null) }
    var vehiclePt by remember { mutableStateOf<PointF?>(null) }
    val mediaFrames = remember { MediaFrames(context) }
    DisposableEffect(Unit) {
        onDispose { mediaFrames.close() }
    }

    Box(
        modifier.aspectRatio(if (portrait) 9f / 16f else 16f / 9f)
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { ctx ->
                org.maplibre.android.maps.MapView(ctx).also { mv ->
                    mapViewRef = mv
                    mv.getMapAsync { m ->
                        map = m
                        m.uiSettings.apply {
                            isLogoEnabled = false; isAttributionEnabled = false; isCompassEnabled = false
                        }
                        m.setStyle(org.maplibre.android.maps.Style.Builder().fromJson(AMAP_STYLE_JSON)) { st ->
                            val allPaths = timeline.scenes.mapNotNull { (s, _) ->
                                // geojson LineString 要 org.maplibre.geojson.Point（不是引擎 LatLng，v11 坑）
                                (s as? TravelScene)?.path?.map { org.maplibre.geojson.Point.fromLngLat(it.lng, it.lat) }
                            }.filter { it.size >= 2 }
                            st.addSource(
                                org.maplibre.android.style.sources.GeoJsonSource(
                                    "routes-src",
                                    org.maplibre.geojson.FeatureCollection.fromFeatures(
                                        allPaths.map {
                                            org.maplibre.geojson.Feature.fromGeometry(
                                                org.maplibre.geojson.LineString.fromLngLats(it),
                                            )
                                        },
                                    ),
                                ),
                            )
                            st.addLayer(
                                org.maplibre.android.style.layers.LineLayer("routes", "routes-src").withProperties(
                                    org.maplibre.android.style.layers.PropertyFactory.lineColor(FilmOverlay.INK),
                                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(2.5f),
                                    org.maplibre.android.style.layers.PropertyFactory.lineOpacity(0.5f),
                                ),
                            )
                            st.addSource(
                                org.maplibre.android.style.sources.GeoJsonSource(
                                    "traveled-src",
                                    org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList()),
                                ),
                            )
                            st.addLayer(
                                org.maplibre.android.style.layers.LineLayer("traveled", "traveled-src").withProperties(
                                    org.maplibre.android.style.layers.PropertyFactory.lineColor(FilmOverlay.ACCENT),
                                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(4.5f),
                                    org.maplibre.android.style.layers.PropertyFactory.lineOpacity(0.95f),
                                ),
                            )
                            styleReady = true
                        }
                    }
                    mv.post { runCatching { mv.onCreate(null); mv.onStart(); mv.onResume() } } // onCreate 必须最先：maplibreMap 仅在 onCreate 创建，否则 getMapAsync 永不回调
                }
            },
            modifier = Modifier.matchParentSize(),
        )
        // 虚拟时钟
        LaunchedEffect(playing, styleReady, timeline) {
            if (!styleReady) return@LaunchedEffect
            if (playing) {
                // 时钟必须走局部变量：参数 tMs 是启动瞬间的快照，读它 = 永远 0+33 原地踏步（真机实测）
                var t = tMs
                while (isActive) {
                    t = if (t + 33 >= timeline.totalMs) 0L else t + 33
                    onTick(t)
                    delay(33)
                }
            }
        }
        LaunchedEffect(tMs, styleReady) {
            val m = map ?: return@LaunchedEffect
            // P1-4：当前场景若是视频，抽帧挪 IO（叠加层只读就绪帧）
            if (prepared != null) {
                val (sc, scStart) = timeline.sliceAt(tMs)
                if (sc is ShowcaseScene && sc.mediaKind == com.tripreel.core.model.MediaKind.Video) {
                    sc.mediaId?.let { mid ->
                        prepared.mediaUris[mid]?.let { (uri, _) -> mediaFrames.prefetchVideo(uri, tMs - scStart) }
                    }
                }
            }
            val cam = timeline.cameraAt(tMs)
            val gcj = CoordTransform.wgs84ToGcj02(cam.center)
            m.setCameraPosition(
                org.maplibre.android.camera.CameraPosition.Builder()
                    .target(org.maplibre.android.geometry.LatLng(gcj.lat, gcj.lng))
                    .zoom(cam.zoom).tilt(cam.pitch).bearing(0.0).build(),
            )
            val trav = timeline.traveledPathAt(tMs)
            if (trav.size >= 2) {
                m.style?.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>("traveled-src")
                    ?.setGeoJson(
                        org.maplibre.geojson.FeatureCollection.fromFeatures(
                            listOf(
                                org.maplibre.geojson.Feature.fromGeometry(
                                    org.maplibre.geojson.LineString.fromLngLats(
                                        trav.map {
                                            val g = CoordTransform.wgs84ToGcj02(it)
                                            org.maplibre.geojson.Point.fromLngLat(g.lng, g.lat)
                                        },
                                    ),
                                ),
                            ),
                        ),
                    )
            }
            val veh = timeline.vehicleAt(tMs)
            vehiclePt = if (veh.visible) {
                val g = CoordTransform.wgs84ToGcj02(veh.pos)
                runCatching {
                    m.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(g.lat, g.lng))
                }.getOrNull()
            } else {
                null
            }
        }
        DisposableEffect(Unit) {
            onDispose {
                mapViewRef?.let {
                    runCatching { it.onStop() }
                    runCatching { it.onDestroy() }
                }
                mapViewRef = null
            }
        }
        // 叠加层（与导出同一渲染器）：裸 android View，规避 Compose Canvas nativeCanvas 扩展解析坑
        AndroidView(
            factory = { c -> OverlayView(c) },
            update = { v ->
                val m = map
                v.frame = if (styleReady && m != null && prepared != null) {
                    buildPreviewFrame(timeline, prepared, mediaFrames, tMs, vehiclePt, m)
                } else {
                    null
                }
                v.invalidate()
            },
            modifier = Modifier.matchParentSize(),
        )
        if (mapTimedOut) {
            Text(
                "地图初始化失败：手机可能连不上高德瓦片（检查网络/WiFi 隔离）。",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
        }
    }
}

/** 承载 FilmOverlay 的 android View（onDraw 拿到的就是 android.graphics.Canvas）。 */
private class OverlayView(context: Context) : View(context) {
    var frame: FilmOverlay.Frame? = null

    override fun onDraw(canvas: android.graphics.Canvas) {
        frame?.let { FilmOverlay.draw(canvas, width, height, it) }
    }
}

private fun buildPreviewFrame(
    timeline: Timeline,
    prepared: FilmTimelineFactory.Prepared,
    media: MediaFrames,
    tMs: Long,
    vehiclePt: PointF?,
    map: org.maplibre.android.maps.MapLibreMap,
): FilmOverlay.Frame {
    val (scene, sceneStart) = timeline.sliceAt(tMs)
    val dayPill = when (scene) {
        is ShowcaseScene -> prepared.dayPillBySceneKey[scene.stopId]
        is TravelScene -> prepared.dayPillBySceneKey[scene.legId]
        is LeadScene -> prepared.dayPillBySceneKey[scene.stopId]
        else -> null
    }?.let { "DAY $it" }
    val veh = timeline.vehicleAt(tMs)
    return when (scene) {
        is IntroScene -> FilmOverlay.Frame(title = prepared.tripName, subtitle = prepared.tripSub)
        is DayCardScene -> FilmOverlay.Frame(title = "DAY ${scene.dayIndex}", subtitle = scene.city?.takeIf { it.isNotBlank() })
        is LeadScene -> FilmOverlay.Frame(dayPill = dayPill)
        is ShowcaseScene -> {
            val elapsed = tMs - sceneStart
            FilmOverlay.Frame(
                dayPill = dayPill,
                caption = scene.name,
                captionSub = scene.caption,
                kenBurns = if (scene.mediaKind == com.tripreel.core.model.MediaKind.Photo && scene.durationMs > 0) elapsed.toFloat() / scene.durationMs else -1f,
                mediaAlpha = fadeAlpha(tMs, sceneStart, scene.durationMs),
                media = scene.mediaId?.let { id ->
                    scene.mediaKind?.let { kind ->
                        prepared.mediaUris[id]?.let { (uri, _) ->
                            // P1-4：视频帧由 LaunchedEffect 在 IO 线程预取，这里只读就绪帧
                            if (kind == com.tripreel.core.model.MediaKind.Video) media.peekVideoFrame()
                            else media.frameAt(id, kind, uri, elapsed)
                        }
                    }
                },
            )
        }
        is TravelScene -> FilmOverlay.Frame(
            dayPill = dayPill,
            caption = "${scene.fromName} → ${scene.toName}",
            captionSub = listOfNotNull(
                scene.mode.label,
                RoadbookNumbers.km(scene.distanceKm).takeIf { scene.distanceKm > 0.5 },
            ).joinToString(" · ").ifBlank { null },
            vehicleScreenX = vehiclePt?.x?.takeIf { veh.visible },
            vehicleScreenY = vehiclePt?.y?.takeIf { veh.visible },
            vehicleHeadingDeg = veh.headingDeg.toFloat().takeIf { veh.visible },
            vehicleMode = scene.mode.takeIf { veh.visible },
            vehicleBob = kotlin.math.sin(tMs * Math.PI / 320.0).toFloat().takeIf { veh.visible } ?: 0f,
        )
        is OutroScene -> FilmOverlay.Frame(title = "完", subtitle = "TripReel · ${prepared.tripName}")
    }
}

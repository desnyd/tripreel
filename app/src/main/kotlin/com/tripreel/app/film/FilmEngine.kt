package com.tripreel.app.film

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.first
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import com.tripreel.core.amap.CoordTransform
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
import com.tripreel.core.film.encode.BgmMixer
import com.tripreel.core.film.encode.FilmEncoder
import com.tripreel.core.film.frameCount
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.Trip
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

/** 媒体取帧：照片解码缓存（短边~1100），视频 MediaMetadataRetriever 按 elapsed 抽帧。 */
class MediaFrames(context: Context) : AutoCloseable {
    private val appCtx = context.applicationContext
    private val photoCache = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 6
    }
    private val retriever = MediaMetadataRetriever()
    private var loadedUri: String? = null

    /** elapsedMs 相对媒体展示段起点（调用方已减 MEDIA_LEAD）。 */
    fun frameAt(mediaId: String, kind: MediaKind, uri: String, elapsedMs: Long): Bitmap? =
        runCatching {
            if (kind == MediaKind.Photo) {
                photoCache.getOrPut(mediaId) { decodeScaled(Uri.parse(uri), 1100) ?: error("decode") }
            } else {
                if (loadedUri != uri) {
                    retriever.setDataSource(appCtx, Uri.parse(uri))
                    loadedUri = uri
                }
                retriever.getFrameAtTime(max(0, elapsedMs) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?.let { com.tripreel.core.media.MediaBitmap.applyVideoRotation(retriever, it) }
            }
        }.getOrNull()

    /** 解码照片并按 EXIF orientation 修正方向（竖拍照片不再躺倒）。 */
    fun decodeScaled(uri: Uri, maxEdge: Int): Bitmap? =
        com.tripreel.core.media.MediaBitmap.decodeScaled(appCtx, uri, maxEdge)

    // P1-4 预览抽帧：IO 线程抽，主线程只读最新就绪帧（可能滞后一拍，OPTION_CLOSEST 观感几乎一致）
    private val ioMutex = kotlinx.coroutines.sync.Mutex()
    private var peekFrame: Bitmap? = null
    private var peekKey: String? = null

    suspend fun prefetchVideo(uri: String, elapsedMs: Long) {
        val key = "$uri|${elapsedMs / 200}"
        if (peekKey == key) return
        ioMutex.withLock {
            if (peekKey == key) return@withLock
            runCatching {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    if (loadedUri != uri) {
                        retriever.setDataSource(appCtx, Uri.parse(uri))
                        loadedUri = uri
                    }
                    retriever.getFrameAtTime(max(0, elapsedMs) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?.let { com.tripreel.core.media.MediaBitmap.applyVideoRotation(retriever, it) }
                }
            }.getOrNull()?.let { peekFrame = it; peekKey = key }
        }
    }

    fun peekVideoFrame(): Bitmap? = peekFrame

    override fun close() {
        runCatching { retriever.release() }
        photoCache.clear()
    }
}

/**
 * 成片引擎（ADR-0007 路线 C）：导出尺寸的 MapView 挂 DecorView 底层（边界内参与绘制才有 surface），
 * WHEN_DIRTY 渲染 + 逐帧监听捕获：setCamera → triggerRepaint → 等一帧回调 → TextureView.getBitmap
 * → 叠 FilmOverlay → MediaCodec。
 * 循环必须跑在 Dispatchers.Default（内部 latch 等主线程）；pts 由编码器按帧序号合成，
 * 抓帧慢只会导出慢，不跳帧不慢放。取消在每帧之间生效，并以 CancellationException 传出。每次导出成败记入 filesDir/debug/export.log（诊断导出可见）。
 */
class FilmEngine(private val activity: Activity) {

    data class ExportParams(
        val trip: Trip,
        val timeline: Timeline,
        val mediaUris: Map<String, Pair<String, MediaKind>>, // mediaId → (uri, kind)
        val dayPillBySceneKey: Map<String, Int>,              // stopId / legId → day index
        val width: Int,
        val height: Int,
        val fps: Int = 30,
        val bgmUri: Uri? = null,
        val bgmVolume: Float = 0.7f,
        /** H.265 省空间模式：同画质体积约省四成；设备无 HEVC 编码器时自动回退 H.264。 */
        val hevc: Boolean = false,
        /** 旁白：展示场景字幕按时间戳读出来（系统离线 TTS，无中文引擎自动跳过）。 */
        val narrate: Boolean = false,
    )

    private val main = Handler(Looper.getMainLooper())

    suspend fun export(params: ExportParams, onProgress: (Float) -> Unit): Result<File> =
        exportInner(params, onProgress).also { r ->
            // 导出成败落盘：下次用户报障时「导出诊断信息」直接带根因，不用来回猜
            val line = run {
                val tl = params.timeline
                val head = "[${java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date())}] " +
                    "${params.width}x${params.height}@${params.fps} ${if (params.hevc) "HEVC" else "AVC"} " +
                    "frames=${tl.frameCount(params.fps)} " +
                    "scenes=${tl.scenes.size} media=${params.mediaUris.size} "
                when {
                    r.isSuccess -> head + "OK ${(r.getOrNull()?.length() ?: 0) / 1024 / 1024}MB\n"
                    else -> head + "FAIL ${(r.exceptionOrNull()?.message ?: "").take(400)}\n"
                }
            }
            runCatching {
                val f = java.io.File(activity.filesDir, "debug").apply { mkdirs() }
                java.io.File(f, "export.log").appendText(line)
            }
        }

    private suspend fun exportInner(params: ExportParams, onProgress: (Float) -> Unit): Result<File> {
        val stamp = System.currentTimeMillis()
        var finished = false
        try {
            return renderAndMix(params, stamp, onProgress).also { finished = it.isSuccess }
        } finally {
            // 取消或失败：别把几百兆的半成品留在缓存里
            if (!finished) File(activity.cacheDir, "film").listFiles { f -> f.name.startsWith("trip_${params.trip.id}_$stamp") }?.forEach { it.delete() }
        }
    }

    private suspend fun renderAndMix(params: ExportParams, stamp: Long, onProgress: (Float) -> Unit): Result<File> =
        runCatchingCancellable {
            val outDir = File(activity.cacheDir, "film").apply { mkdirs() }
            // 主动防膨胀：清掉 3 天前的旧导出（用户已分享走的副本不受影响）
            val cutoff = System.currentTimeMillis() - 3L * 3600 * 1000 * 24
            runCatching { outDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() } }
            val silent = File(outDir, "trip_${params.trip.id}_${stamp}_silent.mp4")
            // 部分低端机 1080p 编码器起不来：HEVC→H.264 同分辨率回退，再降 720p 重试（构图略宽，可接受）
            var effective = params
            try {
                renderSilent(params, silent, onProgress)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (first: Exception) {
                var last: Exception? = first
                if (params.hevc) {
                    effective = params.copy(hevc = false)
                    runCatching { silent.delete() }
                    try {
                        renderSilent(effective, silent, onProgress)
                        last = null
                    } catch (e2: kotlinx.coroutines.CancellationException) {
                        throw e2
                    } catch (e2: Exception) {
                        last = e2
                    }
                }
                if (last != null) {
                    if (minOf(params.width, params.height) <= 720) throw last
                    effective = if (params.height > params.width) params.copy(width = 720, height = 1280, hevc = false)
                    else params.copy(width = 1280, height = 720, hevc = false)
                    runCatching { silent.delete() }
                    try {
                        renderSilent(effective, silent, onProgress)
                    } catch (e2: kotlinx.coroutines.CancellationException) {
                        throw e2
                    } catch (second: Exception) {
                        throw IllegalStateException(
                            "导出失败：${last.message ?: last.javaClass.simpleName}；降到 720p 仍失败：${second.message}",
                        )
                    }
                }
            }
            if (effective.bgmUri != null || effective.narrate) {
                // 旁白：逐展示场景字幕走系统离线 TTS（无中文引擎=空列表，导出照常）
                val narration = if (effective.narrate) {
                    val cues = params.timeline.scenes.mapNotNull { (s, start) ->
                        (s as? com.tripreel.core.film.ShowcaseScene)?.caption
                            ?.takeIf { it.isNotBlank() }
                            ?.let { (start + 350) to it }
                    }
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        NarrationSynth.synthesize(activity, cues, stamp.toString())
                    }
                } else emptyList()
                if (effective.bgmUri != null || narration.isNotEmpty()) {
                    val withBgm = File(outDir, "trip_${params.trip.id}_${stamp}.mp4")
                    val mixed = withContext(kotlinx.coroutines.Dispatchers.IO) {
                        BgmMixer.mix(activity, silent, effective.bgmUri, withBgm, effective.bgmVolume, narration)
                    }
                    if (mixed) {
                        silent.delete()
                        withBgm
                    } else {
                        silent // BGM 失败保留无声成片（不毁掉整个导出）
                    }
                } else silent
            } else silent
        }

    private val lifecycle = (activity as? LifecycleOwner)?.lifecycle

    private fun visible() = lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) ?: true

    /** App 不可见时地图不出帧，硬渲只会得到一串空白画面：停在这里等用户回来。 */
    private suspend fun awaitVisible() {
        lifecycle?.currentStateFlow?.first { it.isAtLeast(Lifecycle.State.STARTED) }
    }

    private suspend fun renderSilent(params: ExportParams, silent: File, onProgress: (Float) -> Unit) {
        val stage = OffscreenStage()
        // 关键：整个逐帧循环用 latch 等主线程回调，必须在非主线程跑；
        // UI 侧 scope.launch 默认 Main，若在这里阻塞主线程 = 每帧白等超时出纸底废片。
        withContext(kotlinx.coroutines.Dispatchers.Default) {
            stage.setSize(params.width, params.height)
            stage.attach()
            try {
                stage.prepare(params.timeline)
                // 瓦片预热：先把相机停在片头概览等 1.5s 让瓦片加载，避免开头几帧空白瓦片
                stage.prewarm(params.timeline.cameraAt(0L))
                kotlinx.coroutines.delay(1500)
                runFrameLoop(params, stage, silent, onProgress)
            } finally {
                stage.detach()
            }
        }
    }

    private suspend fun runFrameLoop(
        params: ExportParams,
        stage: OffscreenStage,
        outFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val tl = params.timeline
        val encoder = FilmEncoder(
            params.width, params.height, params.fps, null, outFile,
            mime = if (params.hevc) FilmEncoder.MIME_HEVC else FilmEncoder.MIME,
        )
        encoder.start()
        val media = MediaFrames(activity)
        try {
            val total = tl.frameCount(params.fps)
            // P0-1 合成 pts（FilmEncoder 输出侧重写）：成片时长恒 = 帧数/fps。
            // 抓帧慢 = 导出慢（自然背压），不跳帧、不慢放，无需墙钟节拍。
            var i = 0
            var nullFrames = 0
            // P2-1 静态场景背景复用：相机+已走线+载具位姿全等 → 地图画面与上一帧逐像素相同，
            // 跳过 GL 捕获直接复用底图（展示场景相机锁死 ~2.6s=78 帧，全片大头在这里省）
            var bgKey: Any? = null
            var bgBmp: Bitmap? = null
            var bgVpt: PointF? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                awaitVisible()
                stage.checkMainError()
                val tMs = (i * 1000L / params.fps)
                val cam = tl.cameraAt(tMs)
                val veh = tl.vehicleAt(tMs)
                val traveled = tl.traveledPathAt(tMs)
                val vehPos = veh.pos.takeIf { veh.visible }
                val frameKey = listOf(
                    cam.center.lat, cam.center.lng, cam.zoom, cam.pitch,
                    traveled.size, traveled.lastOrNull(), vehPos?.lat, vehPos?.lng,
                )
                var mapBmp: Bitmap? = null
                var vpt: PointF? = null
                var complete = false
                if (frameKey == bgKey && bgBmp != null) {
                    mapBmp = bgBmp; vpt = bgVpt
                } else {
                    stage.renderFrame(cam.center, cam.zoom, cam.pitch, traveled, vehPos) { frame ->
                        mapBmp = frame.bitmap; vpt = frame.vehicle; complete = frame.fullyRendered
                    }
                    // 渲到一半切去了后台：这帧画面不可信，回来后重画同一帧
                    if (!visible()) continue
                    // 瓦片没齐的帧只用这一次：存进复用缓存会让整段静态场景都停在残缺底图上
                    if (mapBmp != null && complete) { bgKey = frameKey; bgBmp = mapBmp; bgVpt = vpt }
                }
                val overlay = buildOverlayFrame(params, tMs, vpt, veh.visible, veh.headingDeg, media)
                val bmp = mapBmp
                // 早期失败：开头 15 帧一张都没抓到 = 渲染面没就绪，别白渲整片出纸底视频
                if (bmp == null) {
                    nullFrames++
                    if (nullFrames >= 15) error("地图帧捕获失败：渲染面未就绪（前 $nullFrames 帧全为空），请重试或重启 App 后再导出")
                } else {
                    nullFrames = 0
                }
                encoder.encodeFrame { canvas ->
                    canvas.drawColor(FilmOverlay.PAPER)
                    if (bmp != null) {
                        val s = max(params.width.toFloat() / bmp.width, params.height.toFloat() / bmp.height)
                        val m = Matrix()
                        m.setScale(s, s)
                        m.postTranslate((params.width - bmp.width * s) / 2f, (params.height - bmp.height * s) / 2f)
                        canvas.drawBitmap(bmp, m, null)
                    }
                    FilmOverlay.draw(canvas, params.width, params.height, overlay)
                }
                onProgress((i + 1) / total.toFloat())
                if (i >= total - 1) break
                i++
            }
        } finally {
            media.close()
            encoder.finish()
        }
    }

    private fun buildOverlayFrame(
        params: ExportParams,
        tMs: Long,
        vpt: PointF?,
        vehicleVisible: Boolean,
        headingDeg: Double,
        media: MediaFrames,
    ): FilmOverlay.Frame {
        val (scene, sceneStart) = params.timeline.sliceAt(tMs)
        val dayPill = when (scene) {
            is ShowcaseScene -> params.dayPillBySceneKey[scene.stopId]
            is TravelScene -> params.dayPillBySceneKey[scene.legId]
            is LeadScene -> params.dayPillBySceneKey[scene.stopId]
            else -> null
        }?.let { "DAY $it" }
        return when (scene) {
            is IntroScene -> FilmOverlay.Frame(
                title = params.trip.name,
                subtitle = listOfNotNull(params.trip.origin, params.trip.destination)
                    .filter { it.isNotBlank() }.joinToString(" → ").ifBlank { null },
            )
            is DayCardScene -> FilmOverlay.Frame(
                title = "DAY ${scene.dayIndex}",
                subtitle = scene.city?.takeIf { it.isNotBlank() },
            )
            is LeadScene -> FilmOverlay.Frame(dayPill = dayPill)
            is ShowcaseScene -> {
                val elapsed = tMs - sceneStart
                FilmOverlay.Frame(
                    dayPill = dayPill,
                    caption = scene.name,
                    captionSub = scene.caption,
                    // 照片才 Ken Burns（视频本身有运动）
                    kenBurns = if (scene.mediaKind == MediaKind.Photo && scene.durationMs > 0) elapsed.toFloat() / scene.durationMs else -1f,
                    mediaAlpha = fadeAlpha(tMs, sceneStart, scene.durationMs),
                    media = scene.mediaId?.let { id ->
                        scene.mediaKind?.let { kind ->
                            params.mediaUris[id]?.let { (uri, _) -> media.frameAt(id, kind, uri, elapsed) }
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
                vehicleScreenX = vpt?.x?.takeIf { vehicleVisible },
                vehicleScreenY = vpt?.y?.takeIf { vehicleVisible },
                vehicleHeadingDeg = headingDeg.toFloat().takeIf { vehicleVisible },
                vehicleMode = scene.mode.takeIf { vehicleVisible },
                vehicleBob = kotlin.math.sin(tMs * Math.PI / 320.0).toFloat().takeIf { vehicleVisible } ?: 0f,
            )
            is OutroScene -> FilmOverlay.Frame(
                title = "完",
                subtitle = "TripReel · ${params.trip.name}",
            )
        }
    }

    private class CapturedFrame(val bitmap: Bitmap?, val vehicle: PointF?, val fullyRendered: Boolean)

    /** 屏外舞台：所有 MapLibre 操作投递主线程，latch 同步（导出协程独占节拍）。 */
    private inner class OffscreenStage {
        private var mapView: org.maplibre.android.maps.MapView? = null
        private var map: org.maplibre.android.maps.MapLibreMap? = null
        private var root: ViewGroup? = null
        // 主线程 post 块里的异常不会被协程 catch——必须捕获后带回来抛，否则直接闪退（真机实测）
        @Volatile private var mainError: Throwable? = null

        private fun guard(block: () -> Unit) = {
            try {
                block()
            } catch (e: Throwable) {
                if (mainError == null) mainError = e
            }
        }

        fun checkMainError() {
            mainError?.let {
                mainError = null
                throw IllegalStateException("地图渲染异常：${it.message ?: it.javaClass.simpleName}", it)
            }
        }

        fun attach() {
            val latch = CountDownLatch(1)
            main.post(guard {
                // getInstance 内部 ThreadUtils.checkThread("UI thread")——必须在主线程调，
                // 导出协程在 Dispatchers.Default 直接调会抛 MapLibreException（真机实测）。
                org.maplibre.android.MapLibre.getInstance(activity)
                val mv = org.maplibre.android.maps.MapView(
                    activity,
                    org.maplibre.android.maps.MapLibreMapOptions()
                        .textureMode(true)
                        .translucentTextureSurface(true),
                )
                val r = activity.window.decorView as ViewGroup
                // 必须挂在边界内且真实参与绘制：TextureView 的 SurfaceTexture 只在视图被绘制时创建，
                // 之前 translationX=-pw 移出父边界被裁剪 → 永不出帧 → getMapAsync 永不回调（真机「地图初始化超时」）。
                // 挂到 index 0 沉到 Compose 内容之下：有 surface、getBitmap 照常读纹理，屏幕上看不到它，按钮不被遮。
                r.addView(mv, 0, FrameLayout.LayoutParams(params_width(), params_height()))
                mv.onCreate(null) // 必须：maplibreMap 仅在 onCreate→initializeMap 创建，否则 getMapAsync 回调永不触发
                mv.onStart()
                mv.onResume()
                mapView = mv
                root = r
                latch.countDown()
            })
            latch.await(5, TimeUnit.SECONDS)
            checkMainError()
        }

        // attach 前拿不到 params；用 var 注入
        private var pw = 1080
        private var ph = 1920
        fun setSize(w: Int, h: Int) {
            pw = w; ph = h
        }

        private fun params_width() = pw
        private fun params_height() = ph

        fun prepare(timeline: Timeline) {
            val mapLatch = CountDownLatch(1)
            main.post(guard {
                mapView?.getMapAsync { m ->
                    map = m
                    m.uiSettings.isLogoEnabled = false
                    m.uiSettings.isAttributionEnabled = false
                    m.uiSettings.isCompassEnabled = false
                    mapLatch.countDown()
                }
            })
            if (!mapLatch.await(15, TimeUnit.SECONDS)) checkMainError().let { error("地图初始化超时") }
            checkMainError()
            val styleLatch = CountDownLatch(1)
            main.post(guard {
                map?.setStyle(
                    org.maplibre.android.maps.Style.Builder()
                        .fromJson(com.tripreel.feature.map.AMAP_STYLE_JSON),
                ) { styleLatch.countDown() }
            })
            if (!styleLatch.await(25, TimeUnit.SECONDS)) checkMainError().let { error("底图样式加载超时") }
            checkMainError()
            val setupLatch = CountDownLatch(1)
            main.post(guard {
                val m = map ?: run { setupLatch.countDown(); return@guard }
                // 不设 RenderingRefreshMode/MaximumFps：TextureViewMapRenderer 不支持，
                // 调用直接抛「setRenderingRefreshMode is not supported for TextureViewMapRenderer」（真机实测）。
                // 默认 WHEN_DIRTY 正确：renderFrame 先挂帧监听再 triggerRepaint，必出一帧回调一次。
                // 全线底图（墨色半透明）+ 已走过亮线（强调色）
                val allPaths = timeline.scenes.mapNotNull { (s, _) -> (s as? TravelScene)?.path?.map(::toGeoPoint) }
                    .filter { it.size >= 2 }
                val fc = org.maplibre.geojson.FeatureCollection.fromFeatures(
                    allPaths.map { org.maplibre.geojson.Feature.fromGeometry(org.maplibre.geojson.LineString.fromLngLats(it)) },
                )
                m.style?.let { st ->
                    st.addSource(org.maplibre.android.style.sources.GeoJsonSource("routes-src", fc))
                    st.addLayer(
                        org.maplibre.android.style.layers.LineLayer("routes", "routes-src").withProperties(
                            org.maplibre.android.style.layers.PropertyFactory.lineColor(FilmOverlay.INK),
                            org.maplibre.android.style.layers.PropertyFactory.lineWidth(2.5f),
                            org.maplibre.android.style.layers.PropertyFactory.lineOpacity(0.5f),
                        ),
                    )
                    st.addSource(org.maplibre.android.style.sources.GeoJsonSource("traveled-src", org.maplibre.geojson.FeatureCollection.fromFeatures(emptyList())))
                    st.addLayer(
                        org.maplibre.android.style.layers.LineLayer("traveled", "traveled-src").withProperties(
                            org.maplibre.android.style.layers.PropertyFactory.lineColor(FilmOverlay.ACCENT),
                            org.maplibre.android.style.layers.PropertyFactory.lineWidth(4.5f),
                            org.maplibre.android.style.layers.PropertyFactory.lineOpacity(0.95f),
                        ),
                    )
                }
                setupLatch.countDown()
            })
            setupLatch.await(10, TimeUnit.SECONDS)
            checkMainError()
        }

        fun prewarm(cam: com.tripreel.core.film.CameraState) {
            main.post(guard {
                map?.setCameraPosition(
                    org.maplibre.android.camera.CameraPosition.Builder()
                        .target(toMl(CoordTransform.wgs84ToGcj02(cam.center)))
                        .zoom(cam.zoom).tilt(cam.pitch).bearing(0.0)
                        .build(),
                )
            })
        }

        fun renderFrame(
            center: LatLng,
            zoom: Double,
            pitch: Double,
            traveled: List<LatLng>,
            vehicle: LatLng?,
            onDone: (CapturedFrame) -> Unit,
        ) {
            val latch = CountDownLatch(1)
            // 超时后迟到的回调不得再写结果：那时导出线程已经在画下一帧
            val open = java.util.concurrent.atomic.AtomicBoolean(true)
            var listener: org.maplibre.android.maps.MapView.OnDidFinishRenderingFrameListener? = null
            main.post {
                try {
                    val mv = mapView
                    val m = map
                    if (mv == null || m == null) {
                        latch.countDown(); return@post
                    }
                    m.setCameraPosition(
                        org.maplibre.android.camera.CameraPosition.Builder()
                            .target(toMl(CoordTransform.wgs84ToGcj02(center)))
                            .zoom(zoom).tilt(pitch).bearing(0.0)
                            .build(),
                    )
                    // P1-1：已走线内容没变（媒体/日卡场景恒整段）就不重发 GeoJSON——
                    // setGeoJson 触发地图侧重三角化，全片多数帧可跳过；行进场景仍逐帧更新
                    val tKey = traveled.size to traveled.lastOrNull()
                    if (tKey != lastTraveledKey) {
                        updateTraveled(m, traveled)
                        lastTraveledKey = tKey
                    }
                    val onFrame =
                        object : org.maplibre.android.maps.MapView.OnDidFinishRenderingFrameListener {
                            private var partial = 0
                            override fun onDidFinishRenderingFrame(fullyRendered: Boolean, frameDurationNs: Double, cached: Double) {
                                // P1-1 fullyRendered 闸：瓦片没齐先等下一帧（最多再等 2 帧，
                                // 防低端机永不 fully 卡死——超时兜底仍出帧）
                                if (!fullyRendered && ++partial < 3) {
                                    m.triggerRepaint()
                                    return
                                }
                                try {
                                    mv.removeOnDidFinishRenderingFrameListener(this)
                                    // getViewContent 走 legacy drawing cache，硬件加速下恒 null（真机实测）——
                                    // textureMode 渲染面是 TextureView，getBitmap() 才是同步取帧正解
                                    val bmp = runCatching {
                                        (mv.getRenderView() as? android.view.TextureView)?.bitmap
                                    }.getOrNull() ?: runCatching { mv.getViewContent() }.getOrNull()
                                    val pt = vehicle?.let {
                                        runCatching {
                                            m.projection.toScreenLocation(toMl(CoordTransform.wgs84ToGcj02(it)))
                                        }.getOrNull()?.let { p ->
                                            // 视图→画布缩放
                                            PointF(
                                                p.x * pw / max(1, mv.width),
                                                p.y * ph / max(1, mv.height),
                                            )
                                        }
                                    }
                                    if (open.compareAndSet(true, false)) onDone(CapturedFrame(bmp, pt, fullyRendered))
                                } catch (e: Throwable) {
                                    if (mainError == null) mainError = e
                                } finally {
                                    latch.countDown()
                                }
                            }
                        }
                    listener = onFrame
                    mv.addOnDidFinishRenderingFrameListener(onFrame)
                    m.triggerRepaint()
                } catch (e: Throwable) {
                    if (mainError == null) mainError = e
                    latch.countDown()
                }
            }
            // 超时兜底出纸底帧继续，绝不让导出卡死；同时摘掉监听器，否则每次超时都漏一个
            if (!latch.await(1_500, TimeUnit.MILLISECONDS)) {
                open.set(false)
                main.post { listener?.let { mapView?.removeOnDidFinishRenderingFrameListener(it) } }
            }
        }

        private fun updateTraveled(m: org.maplibre.android.maps.MapLibreMap, traveled: List<LatLng>) {
            if (traveled.size < 2) return
            val src = m.style?.getSourceAs<org.maplibre.android.style.sources.GeoJsonSource>("traveled-src") ?: return
            src.setGeoJson(
                org.maplibre.geojson.FeatureCollection.fromFeatures(
                    listOf(
                        org.maplibre.geojson.Feature.fromGeometry(
                            org.maplibre.geojson.LineString.fromLngLats(traveled.map(::toGeoPoint)),
                        ),
                    ),
                ),
            )
        }

        /** P1-1：上一帧已走线指纹（size+末点），相同则跳过 setGeoJson。 */
        private var lastTraveledKey: Pair<Int, LatLng?>? = null

        fun detach() {
            main.post {
                runCatching { mapView?.onPause() }
                runCatching { mapView?.onStop() }
                runCatching { root?.removeView(mapView) }
                runCatching { mapView?.onDestroy() }
                mapView = null
                map = null
            }
        }
    }

    companion object {
        fun toMl(p: LatLng) = org.maplibre.android.geometry.LatLng(p.lat, p.lng)

        /** org.maplibre.geojson.LineString.fromLngLats 要 geojson Point，不是引擎 LatLng（v11 坑）。 */
        fun toGeoPoint(p: LatLng) = org.maplibre.geojson.Point.fromLngLat(p.lng, p.lat)
    }
}

/** runCatching 会把协程取消也包成普通失败；这里让取消照常外传，其余异常才变成 Result。 */
internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

/**
 * 成片存入系统相册 Movies/tripreel（导出后在相册直接找到播放，不必只靠分享转存）。
 * API 29+ 走 MediaStore IS_PENDING 免权限；26–28 走公共目录拷贝+媒体扫描（需 WRITE_EXTERNAL_STORAGE maxSdk28）。
 */
fun saveFilmToGallery(context: android.content.Context, mp4: File): Boolean = runCatching {
    if (android.os.Build.VERSION.SDK_INT >= 29) {
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, mp4.name)
            put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, "Movies/tripreel")
            put(android.provider.MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@runCatching false
        try {
            resolver.openOutputStream(uri)!!.use { out -> mp4.inputStream().use { it.copyTo(out) } }
            resolver.update(
                uri,
                android.content.ContentValues().apply { put(android.provider.MediaStore.Video.Media.IS_PENDING, 0) },
                null, null,
            )
        } catch (e: Exception) {
            resolver.delete(uri, null, null) // 空间不够等：别在相册里留下写了一半的条目
            throw e
        }
        true
    } else {
        val dir = java.io.File(
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES),
            "tripreel",
        )
        dir.mkdirs()
        mp4.copyTo(java.io.File(dir, mp4.name), overwrite = true)
        android.media.MediaScannerConnection.scanFile(
            context, arrayOf(java.io.File(dir, mp4.name).absolutePath), arrayOf("video/mp4"), null,
        )
        true
    }
}.getOrDefault(false)

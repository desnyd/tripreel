package com.tripreel.app.ui.film

import android.app.Activity
import android.content.Intent
import android.graphics.PointF
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tripreel.app.di.AppContainer
import com.tripreel.app.film.FilmEngine
import com.tripreel.app.film.FilmTimelineFactory
import com.tripreel.app.film.MediaFrames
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
import com.tripreel.feature.map.AMAP_STYLE_JSON
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilmStudioScreen(tripId: String, container: AppContainer, onBack: () -> Unit) {
    val activity = LocalContext.current as Activity
    val scope = rememberCoroutineScope()
    var trip by remember { mutableStateOf<com.tripreel.core.model.Trip?>(null) }
    var agg by remember { mutableStateOf<com.tripreel.core.data.repo.TripAggregate?>(null) }
    // remember：watchXxx() 每次调用都是新 Flow，不包就会每次重组重订阅
    val media by remember(tripId) { container.repo.watchMedia(tripId) }.collectAsState(initial = emptyList())
    var portrait by remember { mutableStateOf(true) }
    var tMs by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var bgmUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var bgmVolume by remember { mutableStateOf(0.7f) }
    // 节奏倍率（用户反馈默认偏长）：紧凑 0.65 / 标准 1.0 / 从容 1.3
    var pace by remember { mutableStateOf(0.65) }
    // H.265 省空间（体积约省四成）；设备无 HEVC 编码器时不显示开关
    val hevcAvailable = remember { com.tripreel.core.film.encode.FilmEncoder.hevcEncoderAvailable() }
    var hevc by remember { mutableStateOf(false) }
    // 内置 BGM（B6）：代码合成三首免版权氛围曲，首次选用时生成缓存 filesDir/bgm/
    var bgmMood by remember { mutableStateOf<com.tripreel.core.domain.bgm.BgmSynth.Mood?>(null) }
    var bgmBusy by remember { mutableStateOf(false) }
    // 旁白（B5）：展示场景字幕按时间戳用系统离线 TTS 读出，默认关
    var narrate by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exported by remember { mutableStateOf<File?>(null) }
    var gallerySaved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // 场景微调（m05362 三件套）：移出/站内顺序存 prefs（非破坏，挂载关系不动），字幕直接改库
    val cfg = remember { activity.getSharedPreferences("tripreel_trip_cfg", android.content.Context.MODE_PRIVATE) }
    var excludeIds by remember { mutableStateOf(loadFilmExclude(cfg, tripId)) }
    var stopOrder by remember { mutableStateOf(loadFilmOrder(cfg, tripId)) }
    var showTuning by remember { mutableStateOf(false) }
    var captionTarget by remember { mutableStateOf<com.tripreel.core.model.MediaRef?>(null) }

    LaunchedEffect(tripId) {
        agg = container.repo.loadAggregate(tripId)
        trip = agg?.trip
    }

    val prepared = remember(agg, media, portrait, pace, excludeIds, stopOrder) {
        agg?.let { runCatching { FilmTimelineFactory.prepare(it, media, 1080, pace, excludeIds, stopOrder) }.getOrNull() }
    }
    val timeline = prepared?.timeline

    val bgmPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        bgmUri = uri
        if (uri != null) bgmMood = null
    }

    /** 内置 BGM：缓存命中直接用，否则 IO 线程合成（75s 约 1-2 秒） */
    fun pickBgmMood(mood: com.tripreel.core.domain.bgm.BgmSynth.Mood) {
        if (bgmMood == mood) { bgmMood = null; bgmUri = null; return }
        bgmMood = mood
        scope.launch {
            bgmBusy = true
            val ok = runCatching {
                val dir = File(activity.filesDir, "bgm").apply { mkdirs() }
                val f = File(dir, "${mood.name}.wav")
                if (!f.exists() || f.length() < 100_000) {
                    val tmp = File(dir, "${mood.name}.wav.tmp")
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        tmp.outputStream().use { it.write(com.tripreel.core.domain.bgm.BgmSynth.wav(mood)) }
                    }
                    f.delete()
                    tmp.renameTo(f) || f.length() >= 100_000
                } else true
            }.getOrDefault(false)
            bgmBusy = false
            if (ok) bgmUri = android.net.Uri.fromFile(File(activity.filesDir, "bgm/${mood.name}.wav"))
            else bgmMood = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("生成影片") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(12.dp)) {
            if (timeline == null) {
                Text(
                    "没有可入片的素材：至少需要一个带坐标的站点。去行程里校验站点、在「行后媒体」里挂照片。",
                    modifier = Modifier.padding(24.dp),
                )
                return@Column
            }
            prepared!!.let { p ->
                if (p.skippedStops > 0 || p.usedMedia == 0) {
                    Text(
                        buildString {
                            if (p.skippedStops > 0) append("已跳过 ${p.skippedStops} 个无坐标站点；")
                            if (p.skippedMedia > 0) append("每站最多取3条，忽略 ${p.skippedMedia} 条多余媒体（保住成片节奏）；")
                            if (p.usedMedia == 0) append("当前没有挂上任何照片/视频——将生成纯地图路线影片。")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
                FilterChip(selected = portrait, onClick = { portrait = true }, label = { Text("9:16") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = !portrait, onClick = { portrait = false }, label = { Text("16:9") })
                Spacer(Modifier.width(12.dp))
                listOf("紧凑" to 0.65, "标准" to 1.0, "从容" to 1.3).forEach { (name, p) ->
                    FilterChip(selected = pace == p, onClick = { pace = p; playing = false; tMs = 0 }, label = { Text(name) })
                    Spacer(Modifier.width(6.dp))
                }
                Spacer(Modifier.width(6.dp))
                val totalS = timeline.totalMs / 1000
                Text(
                    "时长 ${totalS}s",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (totalS > 120) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (totalS > 120) {
                    Spacer(Modifier.width(6.dp))
                    Text("偏长：到「场景微调」移出媒体更紧凑", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = { showTuning = true }) { Text("场景微调") }
                Spacer(Modifier.width(6.dp))
                // 内置 BGM 三首（点一下即合成缓存，再点取消）
                listOf("轻快" to com.tripreel.core.domain.bgm.BgmSynth.Mood.Upbeat,
                    "温情" to com.tripreel.core.domain.bgm.BgmSynth.Mood.Warm,
                    "大气" to com.tripreel.core.domain.bgm.BgmSynth.Mood.Epic).forEach { (name, mood) ->
                    FilterChip(
                        selected = bgmMood == mood,
                        enabled = !bgmBusy,
                        onClick = { pickBgmMood(mood) },
                        label = { Text(if (bgmBusy && bgmMood == mood) "生成中…" else "🎵$name") },
                    )
                    Spacer(Modifier.width(6.dp))
                }
                OutlinedButton(onClick = { bgmPicker.launch(arrayOf("audio/*")) }) {
                    Text(bgmUri?.let { "🎵 BGM 已选" } ?: "选 BGM")
                }
                if (hevcAvailable) {
                    Spacer(Modifier.width(6.dp))
                    FilterChip(
                        selected = hevc,
                        onClick = { hevc = !hevc },
                        label = { Text("省空间 H.265") },
                    )
                }
                Spacer(Modifier.width(6.dp))
                FilterChip(
                    selected = narrate,
                    onClick = { narrate = !narrate },
                    label = { Text("旁白读字幕") },
                )
            }
            if (bgmUri != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("BGM 音量", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = bgmVolume,
                        onValueChange = { bgmVolume = it },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                    )
                    Text("${(bgmVolume * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(8.dp))
            // 导出期间卸载预览 MapView（onDispose 会 onDestroy）：避免预览+导出双 GL 上下文抢 GPU
            if (progress == null) {
                FilmPreview(
                    timeline = timeline,
                    prepared = prepared!!,
                    container = container,
                    portrait = portrait,
                    playing = playing,
                    tMs = tMs,
                    onTick = { tMs = it },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth().background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("导出中，逐帧渲染…", color = Color.White, style = MaterialTheme.typography.bodySmall)
                }
            }
            Slider(
                value = tMs.toFloat(),
                onValueChange = { tMs = it.toLong(); playing = false },
                valueRange = 0f..timeline.totalMs.toFloat(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { playing = !playing }) { Text(if (playing) "暂停" else "预览") }
                Spacer(Modifier.width(12.dp))
                val w = if (portrait) 1080 else 1920
                val h = if (portrait) 1920 else 1080
                Button(
                    enabled = progress == null,
                    onClick = {
                        exported = null; error = null; gallerySaved = false
                        playing = false  // 停掉预览 tick，导出期间不抢渲染线程与主线程
                        // 逐帧渲染依赖屏幕刷新节拍：息屏会冻结 Choreographer 导致成片卡帧，导出期间保持常亮
                        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        exportJob = scope.launch {
                            try {
                                val engine = FilmEngine(activity)
                                engine.export(
                                    FilmEngine.ExportParams(
                                        trip = agg!!.trip,
                                        timeline = timeline,
                                        mediaUris = prepared!!.mediaUris,
                                        dayPillBySceneKey = prepared!!.dayPillBySceneKey,
                                        width = w, height = h, fps = 30,
                                        bgmUri = bgmUri,
                                        bgmVolume = bgmVolume,
                                        hevc = hevc && hevcAvailable,
                                        narrate = narrate,
                                    ),
                                ) { p -> progress = p }
                                    .onSuccess { f ->
                                        val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            com.tripreel.app.film.saveFilmToGallery(activity, f)
                                        }
                                        gallerySaved = saved
                                        exported = f
                                    }
                                    .onFailure { e ->
                                        error = if (e is CancellationException) "已取消（半成品不完整，勿使用）"
                                        else e.message ?: "导出失败"
                                    }
                            } finally {
                                activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                progress = null
                                exportJob = null
                            }
                        }
                    },
                ) { Text(if (progress == null) "导出 ${w}x$h" else "导出中 ${(progress!! * 100).toInt()}%") }
                if (progress != null) {
                    Spacer(Modifier.width(10.dp))
                    CircularProgressIndicator(Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    TextButton(onClick = { exportJob?.cancel() }) { Text("取消") }
                }
            }
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
            }
            exported?.let { f ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    Text(
                        if (gallerySaved) "已导出 ${f.name}（已存入相册 Movies/tripreel）"
                        else "已导出 ${f.name}（相册保存失败，可用分享转存）",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.width(10.dp))
                    Button(onClick = {
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            activity, "${activity.packageName}.fileprovider", f,
                        )
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        // 直达微信「发送视频给好友」页；未装微信/组件变更时回落系统分享面板
                        send.component = android.content.ComponentName(
                            "com.tencent.mm", "com.tencent.mm.ui.tools.ShareVideoUI",
                        )
                        runCatching { activity.startActivity(send) }.onFailure {
                            activity.startActivity(Intent.createChooser(send, "分享旅行影片"))
                        }
                    }) { Text("分享到微信") }
                    Spacer(Modifier.width(6.dp))
                    androidx.compose.material3.TextButton(onClick = {
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            activity, "${activity.packageName}.fileprovider", f,
                        )
                        activity.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "video/mp4"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                },
                                "分享旅行影片",
                            ),
                        )
                    }) { Text("更多") }
                }
            }
            Text(
                "导出为实时逐帧编码：请勿切到其它应用，进度到 100% 后文件才完整。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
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
                                    stopOrder = stopOrder + (s.id to listOf(m.id) + cur.filter { it.id != m.id }.map { it.id })
                                    saveFilmOrder(cfg, tripId, stopOrder)
                                    playing = false; tMs = 0
                                }) { Text("置首") }
                            }
                            TextButton(onClick = {
                                excludeIds = if (excluded) excludeIds - m.id else excludeIds + m.id
                                saveFilmExclude(cfg, tripId, excludeIds)
                                playing = false; tMs = 0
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

// ---------- 场景微调持久化（prefs 分隔符编码，非破坏；id 不含 | ; : , 字符） ----------

private fun loadFilmExclude(cfg: android.content.SharedPreferences, tripId: String): Set<String> =
    cfg.getString("filmExclude.$tripId", null)?.split('|')?.filter { it.isNotBlank() }?.toSet() ?: emptySet()

private fun saveFilmExclude(cfg: android.content.SharedPreferences, tripId: String, ids: Set<String>) {
    cfg.edit().putString("filmExclude.$tripId", ids.joinToString("|")).apply()
}

private fun loadFilmOrder(cfg: android.content.SharedPreferences, tripId: String): Map<String, List<String>> =
    cfg.getString("filmOrder.$tripId", null)?.split(';')?.mapNotNull { entry ->
        val sid = entry.substringBefore(':', "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val ids = entry.substringAfter(':', "").split(',').filter { it.isNotBlank() }
        if (ids.isEmpty()) null else sid to ids
    }?.toMap() ?: emptyMap()

private fun saveFilmOrder(cfg: android.content.SharedPreferences, tripId: String, order: Map<String, List<String>>) {
    cfg.edit().putString(
        "filmOrder.$tripId",
        order.entries.joinToString(";") { (sid, ids) -> "$sid:" + ids.joinToString(",") },
    ).apply()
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

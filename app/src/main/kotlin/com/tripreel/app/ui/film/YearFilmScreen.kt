package com.tripreel.app.ui.film

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.film.FilmEngine
import com.tripreel.app.film.FilmTimelineFactory
import com.tripreel.app.film.YearFilmFactory
import com.tripreel.app.film.saveFilmToGallery
import com.tripreel.core.domain.bgm.BgmSynth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 年度总结影片：把这一年所有旅程合成一部回顾片（每段旅程 = 一个 DAY 卡）。
 * 复用 FilmPreview + FilmEngine 整条管线——预览=导出，与单行程影片完全同源。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YearFilmScreen(year: Int, container: AppContainer, onBack: () -> Unit) {
    val activity = LocalContext.current as Activity
    val scope = rememberCoroutineScope()
    var prepared by remember { mutableStateOf<FilmTimelineFactory.Prepared?>(null) }
    var trip by remember { mutableStateOf<com.tripreel.core.model.Trip?>(null) }
    var tripCount by remember { mutableStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var portrait by remember { mutableStateOf(true) }
    var tMs by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var bgmUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var bgmVolume by remember { mutableStateOf(0.7f) }
    var bgmMood by remember { mutableStateOf<BgmSynth.Mood?>(null) }
    var bgmBusy by remember { mutableStateOf(false) }
    var narrate by remember { mutableStateOf(false) }
    val hevcAvailable = remember { com.tripreel.core.film.encode.FilmEncoder.hevcEncoderAvailable() }
    var hevc by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exported by remember { mutableStateOf<File?>(null) }
    var gallerySaved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(year) {
        runCatching {
            val trips = container.repo.watchTrips().first()
                .filter { it.startDate?.take(4) == year.toString() }
                .sortedBy { it.startDate }
            tripCount = trips.size
            val inputs = trips.mapNotNull { t ->
                container.repo.loadAggregate(t.id)?.let {
                    YearFilmFactory.Input(it, container.repo.mediaOnce(t.id))
                }
            }
            YearFilmFactory.build(year, inputs)?.let { (agg, media) ->
                FilmTimelineFactory.prepare(agg, media, 1080, 0.65)?.let { p -> p to agg.trip }
            }
        }.onSuccess { r ->
            if (r != null) {
                prepared = r.first
                trip = r.second
            } else {
                loadError = if (tripCount == 0) "$year 年还没有行程记录"
                else "$year 年的行程都没有坐标站点，无法生成影片"
            }
        }.onFailure { loadError = it.message ?: "加载失败" }
    }

    /** 内置 BGM：缓存命中直接用，否则 IO 线程合成 */
    fun pickBgmMood(mood: BgmSynth.Mood) {
        if (bgmMood == mood) { bgmMood = null; bgmUri = null; return }
        bgmMood = mood
        scope.launch {
            bgmBusy = true
            val ok = runCatching {
                val dir = File(activity.filesDir, "bgm").apply { mkdirs() }
                val f = File(dir, "${mood.name}.wav")
                if (!f.exists() || f.length() < 100_000) {
                    val tmp = File(dir, "${mood.name}.wav.tmp")
                    withContext(Dispatchers.IO) { tmp.outputStream().use { it.write(BgmSynth.wav(mood)) } }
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
                title = { Text("$year 年度影片") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(12.dp)) {
            val p = prepared
            val timeline = p?.timeline
            if (timeline == null) {
                Text(
                    loadError ?: "正在汇总这一年的旅程…",
                    modifier = Modifier.padding(24.dp),
                    color = if (loadError != null) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                )
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
                FilterChip(selected = portrait, onClick = { portrait = true; tMs = 0 }, label = { Text("9:16") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = !portrait, onClick = { portrait = false; tMs = 0 }, label = { Text("16:9") })
                Spacer(Modifier.width(12.dp))
                listOf("轻快" to BgmSynth.Mood.Upbeat, "温情" to BgmSynth.Mood.Warm, "大气" to BgmSynth.Mood.Epic).forEach { (name, mood) ->
                    FilterChip(
                        selected = bgmMood == mood,
                        enabled = !bgmBusy,
                        onClick = { pickBgmMood(mood) },
                        label = { Text(if (bgmBusy && bgmMood == mood) "生成中…" else "🎵$name") },
                    )
                    Spacer(Modifier.width(6.dp))
                }
                if (hevcAvailable) {
                    FilterChip(selected = hevc, onClick = { hevc = !hevc }, label = { Text("省空间 H.265") })
                    Spacer(Modifier.width(6.dp))
                }
                FilterChip(selected = narrate, onClick = { narrate = !narrate }, label = { Text("旁白读字幕") })
                Spacer(Modifier.width(10.dp))
                Text(
                    "时长 ${timeline.totalMs / 1000}s",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (timeline.totalMs / 1000 > 120) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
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
            if (progress == null) {
                FilmPreview(
                    timeline = timeline,
                    prepared = p,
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
                        playing = false
                        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        exportJob = scope.launch {
                            try {
                                val engine = FilmEngine(activity)
                                engine.export(
                                    FilmEngine.ExportParams(
                                        trip = trip!!,
                                        timeline = timeline,
                                        mediaUris = p.mediaUris,
                                        dayPillBySceneKey = p.dayPillBySceneKey,
                                        width = w, height = h, fps = 30,
                                        bgmUri = bgmUri,
                                        bgmVolume = bgmVolume,
                                        hevc = hevc && hevcAvailable,
                                        narrate = narrate,
                                    ),
                                ) { pr -> progress = pr }
                                    .onSuccess { f ->
                                        gallerySaved = withContext(Dispatchers.IO) { saveFilmToGallery(activity, f) }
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
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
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
                        send.component = android.content.ComponentName(
                            "com.tencent.mm", "com.tencent.mm.ui.tools.ShareVideoUI",
                        )
                        runCatching { activity.startActivity(send) }.onFailure {
                            activity.startActivity(Intent.createChooser(send, "分享年度影片"))
                        }
                    }) { Text("分享到微信") }
                }
            }
            Text(
                "这一年共 $tripCount 段旅程，每段浓缩成影片里的一天。导出为实时逐帧编码，进度到 100% 后文件才完整。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

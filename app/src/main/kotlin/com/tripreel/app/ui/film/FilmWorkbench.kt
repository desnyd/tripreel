package com.tripreel.app.ui.film

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.tripreel.app.di.AppContainer
import com.tripreel.app.film.FilmEngine
import com.tripreel.app.film.FilmExports
import com.tripreel.app.film.FilmTimelineFactory
import com.tripreel.core.domain.bgm.BgmSynth
import com.tripreel.core.film.encode.FilmEncoder
import com.tripreel.core.model.Trip
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一个模板 = 节奏 + 配乐。选一个就能直接导出，细项都在「高级」里。 */
internal enum class FilmTemplate(val label: String, val pace: Double, val mood: BgmSynth.Mood) {
    Quick("轻快短片", 0.65, BgmSynth.Mood.Upbeat),
    Warm("温情回忆", 1.0, BgmSynth.Mood.Warm),
    Epic("大气长片", 1.3, BgmSynth.Mood.Epic),
}

internal class FilmOptions {
    var portrait by mutableStateOf(true)
    var pace by mutableStateOf(FilmTemplate.Quick.pace)
    /** 内置配乐；null = 不用内置（可能选了自己的音乐，也可能不要音乐）。 */
    var mood by mutableStateOf<BgmSynth.Mood?>(FilmTemplate.Quick.mood)
    var ownMusic by mutableStateOf<Uri?>(null)
    var volume by mutableStateOf(0.7f)
    var narrate by mutableStateOf(false)
    var hevc by mutableStateOf(false)

    fun use(t: FilmTemplate) { pace = t.pace; mood = t.mood; ownMusic = null }
    fun matches(t: FilmTemplate) = pace == t.pace && mood == t.mood && ownMusic == null
}

/** 影片工作台：预览 + 选模板 + 导出。单行程影片和年度影片共用。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilmWorkbench(
    exportKey: String,
    trip: Trip,
    prepared: FilmTimelineFactory.Prepared,
    options: FilmOptions,
    container: AppContainer,
    note: String?,
    /** null = 没有场景微调（年度影片）。 */
    onTuning: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val activity = LocalContext.current as ComponentActivity
    val timeline = prepared.timeline
    val export by container.filmExports.state.collectAsState()
    val running = export as? FilmExports.State.Running
    val mine = export?.takeIf { it.key == exportKey }
    var tMs by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    // 换了节奏或素材，旧的播放位置就没有意义了
    LaunchedEffect(timeline) { tMs = 0; playing = false }

    fun startExport() {
        playing = false
        val w = if (options.portrait) 1080 else 1920
        val h = if (options.portrait) 1920 else 1080
        val mood = options.mood
        val own = options.ownMusic
        val base = FilmEngine.ExportParams(
            trip = trip,
            timeline = timeline,
            mediaUris = prepared.mediaUris,
            dayPillBySceneKey = prepared.dayPillBySceneKey,
            width = w, height = h,
            bgmVolume = options.volume,
            hevc = options.hevc,
            narrate = options.narrate,
        )
        container.filmExports.start(activity, exportKey) {
            base.copy(bgmUri = own ?: mood?.let { builtInMusic(activity, it) })
        }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        // 导出期间卸载预览地图：避免预览和导出两个 GL 上下文抢 GPU
        if (running == null) {
            FilmPreview(
                timeline = timeline, prepared = prepared, container = container, portrait = options.portrait,
                playing = playing, tMs = tMs, onTick = { tMs = it },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
                Text(
                    if (mine != null) "正在导出 ${(running.progress * 100).toInt()}%\n可以回去看行程；切到别的应用会暂停，回来接着导"
                    else "正在导出另一部影片，完成后才能预览和导出这一部",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { playing = !playing }, enabled = running == null) { Text(if (playing) "暂停" else "播放") }
            Slider(
                value = tMs.toFloat(),
                onValueChange = { tMs = it.toLong(); playing = false },
                valueRange = 0f..timeline.totalMs.toFloat(),
                enabled = running == null,
                modifier = Modifier.weight(1f),
            )
            Text("${timeline.totalMs / 1000} 秒", style = MaterialTheme.typography.labelMedium)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilmTemplate.entries.forEach { t ->
                FilterChip(selected = options.matches(t), onClick = { options.use(t) }, enabled = running == null, label = { Text(t.label) })
            }
        }
        when (mine) {
            is FilmExports.State.Running -> {
                LinearProgressIndicator(progress = { mine.progress }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { container.filmExports.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("取消导出") }
            }
            is FilmExports.State.Done -> {
                Text(if (mine.inGallery) "已存入相册 Movies/tripreel" else "影片已导出，但没能存进相册，请用分享转存", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { shareFilm(activity, mine.file, toWeChat = true) }, modifier = Modifier.weight(1f)) { Text("分享到微信") }
                    OutlinedButton(onClick = { shareFilm(activity, mine.file, toWeChat = false) }) { Text("更多") }
                    TextButton(onClick = { container.filmExports.dismiss() }) { Text("再导一版") }
                }
            }
            else -> {
                (mine as? FilmExports.State.Failed)?.let { Text(it.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                    Button(onClick = ::startExport, enabled = running == null, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("导出影片") }
                    OutlinedButton(onClick = { advanced = true }, enabled = running == null, modifier = Modifier.heightIn(min = 52.dp)) { Text("高级") }
                }
            }
        }
    }

    if (advanced) {
        ModalBottomSheet(onDismissRequest = { advanced = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            AdvancedOptions(options, onTuning = onTuning?.let { open -> { advanced = false; open() } })
        }
    }
}

@Composable
private fun AdvancedOptions(o: FilmOptions, onTuning: (() -> Unit)?) {
    val context = LocalContext.current
    val hevcAvailable = remember { FilmEncoder.hevcEncoderAvailable() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            o.ownMusic = uri
            o.mood = null
        }
    }
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        onTuning?.let { OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("挑照片、换顺序、改字幕") } }
        ChipRow("画面", listOf("竖屏 9:16" to true, "横屏 16:9" to false), o.portrait) { o.portrait = it }
        ChipRow("节奏", listOf("紧凑" to 0.65, "标准" to 1.0, "从容" to 1.3), o.pace) { o.pace = it }
        ChipRow(
            "配乐",
            listOf<Pair<String, BgmSynth.Mood?>>("轻快" to BgmSynth.Mood.Upbeat, "温情" to BgmSynth.Mood.Warm, "大气" to BgmSynth.Mood.Epic, "不要" to null),
            if (o.ownMusic == null) o.mood else NO_MATCH,
        ) { o.mood = it as BgmSynth.Mood?; o.ownMusic = null }
        OutlinedButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text(if (o.ownMusic != null) "已选自己的音乐 · 换一首" else "用自己的音乐") }
        if (o.mood != null || o.ownMusic != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("音量 ${(o.volume * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
                Slider(value = o.volume, onValueChange = { o.volume = it }, modifier = Modifier.weight(1f).padding(start = 12.dp))
            }
        }
        SwitchRow("旁白读字幕", "用手机自带的语音读出每站的字幕", o.narrate) { o.narrate = it }
        if (hevcAvailable) SwitchRow("省空间", "H.265 编码，体积约少四成；个别旧设备可能放不了", o.hevc) { o.hevc = it }
        Text("预览没有声音，配乐和旁白在导出的影片里。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val NO_MATCH = Any()

@Composable
private fun <T> ChipRow(title: String, items: List<Pair<String, T>>, selected: Any?, onPick: (T) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items.forEach { (label, v) -> FilterChip(selected = v == selected, onClick = { onPick(v) }, label = { Text(label) }) }
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

/** 内置配乐由代码合成（免版权），首次用到时生成并缓存，约 1-2 秒。 */
private suspend fun builtInMusic(context: Context, mood: BgmSynth.Mood): Uri = withContext(Dispatchers.IO) {
    val dir = File(context.filesDir, "bgm").apply { mkdirs() }
    val f = File(dir, "${mood.name}.wav")
    if (f.length() < 100_000) {
        val tmp = File(dir, "${mood.name}.wav.tmp")
        tmp.writeBytes(BgmSynth.wav(mood))
        f.delete()
        check(tmp.renameTo(f)) { "配乐生成失败" }
    }
    Uri.fromFile(f)
}

/** toWeChat：直达微信「发送给好友」；没装微信或入口变了就回落系统分享面板。 */
internal fun shareFilm(context: Context, file: File, toWeChat: Boolean) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if (toWeChat) {
        try {
            context.startActivity(Intent(send).setComponent(ComponentName("com.tencent.mm", "com.tencent.mm.ui.tools.ShareVideoUI")))
            return
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    context.startActivity(Intent.createChooser(send, "分享旅行影片"))
}

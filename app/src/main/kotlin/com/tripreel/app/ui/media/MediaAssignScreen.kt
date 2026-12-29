package com.tripreel.app.ui.media

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tripreel.core.ai.generateCaption
import com.tripreel.app.media.DevicePhotoScanner
import com.tripreel.core.domain.media.AutoPick
import com.tripreel.core.domain.media.AutoPickStop
import com.tripreel.core.domain.media.MatchCandidate
import com.tripreel.core.domain.media.MatchStop
import com.tripreel.core.domain.media.MediaMatcher
import com.tripreel.core.media.MediaProbe
import com.tripreel.core.model.MediaKind
import com.tripreel.core.model.MediaMatchMethod
import com.tripreel.core.model.MediaRef
import com.tripreel.core.model.Stop
import com.tripreel.core.model.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Base64
import com.tripreel.app.di.AppContainer
import com.tripreel.app.di.AiFeature
import com.tripreel.app.film.encodeScaledBase64

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaAssignScreen(
    tripId: String,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenFilm: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val agg by remember(tripId) { container.repo.watchAggregate(tripId) }.collectAsState(initial = null)
    val dayIndexById = remember(agg) { agg?.days.orEmpty().associate { it.id to it.index } }
    val stops = remember(agg) { agg?.stops.orEmpty().sortedWith(compareBy({ dayIndexById[it.dayId] ?: 0 }, { it.order })) }
    val stopNameById = remember(stops) { stops.associate { it.id to it.name } }
    // remember：watchXxx() 每次调用都是新 Flow，不包就会每次重组重订阅
    val media by remember(tripId) { container.repo.watchMedia(tripId) }.collectAsState(initial = emptyList())
    var busy by remember { mutableStateOf<String?>(null) }
    var aiCaptions by remember { mutableStateOf(true) }
    var moveTarget by remember { mutableStateOf<MediaRef?>(null) }

    suspend fun runCaptions(photos: List<MediaRef>) {
        val llm = container.provider(AiFeature.CAPTION) ?: return
        // P1-4：两道并发（本地网关/远端 API 都吃得住 2 路；串行 N 张=N 倍延迟）
        val gate = kotlinx.coroutines.sync.Semaphore(2)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        kotlinx.coroutines.coroutineScope {
            photos.map { m ->
                launch(Dispatchers.IO) {
                    gate.acquire()
                    try {
                        val b64 = encodeScaledBase64(container.appCtx, m.uri, 640)
                        if (b64 != null) {
                            busy = "AI 配文 ${done.incrementAndGet()}/${photos.size}…"
                            val stopName = stopNameById[m.stopId ?: ""]
                            val caption = try {
                                generateCaption(llm, stopName, b64)?.caption
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null // 一张配文失败不影响其余
                            }
                            if (!caption.isNullOrBlank()) container.repo.updateMediaCaption(tripId, m, caption)
                        }
                    } finally {
                        gate.release()
                    }
                }
            }.joinAll()
        }
    }

    // 重点特色：按行程日期扫本机相册，每个缺照站点自动挑一张代表照（坐标命中优先，无坐标按日补给）
    suspend fun doAutoPick() {
        val a = container.repo.loadAggregate(tripId) ?: return
        val zone = java.time.ZoneId.systemDefault()
        val dayDates: Map<Int, java.time.LocalDate> = a.days.mapNotNull { d ->
            val s = d.date ?: a.trip.startDate?.let { st ->
                runCatching { java.time.LocalDate.parse(st).plusDays(d.index - 1L).toString() }.getOrNull()
            }
            s?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }?.let { d.index to it }
        }.toMap()
        if (dayDates.isEmpty()) {
            busy = "先在编辑器「设出发日期」（或给天排日期），才能按日期扫相册"
            return
        }
        val lo = dayDates.values.min(); val hi = dayDates.values.max()
        busy = "扫描相册 $lo ~ $hi …"
        val candidates = DevicePhotoScanner.scan(
            container.appCtx,
            lo.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            hi.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
        if (candidates.isEmpty()) {
            busy = "该日期段相册里没有照片（或相册权限未生效）"
            return
        }
        val dayIndexByDayId = a.days.associate { it.id to it.index }
        val haveMedia = media.mapNotNull { it.stopId }.toSet()
        val autoStops = stops
            .filter { it.coord != null && it.id !in haveMedia }
            .map { AutoPickStop(it.id, it.name, it.coord!!, dayIndexByDayId[it.dayId] ?: 0) }
        if (autoStops.isEmpty()) {
            busy = "有坐标的站点都已经挂上照片了"
            return
        }
        val dayRanges = dayDates.mapValues { (_, d) ->
            d.atStartOfDay(zone).toInstant().toEpochMilli() to d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }
        val picks = AutoPick.pickByStop(candidates, autoStops, dayRanges)
        if (picks.isEmpty()) {
            busy = "没挑到照片：相册里这些照片的日期/位置对不上站点"
            return
        }
        val refs = picks.entries.sortedBy { it.value.takenAtMs ?: 0L }.map { (sid, c) ->
            MediaRef(
                id = newId("md"),
                uri = c.uri,
                kind = c.kind,
                stopId = sid,
                takenAt = c.takenAtMs,
                exifCoord = c.coord,
                matchMethod = MediaMatchMethod.ExifCluster,
                durationMs = c.durationMs,
            )
        }
        container.repo.importMedia(tripId, refs)
        if (aiCaptions) runCaptions(refs.filter { it.kind == MediaKind.Photo })
        busy = "已自动挑好 ${refs.size} 站代表照，可继续手动补充或去生成影片"
    }

    // Android 14 可以只给部分照片：那时 READ_MEDIA_IMAGES 仍是拒绝，但选中的照片读得到
    val mediaPerms = when {
        android.os.Build.VERSION.SDK_INT >= 34 -> listOf(
            android.Manifest.permission.READ_MEDIA_IMAGES,
            android.Manifest.permission.READ_MEDIA_VIDEO,
            android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        android.os.Build.VERSION.SDK_INT >= 33 -> listOf(android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO)
        else -> listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val locationPerm = if (android.os.Build.VERSION.SDK_INT >= 29) listOf(android.Manifest.permission.ACCESS_MEDIA_LOCATION) else emptyList()
    fun granted(p: String) = androidx.core.content.ContextCompat.checkSelfPermission(container.appCtx, p) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    val autoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (mediaPerms.any(::granted)) scope.launch { doAutoPick() }
        else busy = "未获得相册权限：可在系统设置里开启后重试"
    }
    fun requestAutoPick() {
        val perms = mediaPerms + locationPerm
        if (perms.all(::granted)) scope.launch { doAutoPick() } else autoLauncher.launch(perms.toTypedArray())
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) {
            scope.launch {
                busy = "导入中…"
                val probe = MediaProbe(container.appCtx)
                val matchStops = stops.filter { it.coord != null }.map {
                    MatchStop(it.id, it.coord!!, dayIndexById[it.dayId] ?: 0, it.startMinutes, it.endMinutes)
                }
                val imported = ArrayList<MediaRef>()
                // P0-3：逐张 EXIF/视频元数据探测挪 IO；P1-4：probe 结果直接复用，不再二次探测
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    uris.forEach { uri ->
                        runCatching {
                            container.appCtx.contentResolver.takePersistableUriPermission(
                                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                            )
                        }
                        val kind = guessKind(container, uri)
                        val p = probe.probe(uri, kind)
                        val cand = MatchCandidate(uri.toString(), p.exifCoord, p.takenAtEpochMs?.let { MediaProbe.minutesOfDay(it) })
                        val res = MediaMatcher.match(cand, matchStops)
                        imported += probe.toMediaRef(
                            id = newId("md"),
                            tripId = tripId,
                            uri = uri.toString(),
                            kind = kind,
                            stopId = res.stopId,
                            method = if (res.stopId != null) MediaMatchMethod.ExifCluster else MediaMatchMethod.Manual,
                            probed = p,
                        )
                    }
                }
                container.repo.importMedia(tripId, imported)
                busy = null
                if (aiCaptions) runCaptions(imported.filter { it.kind == MediaKind.Photo })
                busy = null
            }
        }
    }

    // 选择器本身不需要权限，但没有位置权限就读不到照片坐标；拒绝也照样能选，只是要手动挂站
    val pickPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        picker.launch(arrayOf("image/*", "video/*"))
    }
    fun pickMedia() {
        val perms = mediaPerms + locationPerm
        if (locationPerm.all(::granted)) picker.launch(arrayOf("image/*", "video/*")) else pickPermLauncher.launch(perms.toTypedArray())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("行后媒体") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = { Button(onClick = onOpenFilm) { Text("生成影片") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { pickMedia() }) {
                    Text("选择照片/视频")
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = { requestAutoPick() }) {
                    Text("自动挑照片")
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = aiCaptions, onCheckedChange = { aiCaptions = it })
                Spacer(Modifier.width(8.dp))
                Text("AI 视觉配文", style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                "EXIF 能读就自动吸附到站点；读不到的进未归类池，可手动指定——两者都支持。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            busy?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 6.dp))
            }
            Spacer(Modifier.height(8.dp))
            val grouped = media.filter { it.stopId != null }.groupBy { it.stopId }
            val unassigned = media.filter { it.stopId == null }
            LazyColumn(Modifier.fillMaxSize()) {
                grouped.entries.sortedBy { e -> stops.indexOfFirst { it.id == e.key } }.forEach { (sid, list) ->
                    item(key = "h-$sid") {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(stopNameById[sid] ?: sid ?: "站点", style = MaterialTheme.typography.titleSmall)
                            Text("${list.size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                    items(list, key = { it.id }) { m -> MediaRow(m, stopNameById) { moveTarget = m } }
                }
                if (unassigned.isNotEmpty()) {
                    item(key = "h-un") {
                        Text(
                            "未归类池 ${unassigned.size}（不会进影片）",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    items(unassigned, key = { it.id }) { m -> MediaRow(m, stopNameById) { moveTarget = m } }
                }
                if (media.isEmpty()) {
                    item {
                        Text(
                            "还没有媒体。导入照片后系统会按 EXIF 位置+时间自动吸附；" +
                                "没有 EXIF 信息（比如截图、他人转发）也能导入并手动挂到站点。",
                            modifier = Modifier.padding(top = 24.dp),
                        )
                    }
                }
            }
        }
    }

    moveTarget?.let { m ->
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            title = { Text("挂到哪个站点？") },
            text = {
                LazyColumn {
                    item {
                        Text(
                            "保持未归类",
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        container.repo.assignMedia(tripId, m, null, MediaMatchMethod.Manual)
                                        moveTarget = null
                                    }
                                }.padding(vertical = 10.dp),
                        )
                    }
                    items(stops) { s ->
                        Text(
                            // 无坐标站也可手动挂（QA 要求）：影片拍摄时该站会被跳过，但归类不丢
                            if (s.coord == null) "${s.name}（未定位）" else s.name,
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        container.repo.assignMedia(tripId, m, s.id, MediaMatchMethod.Manual)
                                        moveTarget = null
                                    }
                                }.padding(vertical = 10.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { OutlinedButton(onClick = { moveTarget = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun MediaRow(m: MediaRef, stopNameById: Map<String, String>, onMove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onMove).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (m.kind == MediaKind.Video) "🎬" else "🖼️")
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                m.aiCaption ?: lastSegment(m.uri),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            val meta = buildString {
                if (m.matchMethod == MediaMatchMethod.ExifCluster) append("EXIF吸附 ")
                val dMs = m.durationMs
                if (dMs != null) append("· ${(dMs / 1000).toInt()}s ")
                if (m.takenAt == null) append("· 无拍摄时间")
            }
            if (meta.isNotBlank()) {
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        AssistChip(onClick = onMove, label = { Text("移动") })
    }
}

private fun lastSegment(uri: String): String = uri.substringAfterLast('/').substringAfterLast('%')

private fun guessKind(container: AppContainer, uri: Uri): MediaKind {
    val mime = container.appCtx.contentResolver.getType(uri)
    return if (mime?.startsWith("video") == true) MediaKind.Video else MediaKind.Photo
}

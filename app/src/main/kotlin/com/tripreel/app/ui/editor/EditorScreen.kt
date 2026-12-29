@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.tripreel.app.ui.editor

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.tripreel.app.analytics.FunnelEvent
import com.tripreel.app.data.SampleTrip
import com.tripreel.core.data.pipeline.WeatherService
import com.tripreel.core.domain.guide.NextStep
import com.tripreel.core.domain.guide.NextSteps
import com.tripreel.core.domain.guide.StepKind
import com.tripreel.core.domain.leg.LegSync
import com.tripreel.core.domain.leg.StopLayout
import com.tripreel.core.domain.weather.ClothingAdvice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.core.ai.generatePacking
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripRepository
import com.tripreel.core.domain.checkup.AltitudeTable
import com.tripreel.core.domain.checkup.CheckupEngine
import com.tripreel.core.domain.checkup.DayCheckInput
import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.domain.checkup.RoadbookNumbers.kmDuration
import com.tripreel.core.domain.export.RoadbookExporter
import com.tripreel.core.domain.geo.Geo
import com.tripreel.core.model.CheckupFinding
import com.tripreel.core.model.CheckupLevel
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.PackingItem
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.Stop
import com.tripreel.core.model.StayType
import com.tripreel.core.model.TransportMode
import com.tripreel.core.track.GpxAssign
import com.tripreel.core.track.GpxParser
import com.tripreel.core.track.Track
import com.tripreel.core.track.TrackPoint
import com.tripreel.feature.map.StopMarker
import com.tripreel.feature.map.TripMapView
import com.tripreel.app.tracker.TrackRecorder
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyColumnState
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 行程编辑器：站点/路段时间轴 + 下一步引导 + 行程检查 + 天气穿衣 + 打包 + 路书/海报导出。
 *
 * 交互原则：首屏只回答「下一步该干什么」；十几个功能收进右上角 ⋮；
 * 所有反馈走 Snackbar；任何站点变动都经 [applyStopEdit]，保证路段永远和站序一致。
 */
@Composable
fun EditorScreen(
    tripId: String,
    container: AppContainer,
    back: () -> Unit,
    onOpenMap: () -> Unit = {},
    onOpenMedia: () -> Unit = {},
    onOpenFilm: () -> Unit = {},
    onOpenExpense: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var agg by remember { mutableStateOf<TripAggregate?>(null) }
    var findings by remember { mutableStateOf<List<CheckupFinding>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var showPacking by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    var gpxTrack by remember { mutableStateOf<Track?>(null) }
    var addStopDayId by remember { mutableStateOf<String?>(null) }
    var editStop by remember { mutableStateOf<Stop?>(null) }
    var datePick by remember { mutableStateOf(false) }
    var wizardTrack by remember { mutableStateOf<Track?>(null) }
    var undoStop by remember { mutableStateOf<Stop?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var packingCount by remember { mutableStateOf(0) }
    var mediaCount by remember { mutableStateOf(0) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(reloadKey) { agg = container.repo.loadAggregate(tripId) }

    // 「下一步」卡要知道有没有打包清单/照片；打包对话框关闭后也要刷新
    LaunchedEffect(reloadKey, showPacking) {
        packingCount = container.repo.watchPacking(tripId).first().size
        mediaCount = container.repo.mediaOnce(tripId).size
    }

    // 自动增强（一次）：进编辑器静默跑行程检查；有出发日期且缺天气，就用高德预报/AI 气候参考补一次
    var autoDone by remember { mutableStateOf(false) }
    LaunchedEffect(agg) {
        val a = agg ?: return@LaunchedEffect
        if (autoDone) return@LaunchedEffect
        autoDone = true
        findings = runCheckup(a)
        if (container.weatherAvailable() && a.trip.startDate != null && a.days.any { it.weather == null }) {
            val r = refreshWeatherSafely(container, tripId)
            if (r != null && r.total > 0) reloadKey++
        }
    }

    // 编辑后自动补测新增路段（只测缺 planned 的，命中缓存零请求）。
    // 每次新编辑先取消上一次：过期的测量结果不能把已被重排掉的路段写回库。
    var measureJob by remember { mutableStateOf<Job?>(null) }
    fun measureNewLegs(pendingLegs: Int) {
        measureJob?.cancel()
        if (pendingLegs <= 0 || !container.amapConfigured()) return
        measureJob = scope.launch {
            try {
                container.measure.measureTrip(container.repo, tripId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 补测失败不打扰用户：路段仍显示「还没核对路线」，菜单里可手动再核对
            }
            reloadKey++
        }
    }

    // ---- 反馈：所有状态消息走 Snackbar，滚动列表不再被一行文字顶着走 ----
    LaunchedEffect(status) {
        val msg = status ?: return@LaunchedEffect
        val gone = undoStop?.takeIf { msg.startsWith("已删除") }
        val result = snackbar.showSnackbar(
            message = msg,
            actionLabel = if (gone != null) "撤销" else null,
            withDismissAction = gone == null,
            // 以「…」结尾的是进行中状态：常驻到被结果替换；带撤销的留长一点
            duration = when {
                gone != null -> SnackbarDuration.Long
                msg.endsWith("…") -> SnackbarDuration.Indefinite
                else -> SnackbarDuration.Short
            },
        )
        if (result == SnackbarResult.ActionPerformed && gone != null) {
            undoStop = null
            val cur = container.repo.loadAggregate(tripId) ?: return@LaunchedEffect
            val pending = applyStopEdit(container.repo, cur, listOf(gone), emptySet())
            reloadKey++
            measureNewLegs(pending)
            status = "已恢复「${gone.name}」"
            return@LaunchedEffect
        }
        if (status == msg) status = null
    }

    val gpxLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val xml = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                    } ?: error("无法读取文件")
                    gpxTrack = GpxParser.parse(xml)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status = "GPX 解析失败：${e.message?.take(80)}"
                }
            }
        }
    }

    // App 内录轨迹：停止后复用 gpxTrack 确认弹窗 → GpxAssign 入 Leg.actual
    val recState by TrackRecorder.state.collectAsState()
    val recPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) TrackRecorder.start(context, tripId)
        else status = "没有定位权限，无法录制轨迹"
    }

    // 拖拽重排：「天头 + 站」拍平成一列；站可拖到任何天头之下（跨天），松手后由 StopLayout 反推归属
    var rows by remember { mutableStateOf<List<EditorRow>>(emptyList()) }
    LaunchedEffect(agg) {
        val a = agg ?: return@LaunchedEffect
        val byDay = a.stops.groupBy { it.dayId }
        rows = a.days.sortedBy { it.index }.flatMap { d ->
            listOf(EditorRow.Day(d)) + byDay[d.id].orEmpty().sortedBy { it.order }.map { EditorRow.Stop(it) }
        }
    }
    val lazyState = rememberLazyListState()
    val reorderState = rememberReorderableLazyColumnState(lazyState) { from, to ->
        val list = rows.toMutableList()
        val moving = list.getOrNull(from.index) as? EditorRow.Stop ?: return@rememberReorderableLazyColumnState
        // 只禁止拖到第一个天头之上（那里没有「天」可归属）
        val target = to.index.coerceIn(1, list.size - 1)
        if (target != from.index) {
            list.removeAt(from.index)
            list.add(target, moving)
            rows = list
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) // 每越过一行轻震一下
        }
    }
    // 库的 isAnyItemDragging 是普通函数非 State（2.3.2 镜像实为旧 API），用把手回调自持拖动状态
    var dragging by remember { mutableStateOf(false) }
    var draggingId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(dragging) {
        if (dragging) return@LaunchedEffect
        val a = agg ?: return@LaunchedEffect
        val layout = rows.map { r ->
            when (r) {
                is EditorRow.Day -> StopLayout.Item.DayHeader(r.day.id)
                is EditorRow.Stop -> StopLayout.Item.StopRef(r.stop.id)
            }
        }
        val changed = StopLayout.assign(layout, a.stops)
        if (changed.isEmpty()) return@LaunchedEffect
        val oldDay = a.stops.associate { it.id to it.dayId }
        val crossDay = changed.any { oldDay[it.id] != it.dayId }
        val pending = applyStopEdit(container.repo, a, changed, emptySet())
        undoStop = null
        status = (if (crossDay) "已跨天调整" else "已调整顺序") + when {
            pending == 0 -> "，路段已跟着更新"
            container.amapConfigured() -> "，$pending 段路线待核对（自动核对中）"
            else -> "，$pending 段路线待核对（配高德 Key 后可核对）"
        }
        reloadKey++
        measureNewLegs(pending)
    }

    // ---- 动作：⋮ 菜单与「下一步」卡共用 ----
    fun doMeasure() {
        if (!container.amapConfigured()) { status = "没配高德 Key，没法核对路线（文字版照常可用，配 Key 后再来）"; return }
        scope.launch {
            status = "核对路线中…"
            val s = container.measure.measureTrip(container.repo, tripId)
            status = "已核对 ${s.measuredPlanned} 段，估算 ${s.estimated} 段" + if (s.skipped > 0) "，${s.skipped} 段缺坐标没法算" else ""
            reloadKey++
        }
    }

    fun doWeather() {
        val a = agg ?: return
        if (!container.weatherAvailable()) { status = "天气需要高德 Key（真实预报）或 AI Key（气候参考），请先在设置里配置一个"; return }
        if (a.trip.startDate == null) { status = "先设出发日期才能查天气"; return }
        scope.launch {
            status = "查询天气中…"
            val r = refreshWeatherSafely(container, tripId)
            status = when {
                r == null -> "天气查询失败，稍后再试"
                r.total == 0 -> "没有可补的天气（日期已过，或需先配高德/AI Key）"
                r.climate == 0 -> "已更新 ${r.forecast} 天真实预报"
                r.forecast == 0 -> "已补 ${r.climate} 天「气候参考」（典型气温，非预报；临近出发再点一次换成真实预报）"
                else -> "真实预报 ${r.forecast} 天 + 气候参考 ${r.climate} 天"
            }
            reloadKey++
        }
    }

    fun doCheckup() {
        val a = agg ?: return
        findings = runCheckup(a)
        scope.launch { lazyState.animateScrollToItem(0) }
    }

    fun doPacking() {
        val a = agg ?: return
        scope.launch {
            // 已有清单直接打开（勾选打卡是主用途）；空才生成
            val existing = container.repo.watchPacking(tripId).first()
            if (existing.isNotEmpty()) { showPacking = true; return@launch }
            val llm = container.provider(AiFeature.PACKING)
            if (llm == null) {
                // 无大模型兜底：内置模板按天气/海拔/自驾/天数规则生成，配 Key 后可重新智能生成
                val picks = com.tripreel.core.domain.packing.PackingTemplate.build(
                    dayWeather = a.days.map { d -> Triple(d.weather?.text, d.weather?.lowC, d.weather?.highC) },
                    altitudeM = AltitudeTable.lookup(a.trip.destination),
                    selfDriving = a.trip.transportMode == TransportMode.Car,
                    days = a.days.size,
                )
                container.repo.replacePacking(
                    tripId,
                    picks.mapIndexed { i, p -> PackingItem("pk-$i", tripId, group = p.category, name = if (p.essential) "★${p.name}" else p.name) },
                )
                showPacking = true
                status = "已按天气/海拔/自驾规则生成基础清单（设置里配 AI Key 可重新智能生成）"
                return@launch
            }
            status = "打包清单生成中…"
            try {
                val draft = generatePacking(llm, packingSummary(a))
                container.repo.replacePacking(
                    tripId,
                    draft.items.mapIndexed { i, p ->
                        PackingItem("pk-$i", tripId, group = p.category.ifBlank { "通用" }, name = if (p.essential) "★${p.name}" else p.name)
                    },
                )
                showPacking = true
                status = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "生成失败：${e.message?.take(80)}。可以稍后重试"
            }
        }
    }

    fun doAddDay() {
        scope.launch {
            val cur = container.repo.loadAggregate(tripId) ?: return@launch
            val last = cur.days.maxByOrNull { it.index }
            val idx = (last?.index ?: 0) + 1
            val nextDate = last?.date?.let { runCatching { java.time.LocalDate.parse(it).plusDays(1).toString() }.getOrNull() }
            // 定向写：＋一天只写 trip 计数 + 新 day 一行
            container.repo.appendDay(
                cur.trip.copy(days = idx),
                Day(
                    id = "$tripId-d$idx-${System.currentTimeMillis() % 1000}",
                    tripId = tripId, index = idx, date = nextDate, city = last?.city,
                ),
            )
            status = "已加 Day $idx${nextDate?.let { "（$it）" } ?: ""}"
            reloadKey++
        }
    }

    fun doRoadbook() {
        val a = agg ?: return
        scope.launch {
            val withMaps = container.amapConfigured()
            if (withMaps) status = "生成地图版路书：逐天抓取静态地图…"
            val maps = if (withMaps) softly { buildDayMaps(container, a) } ?: emptyMap() else emptyMap()
            val html = RoadbookExporter.render(
                a.trip, a.days, a.stops, a.legs, container.toGcj, java.time.LocalDate.now().toString(),
                maps, AltitudeTable.lookup(a.trip.destination),
            )
            status = if (withMaps && maps.isEmpty()) "静态地图没抓到（检查高德 Key/网络），已导出文字版" else null
            container.funnel.hit(FunnelEvent.RoadbookExported)
            shareRoadbook(context, tripId, html)
        }
    }

    fun doPoster() {
        val a = agg ?: return
        scope.launch {
            status = "生成海报…"
            val png = if (container.amapConfigured()) softly { buildOverviewMap(container, a) } else null
            val out = withContext(Dispatchers.IO) {
                val bmp = com.tripreel.app.ui.poster.RoadbookPoster.render(
                    a.trip, a.days, a.stops, a.legs,
                    findings?.let { com.tripreel.app.ui.checkup.CheckupScore.score(it) },
                    png, java.time.LocalDate.now().toString(),
                )
                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                val f = File(dir, "poster-${System.currentTimeMillis()}.png")
                f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                f
            }
            status = if (container.amapConfigured() && png == null) "静态地图没抓到，海报为纯文字版" else null
            container.funnel.hit(FunnelEvent.PosterMade)
            sharePoster(context, out)
        }
    }

    fun doWizard() {
        val tr = agg?.let { buildWizardTrack(it) }
        if (tr == null) status = "旅程回放需要至少两个带坐标的地点（先给地点「定位」）" else wizardTrack = tr
    }

    fun doRecord() {
        if (recState.recording) {
            val file = TrackRecorder.stopAndExport(context)
            if (file == null) {
                status = "没录到有效轨迹点（GPS 未定位？到户外开阔处再试）"
            } else {
                scope.launch {
                    try {
                        gpxTrack = GpxParser.parse(file.readText())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = "录制轨迹解析失败：${e.message?.take(60)}"
                    }
                }
            }
        } else {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (granted) TrackRecorder.start(context, tripId) else recPermLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun runStep(kind: StepKind) {
        val a = agg ?: return
        when (kind) {
            // 加到最空的一天（并列取靠前的天）
            StepKind.AddStops -> addStopDayId = a.days.minByOrNull { d -> a.stops.count { it.dayId == d.id } * 1000 + d.index }?.id
            StepKind.SetDate -> datePick = true
            StepKind.MeasureRoutes -> doMeasure()
            StepKind.Packing -> doPacking()
            StepKind.Roadbook -> doRoadbook()
            StepKind.ImportMedia -> onOpenMedia()
            StepKind.Film -> onOpenFilm()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(agg?.trip?.name ?: "行程", maxLines = 1) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                actions = {
                    IconButton(onClick = onOpenMap) { Icon(Icons.Default.Map, contentDescription = "地图总览") }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, contentDescription = "更多功能") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            val close = { menuOpen = false }
                            MenuHeader("出发前")
                            MenuEntry(agg?.trip?.startDate?.let { "改出发日期（$it）" } ?: "设出发日期", close) { datePick = true }
                            MenuEntry("行程检查（风险体检）", close) { doCheckup() }
                            MenuEntry("核对路线耗时", close) { doMeasure() }
                            MenuEntry("刷新天气", close) { doWeather() }
                            MenuEntry("打包清单", close) { doPacking() }
                            MenuEntry("导出路书", close) { doRoadbook() }
                            MenuEntry("生成海报", close) { doPoster() }
                            MenuEntry("台账（记账 / AA）", close) { onOpenExpense() }
                            MenuEntry("＋ 加一天", close) { doAddDay() }
                            HorizontalDivider()
                            MenuHeader("旅行后")
                            MenuEntry("行后媒体（挂照片）", close) { onOpenMedia() }
                            MenuEntry("生成旅行影片", close) { onOpenFilm() }
                            MenuEntry("导入 GPX 轨迹", close) { gpxLauncher.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "text/plain")) }
                            MenuEntry("旅程回放（无 GPS 也能成片）", close) { doWizard() }
                            MenuEntry(
                                if (recState.recording) "停止录制（${recState.points}点·${"%.1f".format(recState.km)}km）" else "录制轨迹",
                                close,
                            ) { doRecord() }
                        }
                    }
                },
            )
        },
    ) { pad ->
        val a = agg
        if (a == null) {
            Column(Modifier.padding(pad).fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) { Text("加载中…") }
            return@Scaffold
        }
        val legFrom = a.legs.associateBy { it.fromStopId }
        val next = remember(a, packingCount, mediaCount) {
            NextSteps.compute(a.trip, a.days, a.stops, a.legs, packingCount, mediaCount, container.amapConfigured(), java.time.LocalDate.now())
        }
        // 拖拽中告诉用户「松手会放到哪一天」：在 rows 里从被拖的站向上找最近的天头
        val dropHint = draggingId?.let { id ->
            val idx = rows.indexOfFirst { it is EditorRow.Stop && it.stop.id == id }
            val dayRow = (idx downTo 0).firstNotNullOfOrNull { rows.getOrNull(it) as? EditorRow.Day }
            dayRow?.let { "放到 Day ${it.day.index}" + (it.day.city?.takeIf { c -> c.isNotBlank() }?.let { c -> " · $c" } ?: "") }
        }
        Box(Modifier.padding(pad).fillMaxSize()) {
            LazyColumn(
                state = lazyState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 96.dp),
            ) {
                if (tripId == SampleTrip.ID) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                            Column(Modifier.padding(14.dp), Arrangement.spacedBy(4.dp)) {
                                Text("🎁 这是一份示例旅程，随便玩", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "① 长按地点左侧的把手，拖到别的位置甚至别的天——路线会自动重算\n" +
                                        "② 点右上角 ⋮ →「导出路书」，看分享出去的样子\n" +
                                        "③ 点地点右侧 ⋮ → 删除，再点底部「撤销」\n" +
                                        "玩够了回首页删除它，做你自己的行程。",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }

                item { NextStepCard(next, onClick = { runStep(next.kind) }) }

                findings?.let { list ->
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(Modifier.padding(12.dp), Arrangement.spacedBy(6.dp)) {
                                Text("行程检查结果（${list.size}）", style = MaterialTheme.typography.titleMedium)
                                if (list.isEmpty()) Text("全部通过：里程、节奏、海拔、节假日都没问题", color = Color(0xFF2E7D32))
                                list.forEach { f -> FindingRow(f) }
                            }
                        }
                    }
                }

                tripGuide(a)?.let { lines ->
                    item {
                        var open by remember { mutableStateOf(false) }
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(Modifier.clickable { open = !open }.padding(12.dp), Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "🧭 路线与旅行贴士（${lines.size} 条）" + if (open) " ▾" else " ▸",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                if (open) {
                                    lines.forEach { line -> Text(line, style = MaterialTheme.typography.bodyMedium) }
                                } else {
                                    Text(lines.first(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                            }
                        }
                    }
                }

                items(rows, key = { it.key }) { row ->
                    when (row) {
                        is EditorRow.Day -> {
                            val d = row.day
                            Spacer(Modifier.height(6.dp))
                            val w = d.weather
                            val dayStops = a.stops.count { it.dayId == d.id }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    buildString {
                                        append("Day ${d.index}")
                                        d.date?.let { append(" · ${it.takeLast(5)}") }
                                        d.title?.let { append(" · $it") }
                                        d.city?.let { append(" · $it") }
                                        w?.let {
                                            append("　${it.text} ${it.lowC?.let { l -> "$l~" } ?: ""}${it.highC?.let { h -> "${h}℃" } ?: ""}")
                                            if (it.isClimateReference) append("（气候参考）")
                                        }
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (dayStops == 0 && a.days.size > 1) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            val cur = container.repo.loadAggregate(tripId) ?: return@launch
                                            val reindexed = cur.days.filter { it.id != d.id }.sortedBy { it.index }
                                                .mapIndexed { i, day -> day.copy(index = i + 1) }
                                            container.repo.saveAggregate(cur.copy(trip = cur.trip.copy(days = reindexed.size), days = reindexed))
                                            status = "已删除空的 Day ${d.index}"
                                            reloadKey++
                                        }
                                    }) { Text("删除这天") }
                                }
                                TextButton(onClick = { addStopDayId = d.id }) { Text("＋ 加地点") }
                            }
                            ClothingAdvice.forDay(w)?.let { adv ->
                                Text(
                                    "👕 ${adv.outfit}" + adv.notes.joinToString("") { "\n· $it" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (dayStops == 0) {
                                Text(
                                    "这天还空着——点「＋ 加地点」搜索添加；已有的地点可在它的 ⋮ → 编辑 里改「所在天」",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        is EditorRow.Stop -> {
                            val s = row.stop
                            ReorderableItem(reorderState, key = s.id) { isDragging ->
                                StopRow(
                                    s, legFrom[s.id],
                                    dragging = isDragging,
                                    dragModifier = Modifier.longPressDraggableHandle(
                                        onDragStarted = {
                                            dragging = true
                                            draggingId = s.id
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDragStopped = { dragging = false; draggingId = null },
                                    ),
                                    onMoveUp = {
                                        scope.launch {
                                            val pending = moveStop(container.repo, a, s, -1)
                                            if (pending == null) status = "已经是当天第一个了" else { undoStop = null; reloadKey++; measureNewLegs(pending) }
                                        }
                                    },
                                    onMoveDown = {
                                        scope.launch {
                                            val pending = moveStop(container.repo, a, s, +1)
                                            if (pending == null) status = "已经是当天最后一个了" else { undoStop = null; reloadKey++; measureNewLegs(pending) }
                                        }
                                    },
                                    onDelete = {
                                        scope.launch {
                                            val pending = applyStopEdit(container.repo, a, emptyList(), setOf(s.id))
                                            undoStop = s
                                            status = "已删除「${s.name}」，前后地点已自动衔接"
                                            reloadKey++
                                            measureNewLegs(pending)
                                        }
                                    },
                                    onCycleMode = {
                                        scope.launch {
                                            cycleLegMode(container.repo, a, legFrom[s.id])
                                            status = "交通方式已切换，旧的路线数据已清除"
                                            reloadKey++
                                            measureNewLegs(1)
                                        }
                                    },
                                    onEdit = { editStop = s },
                                )
                            }
                        }
                    }
                }

                item {
                    TextButton(onClick = { doAddDay() }, modifier = Modifier.fillMaxWidth()) { Text("＋ 再加一天") }
                }
            }
            if (dropHint != null) {
                Surface(
                    Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    shadowElevation = 6.dp,
                ) {
                    Text(
                        dropHint,
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    if (showPacking) {
        PackingDialog(tripId, container, onDismiss = { showPacking = false })
    }

    // 出发日期：起草时没填，编辑器随时补——同步排好每天 date 并顺手补天气
    if (datePick) {
        val state = androidx.compose.material3.rememberDatePickerState(
            initialSelectedDateMillis = agg?.trip?.startDate?.let { s ->
                runCatching { java.time.LocalDate.parse(s).toEpochDay() * 86_400_000L }.getOrNull()
            },
        )
        androidx.compose.material3.DatePickerDialog(
            onDismissRequest = { datePick = false },
            confirmButton = {
                TextButton(onClick = {
                    val millis = state.selectedDateMillis
                    datePick = false
                    if (millis != null) {
                        // DatePicker 返回 UTC 午夜毫秒：按 UTC 还原，atZone(systemDefault) 会差一天
                        val start = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                        scope.launch {
                            val cur = container.repo.loadAggregate(tripId) ?: return@launch
                            // 定向更新：只写 trip 一行 + days 若干行
                            container.repo.setStartDate(
                                cur.trip.copy(startDate = start.toString()),
                                cur.days.map { d -> d.copy(date = start.plusDays((d.index - 1).toLong()).toString()) },
                            )
                            if (container.weatherAvailable()) {
                                status = "出发日期已设为 $start，正在查询天气…"
                                val r = refreshWeatherSafely(container, tripId)
                                status = "出发日期 $start · 真实预报 ${r?.forecast ?: 0} 天 + 气候参考 ${r?.climate ?: 0} 天"
                            } else {
                                status = "出发日期已设为 $start（天气需要先配高德 Key 或 AI Key）"
                            }
                            reloadKey++
                        }
                    }
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { datePick = false }) { Text("取消") } },
        ) {
            androidx.compose.material3.DatePicker(state = state, showModeToggle = false)
        }
    }

    gpxTrack?.let { tr ->
        AlertDialog(
            onDismissRequest = { gpxTrack = null },
            title = { Text("导入轨迹${tr.name?.let { " · $it" } ?: ""}") },
            text = {
                Text(
                    buildString {
                        append("${tr.points.size} 个点 · ${com.tripreel.core.domain.checkup.RoadbookNumbers.km(tr.distanceKm)}")
                        tr.movingAvgKmh?.let { append(" · 移动均速 ${it.toInt()}km/h") }
                        append("\n推断载具：${tr.inferredMode.label}")
                        append("\n\n将按各段里程占比把实拍轨迹写入 actual（规划路线保留）。影片与地图优先使用实拍线。")
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    gpxTrack = null
                    scope.launch {
                        val a2 = container.repo.loadAggregate(tripId) ?: return@launch
                        val ordered = GpxAssign.orderedLegs(a2.legs, a2.stops, a2.days.associate { it.id to it.index })
                        if (ordered.isEmpty()) {
                            status = "没有可写入的段：先给地点定位，相邻地点之间才会有路段"
                            return@launch
                        }
                        val applied = GpxAssign.applyTrack(tr, ordered, a2.stops.associateBy { it.id }, java.time.LocalDate.now().toString())
                        applied.forEach { container.repo.upsertLeg(tripId, it) }
                        status = "已写入 ${applied.size} 段实拍轨迹（影片/地图将优先使用）"
                        reloadKey++
                    }
                }) { Text("应用") }
            },
            dismissButton = { TextButton(onClick = { gpxTrack = null }) { Text("取消") } },
        )
    }

    // 旅程回放向导：无 GPS 也能让影片沿真实路线走（站序+核对过的/规划的路线拼轨迹，预览后应用）
    wizardTrack?.let { tr ->
        AlertDialog(
            onDismissRequest = { wizardTrack = null },
            title = { Text("旅程回放") },
            text = {
                Column {
                    Text(
                        "用行程拼一条回放轨迹：${tr.points.size} 个点 · ${com.tripreel.core.domain.checkup.RoadbookNumbers.km(tr.distanceKm)}。" +
                            "应用后影片与地图沿真实路线播放（站间优先核对过的线，缺则规划线，再缺走直线）。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    WizardPreview(container, tr)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    wizardTrack = null
                    scope.launch {
                        val a2 = container.repo.loadAggregate(tripId) ?: return@launch
                        val ordered = GpxAssign.orderedLegs(a2.legs, a2.stops, a2.days.associate { it.id to it.index })
                        if (ordered.isEmpty()) {
                            status = "没有可写入的段：先给地点定位"
                            return@launch
                        }
                        val applied = GpxAssign.applyTrack(tr, ordered, a2.stops.associateBy { it.id }, java.time.LocalDate.now().toString())
                        applied.forEach { container.repo.upsertLeg(tripId, it) }
                        status = "回放轨迹已写入 ${applied.size} 段实拍线——去「生成旅行影片」看效果"
                        reloadKey++
                    }
                }) { Text("应用") }
            },
            dismissButton = { TextButton(onClick = { wizardTrack = null }) { Text("取消") } },
        )
    }

    addStopDayId?.let { dayId ->
        val cur = agg
        if (cur == null) {
            addStopDayId = null
        } else {
            AddStopDialog(
                tripId = tripId,
                dayId = dayId,
                defaultCity = cur.days.firstOrNull { it.id == dayId }?.city ?: cur.trip.destination ?: "",
                container = container,
                // 关闭时带回「已添加 N 站」；有新增就自动补测新路段
                onDone = { msg ->
                    status = msg.ifBlank { null }
                    reloadKey++
                    if (msg.isNotBlank()) { undoStop = null; measureNewLegs(1) }
                },
                onDismiss = { addStopDayId = null },
            )
        }
    }

    editStop?.let { target ->
        EditStopDialog(
            tripId = tripId,
            stop = target,
            cityHint = agg?.days?.firstOrNull { it.id == target.dayId }?.city ?: agg?.trip?.destination,
            days = agg?.days.orEmpty(),
            container = container,
            onDone = { msg -> status = msg; editStop = null; reloadKey++ },
            onPending = { n -> measureNewLegs(n) },
            onDismiss = { editStop = null },
        )
    }
}

// ---------- 站点编辑（本地即时改，保存后提示重测） ----------

/** 编辑器拖拽行的扁平模型：天头不可拖，站行可拖 */
private sealed class EditorRow {
    abstract val key: String
    data class Day(val day: com.tripreel.core.model.Day) : EditorRow() { override val key = "day-${day.id}" }
    data class Stop(val stop: com.tripreel.core.model.Stop) : EditorRow() { override val key = stop.id }
}

/**
 * 站点变更的统一落库口：按「变更后的站集合」用 LegSync 重算路段（仍相邻的保留已核对的几何，
 * 新相邻的待核对，不再相邻的丢弃），站与路段在同一事务里写，读者看不到「站变了路段没跟上」的中间态。
 * 也避免整包 saveAggregate 把后台天气回填的结果盖回去。
 * @return 变更后仍待核对（planned==null）的路段数，调用方据此决定要不要自动补测
 */
private suspend fun applyStopEdit(repo: TripRepository, a: TripAggregate, upserts: List<Stop>, deleteIds: Set<String>): Int {
    val byId = a.stops.associateBy { it.id }.toMutableMap()
    deleteIds.forEach { byId.remove(it) }
    upserts.forEach { byId[it.id] = it }
    val legs = LegSync.resync(a.days, byId.values.toList(), a.legs)
    repo.editStops(a.trip.id, upserts, deleteIds.toList(), legs)
    return legs.count { it.planned == null }
}

/** ↑↓ 在当天内换位。已在边界返回 null；否则返回待核对路段数。 */
private suspend fun moveStop(repo: TripRepository, agg: TripAggregate, s: Stop, dir: Int): Int? {
    val ds = agg.stops.filter { it.dayId == s.dayId }.sortedBy { it.order }
    val i = ds.indexOfFirst { it.id == s.id }
    val j = i + dir
    if (i < 0 || j < 0 || j >= ds.size) return null
    val swapped = ds.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
        .mapIndexed { idx, st -> st.copy(order = idx + 1) }
    return applyStopEdit(repo, agg, swapped, emptySet())
}

/** 失败降级为 null，但绝不吞协程取消（runCatching 会把取消当普通失败吃掉，页面退出后协程还在发请求）。 */
private suspend inline fun <T> softly(block: () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

/** 天气回填：失败返回 null（天气是增强项，不该让编辑器报错），但绝不吞协程取消。 */
private suspend fun refreshWeatherSafely(container: AppContainer, tripId: String): WeatherService.Result? =
    softly { container.weather.refreshDetailed(tripId) }

/** 「路线与旅行贴士」卡的内容；全空返回 null（旧行程没 meta 又没天气时不显示空卡）。 */
private fun tripGuide(a: TripAggregate): List<String>? {
    val m = a.trip.meta
    val lines = ArrayList<String>()
    if (m.waypoints.isNotEmpty()) {
        lines += "路线：" + m.routeLabel(a.trip.origin, a.trip.destination) +
            (if (!m.originHasStops && !a.trip.origin.isNullOrBlank()) "（${a.trip.origin} 仅出发）" else "") +
            (if (!m.destinationHasStops && !a.trip.destination.isNullOrBlank()) "（${a.trip.destination} 仅到达）" else "")
    }
    if (m.alongRoute) lines += "已安排沿途顺路景点"
    ClothingAdvice.tripNotes(a.days.map { it.weather }, AltitudeTable.lookup(a.trip.destination)).forEach { lines += "🌤 $it" }
    m.climateNotes.forEach { lines += "🌡 $it" }
    m.tips.forEach { lines += "• $it" }
    return lines.takeIf { it.isNotEmpty() }
}

/** 顶部「下一步」卡：一个主行动 + 一句话理由，替代原来三排横滚的十几个按钮。 */
@Composable
private fun NextStepCard(step: NextStep, onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("下一步", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(step.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(step.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(step.title) }
            Text(
                "其他功能（行程检查、天气、路书、台账、影片…）在右上角 ⋮",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun MenuHeader(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** ⋮ 菜单项：先收起菜单再执行动作。顶层 composable，避免在 DropdownMenu lambda 里定义局部 composable。 */
@Composable
private fun MenuEntry(label: String, close: () -> Unit, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = { close(); onClick() })
}

private suspend fun cycleLegMode(repo: TripRepository, agg: TripAggregate, leg: Leg?) {
    if (leg == null) return
    val modes = listOf(
        TransportMode.Car, TransportMode.HighspeedRail, TransportMode.Train, TransportMode.Flight,
        TransportMode.Bus, TransportMode.Subway, TransportMode.Ferry, TransportMode.Walk,
        TransportMode.Bicycle, TransportMode.Other,
    )
    val next = modes[(modes.indexOf(leg.mode) + 1).let { if (it < 1) 0 else it } % modes.size]
    // 换载具后清旧里程（基于旧载具不再有效），核对路线只重算缺 planned 的段
    repo.upsertLeg(agg.trip.id, leg.copy(mode = next, planned = null, actual = null, note = "方式已改，待核对"))
}

private fun parseHm(text: String): Int? {
    val m = Regex("""(\d{1,2})[:：](\d{2})""").find(text) ?: return null
    val h = m.groupValues[1].toIntOrNull() ?: return null
    val mi = m.groupValues[2].toIntOrNull() ?: return null
    if (h > 23 || mi > 59) return null
    return h * 60 + mi
}

private suspend fun saveStop(
    repo: TripRepository, tripId: String, stop: Stop,
    name: String, type: StayType, start: Int?, end: Int?, ticket: Double?, notes: String?,
) {
    // P1-2 定向更新：编辑一站只写 stops 一行
    repo.updateStop(
        tripId,
        stop.copy(
            name = name.trim(), type = type,
            startMinutes = start, endMinutes = end,
            ticketYuan = ticket, notes = notes?.trim()?.ifBlank { null },
        ),
    )
}

@Composable
private fun EditStopDialog(
    tripId: String,
    stop: Stop,
    cityHint: String?,
    days: List<Day>,
    container: AppContainer,
    onDone: (String) -> Unit,
    /** 保存后仍待核对的路段数（调用方据此触发自动补测）。 */
    onPending: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var targetDayId by remember { mutableStateOf(stop.dayId) }
    var name by remember { mutableStateOf(stop.name) }
    var type by remember { mutableStateOf(stop.type) }
    var startText by remember { mutableStateOf(stop.startMinutes?.let { clock(it) } ?: "") }
    var endText by remember { mutableStateOf(stop.endMinutes?.let { clock(it) } ?: "") }
    var ticketText by remember { mutableStateOf(stop.ticketYuan?.let { tk -> if (tk == tk.toLong().toDouble()) tk.toLong().toString() else tk.toString() } ?: "") }
    var notesText by remember { mutableStateOf(stop.notes ?: "") }
    var err by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<com.tripreel.core.amap.AmapPoi>?>(null) }
    var searching by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑站点") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true)
                if (stop.coord == null) {
                    Text("该站无坐标（不进地图与影片）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                scope.launch {
                                    searching = true; err = null
                                    candidates = try {
                                        container.amap.searchPlace(name.trim(), cityHint?.takeIf { c -> c.isNotBlank() }, limit = 6)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        err = "搜索失败：${e.message?.take(60)}"; null
                                    }
                                    searching = false
                                }
                            },
                            enabled = container.amapConfigured() && !searching && name.isNotBlank(),
                        ) { Text(if (searching) "搜索中…" else "搜索高德定位") }
                        if (!container.amapConfigured()) Text("需高德 Key", style = MaterialTheme.typography.labelSmall)
                    }
                    candidates?.let { list ->
                        if (list.isEmpty()) Text("没有结果，换个名称试试", style = MaterialTheme.typography.bodySmall)
                        list.forEach { poi ->
                            TextButton(onClick = {
                                scope.launch {
                                    // P1-2 定向更新：补坐标转正只写本站一行
                                    container.repo.updateStop(
                                        tripId,
                                        stop.copy(
                                            name = poi.name.ifBlank { name.trim() },
                                            coord = poi.location, amapPoiId = poi.id, verified = true,
                                            openTime = poi.openTime ?: stop.openTime,
                                        ),
                                    )
                                    // 有了坐标就进入游览链：补上与前后站的路段
                                    container.repo.loadAggregate(tripId)?.let { a -> onPending(applyStopEdit(container.repo, a, emptyList(), emptySet())) }
                                    onDone("已定位：${poi.name}")
                                }
                            }) { Text("${poi.name}　${poi.address?.takeIf { it.isNotBlank() } ?: poi.adName.orEmpty()}".take(40)) }
                        }
                    }
                }
                if (days.size > 1) {
                    Text("所在天（改后移到那天末尾，路段自动重建）", style = MaterialTheme.typography.labelSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        days.sortedBy { it.index }.forEach { d ->
                            androidx.compose.material3.FilterChip(
                                selected = targetDayId == d.id,
                                onClick = { targetDayId = d.id },
                                label = { Text("Day ${d.index}") },
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(StayType.Attraction, StayType.Restaurant, StayType.Hotel, StayType.TransitHub).forEach { t ->
                        AssistChip(onClick = { type = t }, label = { Text(t.labelCn()) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(StayType.Rest, StayType.Shopping, StayType.Other).forEach { t ->
                        AssistChip(onClick = { type = t }, label = { Text(t.labelCn()) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = startText, onValueChange = { startText = it }, label = { Text("到达 9:30") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = endText, onValueChange = { endText = it }, label = { Text("离开 11:00") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(value = ticketText, onValueChange = { ticketText = it }, label = { Text("门票元/人（空=未知）") }, singleLine = true)
                OutlinedTextField(value = notesText, onValueChange = { notesText = it }, label = { Text("备注") }, singleLine = true)
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (name.isBlank()) { err = "名称不能为空"; return@TextButton }
                val st = startText.trim().ifBlank { null }?.let { parseHm(it) ?: run { err = "到达时间格式应为 9:30"; return@TextButton } }
                val en = endText.trim().ifBlank { null }?.let { parseHm(it) ?: run { err = "离开时间格式应为 9:30"; return@TextButton } }
                val tk = ticketText.trim().ifBlank { null }?.toDoubleOrNull()
                scope.launch {
                    saveStop(container.repo, tripId, stop, name, type, st, en, tk, notesText)
                    // 类型（如改成住宿）或所在天变了，游览链就变了：统一重算路段；换天的站挪到目标天末尾
                    val a = container.repo.loadAggregate(tripId)
                    val saved = a?.stops?.firstOrNull { it.id == stop.id }
                    val moved = a != null && saved != null && targetDayId != stop.dayId
                    val upserts = if (moved && a != null && saved != null) {
                        val tail = (a.stops.filter { it.dayId == targetDayId }.maxOfOrNull { it.order } ?: 0) + 1
                        listOf(saved.copy(dayId = targetDayId, order = tail))
                    } else {
                        emptyList()
                    }
                    if (a != null) onPending(applyStopEdit(container.repo, a, upserts, emptySet()))
                    onDone(if (moved) "已移到 Day ${days.firstOrNull { it.id == targetDayId }?.index ?: "?"}，路段已重建" else "站点已更新")
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun AddStopDialog(
    tripId: String,
    dayId: String,
    defaultCity: String,
    container: AppContainer,
    onDone: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var city by remember { mutableStateOf(defaultCity) }
    var startText by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(StayType.Attraction) }
    var candidates by remember { mutableStateOf<List<com.tripreel.core.amap.AmapPoi>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var addedCount by remember { mutableStateOf(0) }
    var lastAdded by remember { mutableStateOf<String?>(null) }

    // 搜索历史（全局最近 8 条）：点一下直接搜，排行程时同类地名反复出现
    val prefs = container.appCtx.getSharedPreferences("tripreel_trip_cfg", android.content.Context.MODE_PRIVATE)
    var history by remember { mutableStateOf(prefs.getString("poiHistory", "")!!.split("|").filter { it.isNotBlank() }) }
    fun rememberHistory(q: String) {
        val list = (listOf(q) + history).distinct().take(8)
        prefs.edit().putString("poiHistory", list.joinToString("|")).apply()
        history = list
    }

    fun doSearch(q: String = name.trim()) {
        if (q.isBlank() || searching) return
        scope.launch {
            searching = true; err = null
            candidates = try {
                container.amap.searchPlace(q, city = city.trim().ifBlank { null }, limit = 6)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                err = "高德搜索失败：${e.message?.take(60)}"; null
            }
            searching = false
        }
    }

    // 连续添加：保存后不关窗，清表单接着加；到达时间留空自动接上一站（结束+90min 或 9:00 起）
    fun persist(poi: com.tripreel.core.amap.AmapPoi?) {
        val bareName = name.trim()
        if (bareName.isEmpty() && poi == null) { err = "先填名称"; return }
        scope.launch {
            val a = container.repo.loadAggregate(tripId) ?: return@launch
            val dayStops = a.stops.filter { it.dayId == dayId }.sortedBy { it.order }
            val maxOrder = dayStops.maxOfOrNull { it.order } ?: 0
            val st = Regex("""(\d{1,2})[:：](\d{2})""").find(startText)
            val autoStart = st?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
                ?: dayStops.lastOrNull()?.let { it.endMinutes ?: ((it.startMinutes ?: (9 * 60)) + 90) }
                ?: (9 * 60)
            val stop = Stop(
                id = "$tripId-s${System.currentTimeMillis() % 1000000}",
                dayId = dayId,
                order = maxOrder + 1,
                name = poi?.name ?: bareName,
                type = type,
                coord = poi?.location,
                amapPoiId = poi?.id,
                verified = poi != null,
                startMinutes = autoStart,
                openTime = poi?.openTime,
            )
            // 新站和它与前后站的路段在同一事务里写（只插站的话，新站永远没有路段、核对路线够不着它）
            applyStopEdit(container.repo, a, listOf(stop), emptySet())
            val q = bareName.ifBlank { poi?.name.orEmpty() }
            if (poi != null && q.isNotBlank()) rememberHistory(q)
            addedCount++
            lastAdded = stop.name + if (poi == null) "（无坐标，建议搜 POI 补上）" else ""
            name = ""; candidates = null; startText = ""; err = null
        }
    }

    fun close() {
        onDone(
            when {
                addedCount == 0 -> ""
                else -> "已添加 $addedCount 个地点，路段已自动衔接" +
                    if (container.amapConfigured()) "（自动核对路线中）" else "（配高德 Key 后可核对路线）"
            },
        )
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = { close() },
        title = { Text(if (addedCount == 0) "添加地点" else "继续添加（已加 $addedCount 个）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (history.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        history.forEach { h ->
                            AssistChip(onClick = { name = h; doSearch(h) }, label = { Text(h, style = MaterialTheme.typography.labelSmall) })
                        }
                    }
                }
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { doSearch() }),
                )
                OutlinedTextField(value = city, onValueChange = { city = it }, label = { Text("城市（高德搜索范围）") }, singleLine = true)
                OutlinedTextField(value = startText, onValueChange = { startText = it }, label = { Text("到达时间 HH:MM（空=接上一站自动推）") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StayType.entries.filter { it == StayType.Attraction || it == StayType.Restaurant || it == StayType.Hotel }.forEach { t ->
                        AssistChip(onClick = { type = t }, label = { Text(t.labelCn()) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = !searching && name.isNotBlank(), onClick = { doSearch() }) {
                        Text(if (searching) "搜索中…" else "搜索高德POI")
                    }
                    TextButton(onClick = { persist(null) }) { Text("直接添加(无坐标)") }
                }
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                lastAdded?.let { Text("✓ 已添加 $it", color = Color(0xFF2E7D32), style = MaterialTheme.typography.bodySmall) }
                candidates?.let { list ->
                    if (list.isEmpty()) Text("没有命中，换个关键词或改城市", style = MaterialTheme.typography.bodySmall)
                    list.forEach { poi ->
                        TextButton(
                            onClick = { persist(poi) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("${poi.name}　${poi.address?.takeIf { it.isNotBlank() } ?: poi.adName.orEmpty()}".take(48), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { close() }) { Text(if (addedCount == 0) "取消" else "完成（$addedCount）") } },
        dismissButton = {},
    )
}

private fun StayType.labelCn(): String = when (this) {
    StayType.Attraction -> "景点"
    StayType.Restaurant -> "餐饮"
    StayType.Hotel -> "住宿"
    StayType.TransitHub -> "交通枢纽"
    StayType.Rest -> "休整"
    StayType.Shopping -> "购物"
    StayType.Other -> "其他"
}

@Composable
private fun FindingRow(f: CheckupFinding) {
    val color = when (f.level) {
        CheckupLevel.Red -> Color(0xFFB3261E)
        CheckupLevel.Yellow -> Color(0xFFB07A00)
        CheckupLevel.Green -> Color(0xFF2E7D32)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("●", color = color)
        Spacer(Modifier.height(0.dp))
        Column(Modifier.padding(start = 8.dp)) {
            Text(f.message, style = MaterialTheme.typography.bodyMedium)
            f.measured?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun StopRow(
    s: Stop,
    leg: Leg?,
    dragging: Boolean = false,
    dragModifier: Modifier = Modifier,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onDelete: () -> Unit = {},
    onCycleMode: () -> Unit = {},
    onEdit: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    // 整张卡可点 = 编辑；次要操作收进 ⋮（原来是 4 个 28dp 的字符按钮：触控目标太小，✕ 紧挨 ↓ 极易误删）
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onEdit),
        colors = if (dragging) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant) else CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(start = 2.dp, end = 2.dp, top = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).then(dragModifier), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.DragHandle,
                        contentDescription = "长按拖动，调整顺序或换到别的天",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val t0 = s.startMinutes
                        if (t0 != null) Text(clock(t0), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                        Text(s.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                    }
                    if (!s.verified && s.type == StayType.Attraction) {
                        // 原来是点了没反应的「未校验」芯片：现在说人话，整卡点开就能搜索定位
                        Text("📍地图上还没定位 · 点开搜索", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "「${s.name}」的更多操作")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("编辑 / 改所在天") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            onClick = { menu = false; onEdit() },
                        )
                        DropdownMenuItem(text = { Text("上移") }, onClick = { menu = false; onMoveUp() })
                        DropdownMenuItem(text = { Text("下移") }, onClick = { menu = false; onMoveDown() })
                        DropdownMenuItem(
                            text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; onDelete() },
                        )
                    }
                }
            }
            Column(Modifier.padding(start = 46.dp, end = 12.dp)) {
                s.intro?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                s.notes?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                val g = leg?.planned
                val dist = g?.distanceKm
                val dur = g?.durationMin
                if (leg != null) {
                    // 点击切换交通方式（Q10：载具优先取段标注）；明示可点，并给足 40dp 触控高度
                    Text(
                        when {
                            dist != null && dur != null && g.source == RouteSource.Planned -> "→ ${leg.mode.label} ${kmDuration(dist, dur)}（已核对）· 点此换交通方式"
                            dist != null && dur != null -> "→ ${leg.mode.label} 约${kmDuration(dist, dur)}（估算）· 点此换交通方式"
                            else -> "→ ${leg.mode.label} ${leg.note ?: "还没核对路线"} · 点此换交通方式"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (g?.source == RouteSource.Planned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { onCycleMode() }.heightIn(min = 40.dp).padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PackingDialog(tripId: String, container: AppContainer, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    // repo.watchXxx() 每次调用都返回新 Flow，不 remember 的话 collectAsState 会随重组反复取消重订阅
    val items by remember(tripId) { container.repo.watchPacking(tripId) }.collectAsState(initial = emptyList())
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("打包清单（★=必带）") },
        text = {
            Column {
                if (busy) Text("AI 重新生成中…", color = MaterialTheme.colorScheme.primary)
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                LazyColumn(Modifier.height(400.dp)) {
                    items(items, key = { it.id }) { it2 ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = it2.checked,
                                onCheckedChange = { c -> scope.launch { container.repo.setPackingChecked(it2.id, c) } },
                            )
                            Column {
                                Text(it2.name)
                                Text(it2.group, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    scope.launch {
                        val llm = container.provider(AiFeature.PACKING)
                        if (llm == null) { err = "未配置 AI Key"; return@launch }
                        busy = true; err = null
                        val a2 = container.repo.loadAggregate(tripId)
                        try {
                            val draft = generatePacking(llm, packingSummary(a2!!))
                            container.repo.replacePacking(
                                tripId,
                                draft.items.mapIndexed { i, p ->
                                    PackingItem("pk-$i", tripId, group = p.category.ifBlank { "通用" }, name = if (p.essential) "★${p.name}" else p.name)
                                },
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            err = "生成失败：${e.message?.take(80)}"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("AI 重新生成") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
    )
}

private fun packingSummary(a: TripAggregate): String = buildString {
    append("目的地 ${a.trip.destination}，${a.trip.days} 天")
    a.trip.startDate?.let { append("，$it 出发") }
    append("，${a.trip.travelers} 人同行")
    AltitudeTable.lookup(a.trip.destination)?.let { append("，过夜海拔约 ${it.toInt()}m") }
    if (a.trip.paceMode.name == "Blitz") append("，特种兵节奏")
}

/**
 * 路书地图版：逐天抓高德静态地图 PNG → dayIndex → data URI。
 * 无坐标站的天跳过（该天回退纯文字）；单站天出单点图（zoom 12）；markers 编号与路书站点顺序一致（上限 9 个）。
 */
private suspend fun buildDayMaps(container: AppContainer, a: TripAggregate): Map<Int, String> {
    val stopsByDay = a.stops.groupBy { it.dayId }
    val legFrom = a.legs.associateBy { it.fromStopId }
    val out = mutableMapOf<Int, String>()
    for (d in a.days.sortedBy { it.index }) {
        val ds = stopsByDay[d.id].orEmpty().sortedBy { it.order }.mapNotNull { s -> s.coord?.let { s to it } }
        if (ds.isEmpty()) continue
        val gcjPts = ds.map { container.toGcj(it.second) }
        val latMin = gcjPts.minOf { it.lat }; val latMax = gcjPts.maxOf { it.lat }
        val lngMin = gcjPts.minOf { it.lng }; val lngMax = gcjPts.maxOf { it.lng }
        val center = com.tripreel.core.model.LatLng((latMin + latMax) / 2, (lngMin + lngMax) / 2)
        val zoom = if (ds.size == 1) 12 else {
            val spanM = maxOf(
                Geo.haversineKm(com.tripreel.core.model.LatLng(latMin, center.lng), com.tripreel.core.model.LatLng(latMax, center.lng)),
                Geo.haversineKm(com.tripreel.core.model.LatLng(center.lat, lngMin), com.tripreel.core.model.LatLng(center.lat, lngMax)),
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
private fun WizardPreview(container: AppContainer, tr: Track) {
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
    val center = com.tripreel.core.model.LatLng((latMin + latMax) / 2, (lngMin + lngMax) / 2)
    val spanM = maxOf(
        Geo.haversineKm(com.tripreel.core.model.LatLng(latMin, center.lng), com.tripreel.core.model.LatLng(latMax, center.lng)),
        Geo.haversineKm(com.tripreel.core.model.LatLng(center.lat, lngMin), com.tripreel.core.model.LatLng(center.lat, lngMax)),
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
    fun xy(p: com.tripreel.core.model.LatLng) =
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
private suspend fun buildOverviewMap(container: AppContainer, a: TripAggregate): ByteArray? {
    val pts = a.stops.mapNotNull { it.coord }.ifEmpty { return null }
    val gcjPts = pts.map { container.toGcj(it) }
    val latMin = gcjPts.minOf { it.lat }; val latMax = gcjPts.maxOf { it.lat }
    val lngMin = gcjPts.minOf { it.lng }; val lngMax = gcjPts.maxOf { it.lng }
    val center = com.tripreel.core.model.LatLng((latMin + latMax) / 2, (lngMin + lngMax) / 2)
    val zoom = if (pts.size == 1) 11 else {
        val spanM = maxOf(
            Geo.haversineKm(com.tripreel.core.model.LatLng(latMin, center.lng), com.tripreel.core.model.LatLng(latMax, center.lng)),
            Geo.haversineKm(com.tripreel.core.model.LatLng(center.lat, lngMin), com.tripreel.core.model.LatLng(center.lat, lngMax)),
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

private fun sharePoster(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "分享路书海报").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun decimate(pts: List<com.tripreel.core.model.LatLng>, maxN: Int): List<com.tripreel.core.model.LatLng> {
    if (pts.size <= maxN) return pts
    val step = pts.size / maxN + 1
    val out = ArrayList<com.tripreel.core.model.LatLng>(maxN + 2)
    var i = 0
    while (i < pts.size) {
        out += pts[i]
        i += step
    }
    if (out.last() != pts.last()) out += pts.last()
    return out
}

/** 旅程回放向导：按天站序、站间实测>规划路线拼一条完整轨迹（无 GPX 也能让影片沿真实线走）。 */
private fun buildWizardTrack(a: TripAggregate): Track? {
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

private fun runCheckup(a: TripAggregate): List<CheckupFinding> =
    com.tripreel.app.ui.checkup.CheckupScore.run(a)

private fun shareRoadbook(context: Context, tripId: String, html: String) {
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

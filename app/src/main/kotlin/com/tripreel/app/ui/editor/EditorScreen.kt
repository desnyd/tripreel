@file:OptIn(ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.tripreel.app.di.AppContainer
import com.tripreel.app.tracker.TrackRecorder
import com.tripreel.app.location.Locator
import com.tripreel.app.ui.nearby.NearbySheet
import com.tripreel.app.ui.place.PlaceSheet
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.checkup.RoadbookNumbers
import com.tripreel.core.domain.guide.NextSteps
import com.tripreel.core.domain.guide.OnTrip
import com.tripreel.core.domain.guide.StepKind
import com.tripreel.core.domain.guide.TripStage
import com.tripreel.core.model.Leg
import com.tripreel.core.model.Stop
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * 行程页，分三段：行前排计划、途中看今天、回来做回忆。默认打开当前所处的阶段，随时可切。
 *
 * 这里只管布局和弹窗；数据与动作在 [EditorViewModel]，三段内容各在 PlanTab / OnTripTab / MemoriesTab。
 */
@Composable
fun EditorScreen(
    vm: EditorViewModel,
    container: AppContainer,
    back: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenMedia: () -> Unit,
    onOpenFilm: () -> Unit,
    onOpenBookings: () -> Unit,
    onOpenExpense: (quickAdd: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val agg by vm.agg.collectAsState()
    val packingCount by vm.packingCount.collectAsState()
    val bookings by vm.bookings.collectAsState()
    val mediaCount by vm.mediaCount.collectAsState()
    val rec by TrackRecorder.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var picked by rememberSaveable { mutableStateOf<TripStage?>(null) }
    var addStopDayId by remember { mutableStateOf<String?>(null) }
    var editStop by remember { mutableStateOf<Stop?>(null) }
    var openStopId by rememberSaveable { mutableStateOf<String?>(null) }
    var nearby by remember { mutableStateOf<NearbyFrom?>(null) }
    var modeLeg by remember { mutableStateOf<Leg?>(null) }
    var datePick by remember { mutableStateOf(false) }

    LaunchedEffect(vm) { vm.onOpen() }

    LaunchedEffect(vm.message) {
        val m = vm.message ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(
            message = m.text,
            actionLabel = if (m.undo != null) "撤销" else null,
            withDismissAction = m.undo == null,
            duration = when {
                m.undo != null -> SnackbarDuration.Long
                m.running -> SnackbarDuration.Indefinite // 常驻到被结果替换
                else -> SnackbarDuration.Short
            },
        )
        if (result == SnackbarResult.ActionPerformed && m.undo != null) vm.undoDelete(m.undo) else vm.messageShown(m)
    }

    val gpxLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importGpx) }
    val a = agg
    fun startRecord() { a?.let { TrackRecorder.start(context, it.trip.id) } }
    val recPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecord() else vm.say("没有定位权限，无法录制轨迹")
    }
    fun toggleRecord() {
        when {
            rec.recording && rec.tripId == a?.trip?.id -> vm.reviewRecording()
            rec.recording -> vm.say("正在给另一个行程录轨迹，先去那边停止")
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED -> startRecord()
            else -> recPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun runStep(a: TripAggregate, kind: StepKind) {
        when (kind) {
            // 加到最空的一天（并列取靠前的天）
            StepKind.AddStops -> addStopDayId = a.days.minByOrNull { d -> a.stops.count { it.dayId == d.id } * 1000 + d.index }?.id
            StepKind.SetDate -> datePick = true
            StepKind.MeasureRoutes -> vm.measure()
            StepKind.Packing -> vm.openPacking()
            StepKind.Roadbook -> vm.exportRoadbook()
            StepKind.ImportMedia -> onOpenMedia()
            StepKind.Film -> onOpenFilm()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(a?.trip?.name ?: "行程", maxLines = 1) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                actions = {
                    IconButton(onClick = onOpenMap) { Icon(Icons.Default.Map, contentDescription = "地图总览") }
                    MoreMenu(
                        listOf(
                            (a?.trip?.startDate?.let { "改出发日期（$it）" } ?: "设出发日期") to { datePick = true },
                            "核对路线耗时" to { vm.measure() },
                            "刷新天气" to { vm.updateWeather() },
                            "打包清单" to { vm.openPacking() },
                            "订单证件" to onOpenBookings,
                            "没网也能用" to { vm.openOffline() },
                            "导出路书" to { vm.exportRoadbook() },
                            "生成海报" to { vm.exportPoster() },
                            "台账（记账 / AA）" to { onOpenExpense(false) },
                            "＋ 加一天" to { vm.addDay() },
                        ),
                    )
                },
            )
        },
    ) { pad ->
        if (a == null) {
            Column(Modifier.padding(pad).fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) { Text("加载中…") }
            return@Scaffold
        }
        val stage = picked ?: TripStage.of(a.trip, LocalDate.now())
        Column(Modifier.padding(pad).fillMaxSize()) {
            TabRow(selectedTabIndex = stage.ordinal) {
                TripStage.entries.forEach { s ->
                    Tab(
                        selected = s == stage,
                        onClick = { picked = s },
                        text = { Text(when (s) { TripStage.Before -> "行前"; TripStage.During -> "途中"; TripStage.After -> "回忆" }) },
                    )
                }
            }
            when (stage) {
                TripStage.Before -> PlanTab(
                    a = a,
                    vm = vm,
                    next = remember(a, packingCount, mediaCount) {
                        NextSteps.compute(a.trip, a.days, a.stops, a.legs, packingCount, mediaCount, container.amapConfigured(), LocalDate.now())
                    },
                    onStep = { runStep(a, it) },
                    onAddStop = { addStopDayId = it },
                    onEditStop = { editStop = it },
                    onOpenStop = { openStopId = it.id },
                    onOpenMap = onOpenMap,
                    onOpenBookings = onOpenBookings,
                    onPickMode = { modeLeg = it },
                )
                TripStage.During -> OnTripTab(
                    a = a,
                    toGcj = container.toGcj,
                    rec = rec,
                    leftoverTrack = vm.leftoverTrack,
                    bookings = bookings,
                    onToggleRecord = { toggleRecord() },
                    onReviewTrack = { vm.reviewRecording() },
                    onQuickExpense = { onOpenExpense(true) },
                    onOpenPacking = { vm.openPacking() },
                    onOpenStop = { openStopId = it.id },
                    onNearby = {
                        val day = OnTrip.today(a.trip, a.days, LocalDate.now()) ?: a.days.minByOrNull { it.index }
                        val today = day != null && day.index == OnTrip.today(a.trip, a.days, LocalDate.now())?.index
                        // 还没出发时人在家里，查身边没有意义，从第一站查起
                        val first = a.stops.filter { it.dayId == day?.id && it.coord != null }.minByOrNull { it.order }
                        if (day != null) nearby = NearbyFrom(day.id, if (today) null else first)
                    },
                    onAsk = {
                        vm.askWithLocation = OnTrip.today(a.trip, a.days, LocalDate.now()) != null && Locator.granted(context)
                        vm.showRevise = true
                    },
                    onOpenBookings = onOpenBookings,
                )
                TripStage.After -> MemoriesTab(
                    mediaCount = mediaCount,
                    onOpenMedia = onOpenMedia,
                    onOpenFilm = onOpenFilm,
                    onImportGpx = { gpxLauncher.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "text/plain", "application/octet-stream")) },
                    onReplay = { vm.replay() },
                    onOpenExpense = { onOpenExpense(false) },
                )
            }
        }
    }

    if (a == null) return

    if (vm.showPacking) PackingDialog(a.trip.id, container, vm, onDismiss = { vm.showPacking = false })

    if (vm.showRevise) AskDialog(vm, onDismiss = { vm.showRevise = false })

    if (vm.showOffline) OfflineDialog(vm, onDismiss = { vm.closeOffline() })

    nearby?.let { from ->
        val dayStops = a.stops.filter { it.dayId == from.dayId }.sortedBy { it.order }
        NearbySheet(
            dayStops, from.stop, container,
            onAdd = { poi, near ->
                val now = LocalTime.now().let { it.hour * 60 + it.minute }
                val today = OnTrip.today(a.trip, a.days, LocalDate.now())?.id == from.dayId
                vm.addNearby(poi, from.dayId, near, next = if (today) OnTrip.next(dayStops, now) else null, nowMinutes = now.takeIf { today })
                nearby = null
            },
            onDismiss = { nearby = null },
        )
    }

    if (datePick) StartDateDialog(a.trip.startDate, onPick = { datePick = false; vm.setStartDate(it) }, onDismiss = { datePick = false })

    vm.pendingTrack?.let { TrackDialog(it, vm, container) }

    addStopDayId?.let { dayId ->
        AddStopDialog(
            tripId = a.trip.id,
            dayId = dayId,
            defaultCity = a.days.firstOrNull { it.id == dayId }?.city ?: a.trip.destination ?: "",
            container = container,
            vm = vm,
            onDone = { msg -> if (msg.isNotBlank()) vm.say(msg) },
            onDismiss = { addStopDayId = null },
        )
    }

    openStopId?.let { id -> a.stops.firstOrNull { it.id == id } }?.let { s ->
        PlaceSheet(s, a, container, onEdit = { openStopId = null; editStop = s }, onNearby = { openStopId = null; nearby = NearbyFrom(s.dayId, s) }, onDismiss = { openStopId = null })
    }

    editStop?.let { target ->
        EditStopDialog(
            stop = target,
            cityHint = a.days.firstOrNull { it.id == target.dayId }?.city ?: a.trip.destination,
            days = a.days,
            container = container,
            onSave = { s, dayId, done -> editStop = null; vm.saveStop(s, dayId, done) },
            onDismiss = { editStop = null },
        )
    }

    modeLeg?.let { leg ->
        ModePicker(leg, onPick = { modeLeg = null; vm.setMode(leg, it) }, onDismiss = { modeLeg = null })
    }
}

/** 从哪天、哪一站打开「附近」；stop 为空 = 我的位置。 */
private class NearbyFrom(val dayId: String, val stop: Stop?)

@Composable
private fun MoreMenu(entries: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = "更多功能") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            entries.forEach { (label, action) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
            }
        }
    }
}

@Composable
internal fun StartDateDialog(current: String?, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = current?.let { s -> runCatching { LocalDate.parse(s).toEpochDay() * 86_400_000L }.getOrNull() },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                // DatePicker 返回 UTC 午夜毫秒：按 UTC 还原，atZone(systemDefault) 会差一天
                val millis = state.selectedDateMillis
                if (millis == null) onDismiss() else onPick(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate())
            }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) { DatePicker(state = state, showModeToggle = false) }
}

/** 轨迹写入前的确认。录制的轨迹不选「丢弃」就一直留着，误触关窗不会丢。 */
@Composable
private fun TrackDialog(p: EditorViewModel.PendingTrack, vm: EditorViewModel, container: AppContainer) {
    val tr = p.track
    val recorded = p.kind == EditorViewModel.PendingTrack.Kind.Recorded
    val replay = p.kind == EditorViewModel.PendingTrack.Kind.Replay
    AlertDialog(
        onDismissRequest = { vm.pendingTrack = null },
        title = { Text(if (replay) "用行程生成路线" else if (recorded) "写入录好的轨迹" else "导入轨迹${tr.name?.let { " · $it" } ?: ""}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "${tr.points.size} 个点 · ${RoadbookNumbers.km(tr.distanceKm)}" +
                        (tr.movingAvgKmh?.let { " · 移动均速 ${it.toInt()}km/h · 像是${tr.inferredMode.label}" } ?: ""),
                )
                Text(
                    if (replay) "站间优先用核对过的路线，缺的走直线。写入后影片和地图沿它播放。"
                    else "会按各段里程占比分到每段路上，原来的规划路线保留。影片和地图优先用实拍轨迹。",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (replay) WizardPreview(container, tr)
            }
        },
        confirmButton = { TextButton(onClick = { vm.applyTrack(p) }) { Text("写入行程") } },
        dismissButton = {
            Row {
                if (recorded) TextButton(onClick = { vm.discardRecording() }) { Text("丢弃", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { vm.pendingTrack = null }) { Text(if (recorded) "稍后" else "取消") }
            }
        },
    )
}

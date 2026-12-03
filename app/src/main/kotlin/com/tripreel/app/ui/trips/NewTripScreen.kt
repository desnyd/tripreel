@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.trips

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.pipeline.ItineraryDraftService
import com.tripreel.core.model.Day
import com.tripreel.core.model.PaceMode
import com.tripreel.core.model.Trip
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 新建行程：双模式。
 * AI 起草（Q7 入口）= LLM草稿 → 高德POI硬校验 → 入库 → 全段实测；
 * 手动编排 = 无大模型也能走的主线：建骨架（N 天+日期）→ 编辑器里高德搜站逐个排。
 * 未配 AI Key 时默认落在手动模式，AI 入口不再把人赶去设置页。
 */
@Composable
fun NewTripScreen(
    container: AppContainer,
    back: () -> Unit,
    onCreated: (String) -> Unit,
    goSettings: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var manual by remember { mutableStateOf(container.provider(AiFeature.DRAFT) == null) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("新建行程") },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!manual, { manual = false }, label = { Text("✨ AI 起草") })
                FilterChip(manual, { manual = true }, label = { Text("✋ 手动编排") })
            }
            if (manual) {
                ManualForm(container, onCreated = onCreated, goAi = { manual = false })
            } else {
                AiForm(container, onCreated = onCreated, goSettings = goSettings, goManual = { manual = true })
            }
        }
    }
}

/** 手动编排：填最少的信息建骨架，创建后直接进编辑器排站。 */
@Composable
private fun ManualForm(container: AppContainer, onCreated: (String) -> Unit, goAi: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var origin by remember { mutableStateOf("") }
    var destination by remember { mutableStateOf("") }
    var daysText by remember { mutableStateOf("3") }
    var startDate by remember { mutableStateOf<LocalDate?>(null) }
    var travelers by remember { mutableStateOf("2") }
    var datePick by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }

    Text("不用大模型也能排：先建骨架，进编辑器用高德搜索一站站加，实测/体检/天气照常全功能。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("行程名（如：周末去杭州）") }, singleLine = true, isError = err != null && name.isBlank(), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = destination, onValueChange = { destination = it }, label = { Text("目的地城市（可空，用于天气/搜索默认城市）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = origin, onValueChange = { origin = it }, label = { Text("出发城市（可空）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(value = daysText, onValueChange = { daysText = it.filter { c -> c.isDigit() } }, label = { Text("天数") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(value = travelers, onValueChange = { travelers = it.filter { c -> c.isDigit() } }, label = { Text("人数") }, singleLine = true, modifier = Modifier.weight(1f))
    }
    OutlinedButton(onClick = { datePick = true }, modifier = Modifier.fillMaxWidth()) {
        Text(startDate?.let { "出发日期 $it" } ?: "出发日期（可空，创建后也能设）")
    }
    if (datePick) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = startDate?.let { it.toEpochDay() * 86_400_000L },
        )
        DatePickerDialog(
            onDismissRequest = { datePick = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        // DatePicker 返回 UTC 午夜毫秒：按 UTC 还原，直接 atZone(systemDefault) 会差一天
                        startDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    }
                    datePick = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { datePick = false }) { Text("取消") } },
        ) { DatePicker(state = state, showModeToggle = false) }
    }
    err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

    Button(
        enabled = name.isNotBlank() && (daysText.toIntOrNull() ?: 0) in 1..60,
        onClick = {
            val n = daysText.toIntOrNull() ?: 0
            if (name.isBlank()) { err = "给行程起个名"; return@Button }
            if (n !in 1..60) { err = "天数 1-60"; return@Button }
            val tripId = "t" + System.currentTimeMillis()
            val start = startDate
            val trip = Trip(
                id = tripId,
                name = name.trim(),
                origin = origin.trim().takeIf { it.isNotBlank() },
                destination = destination.trim().takeIf { it.isNotBlank() },
                startDate = start?.toString(),
                days = n,
                travelers = travelers.toIntOrNull() ?: 1,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            val days = (1..n).map { i ->
                Day(
                    id = "$tripId-d$i",
                    tripId = tripId,
                    index = i,
                    date = start?.plusDays((i - 1).toLong())?.toString(),
                    city = destination.trim().takeIf { it.isNotBlank() },
                )
            }
            scope.launch {
                container.repo.saveAggregate(TripAggregate(trip, days, emptyList(), emptyList()))
                onCreated(tripId)
            }
        },
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(14.dp),
    ) { Text("创建，去排站点", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium) }

    TextButton(onClick = goAi, modifier = Modifier.fillMaxWidth()) { Text("改用 AI 起草（说出城市天数，一键生成整程）") }
}

/** AI 起草表单（Q7 入口）。生成 = LLM草稿 → 高德POI硬校验 → 入库 → 全段实测，全程进度可见。 */
@Composable
private fun AiForm(
    container: AppContainer,
    onCreated: (String) -> Unit,
    goSettings: () -> Unit,
    goManual: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var origin by remember { mutableStateOf("") }
    var destination by remember { mutableStateOf("") }
    var daysText by remember { mutableStateOf("3") }
    var startDate by remember { mutableStateOf("") }
    var travelers by remember { mutableStateOf("2") }
    var prefs by remember { mutableStateOf("") }
    var avoid by remember { mutableStateOf("") }
    var pace by remember { mutableStateOf(PaceMode.Normal) }
    var foodie by remember { mutableStateOf(false) }
    var selfDriving by remember { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var msgError by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf("") }
    var elapsed by remember { mutableStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }

    // 每秒心跳：让"卡住"可见（思考型模型可能要几分钟，有计时才知道还活着）
    LaunchedEffect(busy) {
        if (busy) {
            elapsed = 0
            while (true) { delay(1000); elapsed++ }
        }
    }

    OutlinedTextField(value = origin, onValueChange = { origin = it }, label = { Text("出发城市") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = destination, onValueChange = { destination = it }, label = { Text("目的地") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(value = daysText, onValueChange = { daysText = it.filter { c -> c.isDigit() } }, label = { Text("天数") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(value = startDate, onValueChange = { startDate = it }, label = { Text("起始日期 2026-12-01（可空）") }, singleLine = true, modifier = Modifier.weight(2f))
    }
    OutlinedTextField(value = travelers, onValueChange = { travelers = it.filter { c -> c.isDigit() } }, label = { Text("同行人数") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = prefs, onValueChange = { prefs = it }, label = { Text("偏好补充：带老人/想拍星空/博物馆迷…") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
    OutlinedTextField(value = avoid, onValueChange = { avoid = it }, label = { Text("不想去（逗号分隔，会用实测绕行/直过两线给你选）") }, modifier = Modifier.fillMaxWidth())

    Text("节奏", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(pace == PaceMode.Leisure, { pace = PaceMode.Leisure }, label = { Text("休闲") })
        FilterChip(pace == PaceMode.Normal, { pace = PaceMode.Normal }, label = { Text("正常") })
        FilterChip(pace == PaceMode.Blitz, { pace = PaceMode.Blitz }, label = { Text("特种兵") })
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(foodie, { foodie = it })
            Text("美食模式（每餐推荐3-5家）")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(selfDriving, { selfDriving = it })
            Text("自驾")
        }
    }

    Spacer(Modifier.height(6.dp))

    // 生成/重试共用：失败后「重试」按钮直接再跑一次
    fun startDraft() {
        val svc = container.draftServiceOrNull()
        if (svc == null) {
            msgError = false
            message = "还没有配置 AI Key——可以切到「手动编排」自己排（功能齐全），或去设置页填一个 Key"
            return
        }
        busy = true
        msgError = false
        stage = "准备请求…"
        message = null
        job = scope.launch {
            val out = svc.generate(
                ItineraryDraftService.Request(
                    tripId = "t" + System.currentTimeMillis(),
                    origin = origin.trim(),
                    destination = destination.trim(),
                    days = daysText.toInt(),
                    startDate = startDate.trim().takeIf { it.isNotBlank() },
                    travelersText = "${travelers.toIntOrNull() ?: 1}人" + if (prefs.isNotBlank()) "；$prefs" else "",
                    travelers = travelers.toIntOrNull() ?: 1,
                    extraPrefs = prefs.trim().takeIf { it.isNotBlank() },
                    pace = pace,
                    foodie = foodie,
                    selfDriving = selfDriving,
                    avoid = avoid.split('，', ',', '、').map { it.trim() }.filter { it.isNotBlank() },
                ),
                onStage = { stage = it },
            )
            busy = false
            when (out) {
                is ItineraryDraftService.Outcome.Success -> {
                    if (!container.amapConfigured()) {
                        msgError = false
                        message = "文字版行程已生成（里程为 AI 估算）。设置页补高德 Key 后进编辑器点「路线实测」即可升级"
                    } else {
                        msgError = out.unresolved.isNotEmpty()
                        message = if (out.unresolved.isEmpty()) {
                            "完成：实测 ${out.summary.measuredPlanned} 段，估算 ${out.summary.estimated} 段"
                        } else {
                            "完成，但 ${out.unresolved.size} 个站点未过高德校验：${out.unresolved.joinToString("、") { it.name }}（时间轴里红标处理）"
                        }
                    }
                    onCreated(out.tripId)
                }
                is ItineraryDraftService.Outcome.Failed -> {
                    msgError = true
                    message = when (out.stage) {
                        "LLM" -> "AI 调用失败：${out.message}"
                        "PARSE" -> "模型输出异常：${out.message}（可在设置页换模型重试）"
                        else -> "处理失败：${out.message}"
                    }
                }
            }
        }
    }

    Button(
        enabled = !busy && origin.isNotBlank() && destination.isNotBlank() && (daysText.toIntOrNull() ?: 0) in 1..30,
        onClick = { startDraft() },
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(14.dp),
    ) {
        Text(
            if (busy) "生成中…" else "✨  生成行程",
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.titleMedium,
        )
    }

    if (busy) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.height(28.dp).width(28.dp))
            Text("$stage（已等待 ${elapsed}s）", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { job?.cancel(); busy = false; msgError = false; message = "已取消（请求已中止，未入库）" }) { Text("取消") }
        }
    }
    message?.let {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = if (msgError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            if (msgError && !busy) {
                TextButton(onClick = { startDraft() }) { Text("重试") }
            }
            if (!msgError && !busy && container.provider(AiFeature.DRAFT) == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = goManual) { Text("去手动编排") }
                    TextButton(onClick = goSettings) { Text("去设置 Key") }
                }
            }
        }
    }
}

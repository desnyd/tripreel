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
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.Day
import com.tripreel.core.model.Trip
import com.tripreel.core.model.newId
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 新建行程：双模式。
 * AI 规划（Q7 入口）= 一句话 → 需求确认卡 → 用户确认 → 后台生成（LLM草稿 → 高德POI硬校验 → 入库 → 全段实测），见 AiPlannerForm；
 * 手动编排 = 无大模型也能走的主线：建骨架（N 天+日期）→ 编辑器里高德搜站逐个排。
 * 未配 AI Key 时默认落在手动模式，AI 入口不再把人赶去设置页。
 */
@Composable
fun NewTripScreen(
    container: AppContainer,
    back: () -> Unit,
    onCreated: (String) -> Unit,
    goSettings: () -> Unit,
    /** 首页「当季去哪儿」带来的一句话；有 AI 时进页面自动分析。 */
    prefill: String? = null,
) {
    // 带灵感句进来时留在 AI 页：没配 Key 也让用户看到那句话和「去设置」引导，而不是悄悄掉进手动表单
    var manual by rememberSaveable { mutableStateOf(container.provider(AiFeature.DRAFT) == null && prefill == null) }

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
                // AI 生成在后台跑（DraftJobs），点生成后直接回首页，所以这里没有 onCreated
                AiPlannerForm(container, onStarted = back, goSettings = goSettings, goManual = { manual = true }, initialInput = prefill)
            }
        }
    }
}

/** 手动编排：填最少的信息建骨架，创建后直接进编辑器排站。 */
@Composable
private fun ManualForm(container: AppContainer, onCreated: (String) -> Unit, goAi: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var origin by rememberSaveable { mutableStateOf("") }
    var destination by rememberSaveable { mutableStateOf("") }
    var daysText by rememberSaveable { mutableStateOf("3") }
    var startDate by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var travelers by rememberSaveable { mutableStateOf("2") }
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
            val tripId = newId("t")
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


@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.copy

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.core.ai.generateCopyPaste
import com.tripreel.core.data.pipeline.CopyPasteService
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.PaceMode
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 抄作业导入（Q16）：粘贴小红书/点评笔记文本 +（可选）多选截图 → AI 提取 POI → 高德逐点校验 → 勾选成程。
 * 截图走视觉模型（当前 provider 支持时随文本一起送；不支持则提示并仅用文本）。
 */
@Composable
fun CopyPasteScreen(
    container: AppContainer,
    back: () -> Unit,
    onCreated: (String) -> Unit,
    goSettings: () -> Unit,
    initialText: String? = null,
    initialImages: List<android.net.Uri> = emptyList(),
) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(initialText ?: "") }
    var images by remember { mutableStateOf(initialImages) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var candidates by remember { mutableStateOf<List<CopyPasteService.Candidate>?>(null) }
    var checked by remember { mutableStateOf(setOf<Int>()) }
    var suggestedDays by remember { mutableStateOf(2) }

    // 已在本页时再次分享：刷新预填而不是被 remember 吞掉
    androidx.compose.runtime.LaunchedEffect(initialText) {
        if (!initialText.isNullOrBlank()) text = initialText
    }
    androidx.compose.runtime.LaunchedEffect(initialImages) {
        if (initialImages.isNotEmpty()) images = initialImages
    }

    val imagePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            uris.forEach {
                runCatching {
                    container.appCtx.contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            images = uris.take(4)
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("抄作业导入") },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(16.dp), Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                label = { Text("粘贴笔记全文（含地名/店名即可；也可只发截图）") },
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false), minLines = 5,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.OutlinedButton(onClick = { imagePicker.launch(arrayOf("image/*")) }) {
                    Text(if (images.isEmpty()) "添加截图（≤4张）" else "已选 ${images.size} 张截图（点击重选）")
                }
                if (images.isNotEmpty()) {
                    androidx.compose.material3.TextButton(onClick = { images = emptyList() }) { Text("清空") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !busy && (text.isNotBlank() || images.isNotEmpty()), onClick = {
                    val llm = container.provider(AiFeature.COPY)
                    if (llm == null) {
                        // 无 AI 兜底：离线切词 + 高德逐点校验（截图无法离线识别）
                        if (text.isBlank()) { status = "未配置 AI Key：粘贴文字可离线切词提取（截图需要 AI）"; return@Button }
                        busy = true; status = "离线模式：按标点切词 → 高德逐点校验…"
                        scope.launch {
                            try {
                                val names = com.tripreel.core.data.pipeline.NoteSplitter.poiNames(text)
                                if (names.isEmpty()) {
                                    status = "没切出地名——给地名之间加逗号/换行，或配置 AI 更聪明"
                                } else {
                                    candidates = CopyPasteService(container.amap).resolveAll(
                                        names.map { com.tripreel.core.ai.draft.CopyPoi(name = it) },
                                    ).also { cands -> checked = cands.indices.filter { cands[it].resolved }.toSet() }
                                    status = "离线切出 ${names.size} 个点，${candidates!!.count { it.resolved }} 个通过高德校验（配置 AI 能读懂更复杂的笔记）"
                                }
                            } catch (e: Exception) {
                                status = "失败：${e.message?.take(100)}"
                            }
                            busy = false
                        }
                        return@Button
                    }
                    busy = true; status = "AI 提取中 → 高德逐点校验…"
                    scope.launch {
                        try {
                            val b64: List<String> = if (images.isNotEmpty() && llm.supportsVision) {
                                withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    images.mapNotNull { u ->
                                        runCatching { com.tripreel.app.film.encodeScaledBase64(container.appCtx, u.toString(), 768) }.getOrNull()
                                    }
                                }
                            } else {
                                if (images.isNotEmpty()) status = "当前模型不支持视觉，截图已忽略（可在设置选视觉模型或支持视觉的渠道）"
                                emptyList()
                            }
                            val draft = generateCopyPaste(llm, text, b64)
                            suggestedDays = draft.suggestedDays ?: 2
                            candidates = CopyPasteService(container.amap).resolveAll(draft.pois)
                                .also { cands -> checked = cands.indices.filter { cands[it].resolved }.toSet() }
                            status = "提取 ${draft.pois.size} 个点，${candidates!!.count { it.resolved }} 个通过高德校验"
                        } catch (e: Exception) {
                            status = "失败：${e.message?.take(100)}"
                        }
                        busy = false
                    }
                }) { Text(if (busy) "提取中…" else "提取并校验") }
                if (busy) CircularProgressIndicator(Modifier.height(24.dp).fillMaxWidth().weight(1f))
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }

            candidates?.let { list ->
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(list.withIndex().toList(), key = { it.index }) { (i, c) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = i in checked,
                                enabled = c.resolved,
                                onCheckedChange = { on -> checked = if (on) checked + i else checked - i },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(c.name + (c.city?.let { "（$it）" } ?: ""))
                                Text(
                                    if (c.resolved) c.why.ifBlank { c.category } + (c.suggestMinutes?.let { " · 建议${it}分钟" } ?: "")
                                    else "高德查无此点，无法加入（可改名后重试提取）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (c.resolved) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("天数")
                    androidx.compose.material3.Slider(
                        value = suggestedDays.toFloat(),
                        onValueChange = { v -> suggestedDays = v.toInt().coerceIn(1, 14) },
                        valueRange = 1f..14f,
                        steps = 13,
                    )
                    Text("$suggestedDays")
                }
                Button(enabled = checked.isNotEmpty(), onClick = {
                    val tripId = "t" + System.currentTimeMillis()
                    val sel = checked.sorted().map { list[it] }
                    val perDay = (sel.size + suggestedDays - 1) / suggestedDays
                    val agg = buildAggregate(tripId, sel, perDay)
                    scope.launch {
                        container.repo.saveAggregate(agg)
                        onCreated(tripId)
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("用勾选的 ${checked.size} 个点创建行程") }
            }
        }
    }
}

/** 勾选点 → 按顺序切天成程（Leg 待实测，AI 数字不进 planned）。 */
private fun buildAggregate(tripId: String, sel: List<CopyPasteService.Candidate>, perDay: Int): TripAggregate {
    val name = sel.firstNotNullOfOrNull { it.city } ?: "抄作业行程"
    val trip = Trip(id = tripId, name = name, destination = name, days = (sel.size + perDay - 1) / perDay, paceMode = PaceMode.Normal)
    val days = (0 until trip.days).map { Day(id = "$tripId-d${it + 1}", tripId = tripId, index = it + 1, city = sel[it * perDay].city ?: name, title = null) }
    val stops = sel.mapIndexed { i, c ->
        val dayIdx = i / perDay
        Stop(
            id = "$tripId-s$i",
            dayId = "$tripId-d${dayIdx + 1}",
            order = i % perDay,
            name = c.name,
            type = when {
                c.category.contains("餐") || c.category.contains("吃") -> StayType.Restaurant
                else -> StayType.Attraction
            },
            coord = c.coord,
            amapPoiId = c.poiId,
            verified = c.resolved,
            notes = c.why.takeIf { it.isNotBlank() },
        )
    }
    val legs = mutableListOf<Leg>()
    for (d in days.indices) {
        val dayStops = stops.filter { it.dayId == days[d].id }
        dayStops.forEachIndexed { i, s ->
            dayStops.getOrNull(i + 1)?.let { next ->
                legs += Leg(id = "leg-$tripId-$i-${days[d].index}", fromStopId = s.id, toStopId = next.id, mode = TransportMode.Car, note = "待实测")
            }
        }
        dayStops.lastOrNull()?.let { last ->
            stops.firstOrNull { it.dayId == days[d].id && it.type == StayType.Hotel }
            days.getOrNull(d + 1)?.let { nd ->
                stops.firstOrNull { it.dayId == nd.id }?.let { first ->
                    legs += Leg(id = "leg-$tripId-cross-${days[d].index}", fromStopId = last.id, toStopId = first.id, mode = TransportMode.Car, note = "跨天，待实测")
                }
            }
        }
    }
    return TripAggregate(trip, days, stops, legs)
}

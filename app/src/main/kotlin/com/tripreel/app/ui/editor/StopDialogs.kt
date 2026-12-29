package com.tripreel.app.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.theme.TripReel
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.model.Day
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.newId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun parseHm(text: String): Int? {
    val m = Regex("""(\d{1,2})[:：](\d{2})""").find(text) ?: return null
    val h = m.groupValues[1].toIntOrNull() ?: return null
    val mi = m.groupValues[2].toIntOrNull() ?: return null
    if (h > 23 || mi > 59) return null
    return h * 60 + mi
}


@Composable
internal fun EditStopDialog(
    stop: Stop,
    cityHint: String?,
    days: List<Day>,
    container: AppContainer,
    /** (改好的站, 所在天, 提示文案)；顺序和路段由调用方统一处理。 */
    onSave: (Stop, String, String) -> Unit,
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
    var candidates by remember { mutableStateOf<List<AmapPoi>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var relocate by remember { mutableStateOf(stop.coord == null || stop.suspect) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑站点") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true)
                if (stop.suspect) {
                    Text("高德找到的是「${stop.matchedName}」，名称或城市对不上，请确认", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { onSave(stop.copy(verified = true), stop.dayId, "已确认位置") }) { Text("就是这里") }
                }
                if (!relocate) {
                    TextButton(onClick = { relocate = true }) { Text("位置不对？重新搜索") }
                } else {
                    if (stop.coord == null) {
                        Text("还没定位（不进地图与影片）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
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
                                onSave(
                                    stop.copy(
                                        name = poi.name.ifBlank { name.trim() },
                                        coord = poi.location, amapPoiId = poi.id, verified = true, matchedName = poi.name,
                                        openTime = poi.openTime, // 换了地点，旧地点的营业时间不能留着
                                    ),
                                    stop.dayId,
                                    "已定位：${poi.name}",
                                )
                            }) { Text("${poi.name}　${poi.address?.takeIf { it.isNotBlank() } ?: poi.adName.orEmpty()}".take(40)) }
                        }
                    }
                }
                if (days.size > 1) {
                    Text("所在天（改后移到那天末尾，路段自动重建）", style = MaterialTheme.typography.labelSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        days.sortedBy { it.index }.forEach { d ->
                            FilterChip(
                                selected = targetDayId == d.id,
                                onClick = { targetDayId = d.id },
                                label = { Text("Day ${d.index}") },
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(StayType.Attraction, StayType.Restaurant, StayType.Hotel, StayType.TransitHub).forEach { t ->
                        FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t.labelCn()) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(StayType.Rest, StayType.Shopping, StayType.Other).forEach { t ->
                        FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t.labelCn()) })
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
                onSave(
                    stop.copy(
                        name = name.trim(), type = type, startMinutes = st, endMinutes = en,
                        ticketYuan = tk, notes = notesText.trim().ifBlank { null },
                    ),
                    targetDayId,
                    "站点已更新",
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun AddStopDialog(
    tripId: String,
    dayId: String,
    defaultCity: String,
    container: AppContainer,
    vm: EditorViewModel,
    onDone: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var city by remember { mutableStateOf(defaultCity) }
    var startText by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(StayType.Attraction) }
    var candidates by remember { mutableStateOf<List<AmapPoi>?>(null) }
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
    fun persist(poi: AmapPoi?) {
        val bareName = name.trim()
        if (bareName.isEmpty() && poi == null) { err = "先填名称"; return }
        scope.launch {
            val label = poi?.name ?: bareName
            try {
                vm.addStop(dayId) { order, autoStart ->
                    Stop(
                        id = newId("$tripId-s"),
                        dayId = dayId,
                        order = order,
                        name = label,
                        type = type,
                        coord = poi?.location,
                        amapPoiId = poi?.id,
                        verified = poi != null,
                        startMinutes = parseHm(startText) ?: autoStart,
                        openTime = poi?.openTime,
                        matchedName = poi?.name,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                err = "没加上：${e.message?.take(60)}"
                return@launch
            }
            val q = bareName.ifBlank { poi?.name.orEmpty() }
            if (poi != null && q.isNotBlank()) rememberHistory(q)
            addedCount++
            lastAdded = label + if (poi == null) "（无坐标，建议搜 POI 补上）" else ""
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
                        FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t.labelCn()) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = !searching && name.isNotBlank(), onClick = { doSearch() }) {
                        Text(if (searching) "搜索中…" else "搜索高德POI")
                    }
                    TextButton(onClick = { persist(null) }) { Text("直接添加(无坐标)") }
                }
                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                lastAdded?.let { Text("✓ 已添加 $it", color = TripReel.ok, style = MaterialTheme.typography.bodySmall) }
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
internal fun PackingDialog(tripId: String, container: AppContainer, vm: EditorViewModel, onDismiss: () -> Unit) {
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
                if (busy) Text("重新生成中…", color = MaterialTheme.colorScheme.primary)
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
                        busy = true; err = null
                        try {
                            vm.generatePackingList()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            err = "生成失败：${e.message?.take(80)}"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("重新生成") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
    )
}

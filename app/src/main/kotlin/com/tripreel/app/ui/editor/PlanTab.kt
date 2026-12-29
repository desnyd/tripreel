@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.tripreel.app.ui.editor

import com.tripreel.app.ui.common.DayTimesRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.tripreel.app.data.SampleTrip
import com.tripreel.app.ui.checkup.CheckupScore
import com.tripreel.app.ui.theme.TripReel
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.checkup.AltitudeTable
import com.tripreel.core.domain.guide.NextStep
import com.tripreel.core.domain.guide.StepKind
import com.tripreel.core.domain.leg.StopLayout
import com.tripreel.core.domain.weather.ClothingAdvice
import com.tripreel.core.model.CheckupFinding
import com.tripreel.core.model.CheckupLevel
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.Stop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyColumnState

/** 行前页：下一步、行程检查、贴士，以及可拖拽的每日安排。 */
@Composable
internal fun PlanTab(
    a: TripAggregate,
    vm: EditorViewModel,
    next: NextStep,
    onStep: (StepKind) -> Unit,
    onAddStop: (dayId: String) -> Unit,
    onEditStop: (Stop) -> Unit,
    onOpenStop: (Stop) -> Unit,
    onOpenMap: () -> Unit,
    onOpenBookings: () -> Unit,
    onPickMode: (Leg) -> Unit,
) {
    val tripId = a.trip.id
    val haptic = LocalHapticFeedback.current
    // 跨天的路段显示在次日那一站上（从昨晚住宿地出发），当天内的显示在出发站下面
    val dayOfStop = remember(a) { a.stops.associate { it.id to it.dayId } }
    val legFrom = remember(a) { a.legs.filter { dayOfStop[it.fromStopId] == dayOfStop[it.toStopId] }.associateBy { it.fromStopId } }
    val legIn = remember(a) { a.legs.filter { dayOfStop[it.fromStopId] != dayOfStop[it.toStopId] }.associateBy { it.toStopId } }
    var deletingDay by remember { mutableStateOf<Day?>(null) }
    val findings by produceState<List<CheckupFinding>?>(null, a) {
        value = withContext(Dispatchers.Default) { CheckupScore.run(a) }
    }

    // 拖拽重排：「天头 + 站」拍平成一列；站可拖到任何天头之下（跨天），松手后由 StopLayout 反推归属
    var collapsed by rememberSaveable { mutableStateOf(listOf<String>()) } // 收起的天
    var rows by remember { mutableStateOf(rowsOf(a, collapsed)) }
    // 库的 isAnyItemDragging 是普通函数非 State（2.3.2 镜像实为旧 API），用把手回调自持拖动状态
    var draggingId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(a, collapsed) { if (draggingId == null) rows = rowsOf(a, collapsed) } // 拖到一半时后台回填不能把列表弹回去
    val lazyState = rememberLazyListState()
    val reorderState = rememberReorderableLazyColumnState(lazyState) { from, to ->
        // 按 key 找位置：回调里的 index 是整个列表的下标，前面还有「下一步」等卡片，不能直接拿来用
        val fromAt = rows.indexOfFirst { it.key == from.key }
        val toAt = rows.indexOfFirst { it.key == to.key }
        val moving = rows.getOrNull(fromAt) as? EditorRow.Stop ?: return@rememberReorderableLazyColumnState
        if (toAt < 0) return@rememberReorderableLazyColumnState
        // 只禁止拖到第一个天头之上（那里没有「天」可归属）
        val target = toAt.coerceAtLeast(1)
        if (target != fromAt) {
            rows = rows.toMutableList().apply { removeAt(fromAt); add(target, moving) }
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) // 每越过一行轻震一下
        }
    }
    val latest by rememberUpdatedState(a)
    fun drop() {
        draggingId = null
        val shown = rows.filterIsInstance<EditorRow.Stop>().map { it.stop.id }.toSet()
        val layout = rows.flatMap { r ->
            when (r) {
                // 收起的天里看不见的站也要参与排序，拖进去的排在它们后面
                is EditorRow.Day -> listOf(StopLayout.Item.DayHeader(r.day.id)) +
                    latest.stops.filter { it.dayId == r.day.id && it.id !in shown }.sortedBy { it.order }.map { StopLayout.Item.StopRef(it.id) }
                is EditorRow.Stop -> listOf(StopLayout.Item.StopRef(r.stop.id))
            }
        }
        if (StopLayout.assign(layout, latest.stops).isEmpty()) rows = rowsOf(latest, collapsed) else vm.reorder(layout)
    }

    // 拖拽中告诉用户「松手会放到哪一天」：在 rows 里从被拖的站向上找最近的天头
    val dropHint = draggingId?.let { id ->
        val idx = rows.indexOfFirst { it is EditorRow.Stop && it.stop.id == id }
        val dayRow = (idx downTo 0).firstNotNullOfOrNull { rows.getOrNull(it) as? EditorRow.Day }
        dayRow?.let { "放到 Day ${it.day.index}" + (it.day.city?.takeIf { c -> c.isNotBlank() }?.let { c -> " · $c" } ?: "") }
    }
    val scope = rememberCoroutineScope()
    val guideLines = tripGuide(a)
    fun jumpTo(dayId: String) {
        collapsed = collapsed - dayId
        rows = rowsOf(a, collapsed)
        // 天头前面的固定卡片数：下一步、按钮区，加上可能有的示例、检查、贴士
        val head = 3 + listOf(tripId == SampleTrip.ID, findings != null, guideLines != null).count { it }
        val at = rows.indexOfFirst { it.key == "day-$dayId" }
        if (at >= 0) scope.launch { lazyState.scrollToItem(head + at) }
    }
    Column(Modifier.fillMaxSize()) {
    if (a.days.size > 1) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val all = a.days.map { it.id }
            val allClosed = collapsed.containsAll(all)
            AssistChip(onClick = { collapsed = if (allClosed) emptyList() else all }, label = { Text(if (allClosed) "全部展开" else "全部收起") })
            a.days.sortedBy { it.index }.forEach { d -> AssistChip(onClick = { jumpTo(d.id) }, label = { Text("Day ${d.index}") }) }
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = lazyState,
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp),
        ) {
            if (tripId == SampleTrip.ID) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                        Column(Modifier.padding(14.dp), Arrangement.spacedBy(4.dp)) {
                            Text("🎁 这是一份示例行程，随便玩", style = MaterialTheme.typography.titleSmall)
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

            item { NextStepCard(next, onClick = { onStep(next.kind) }) }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenMap, modifier = Modifier.weight(1f)) { Text("🗺 看地图") }
                    OutlinedButton(onClick = { vm.showRevise = true }, modifier = Modifier.weight(1f)) { Text("💬 问 AI / 改行程") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenBookings, modifier = Modifier.weight(1f)) { Text("🎫 订单证件") }
                    OutlinedButton(onClick = { vm.openOffline() }, modifier = Modifier.weight(1f)) { Text("📥 没网也能用") }
                }
            }

            item { DayTimesRow(a.trip.meta.dayStart, a.trip.meta.dayEnd, vm::setDayTimes) }

            findings?.let { list -> item { FindingsCard(list, a.days) } }

            guideLines?.let { lines ->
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
                    // 天头也登记成可越过的一行，站才能拖进空的一天
                    is EditorRow.Day -> ReorderableItem(reorderState, key = row.key) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val d = row.day
                            Spacer(Modifier.height(6.dp))
                            val w = d.weather
                            val dayStops = a.stops.count { it.dayId == d.id }
                            val closed = d.id in collapsed
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    buildString {
                                        append(if (closed) "▸ " else "▾ ")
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
                                    modifier = Modifier.weight(1f)
                                        .clickable { collapsed = if (closed) collapsed - d.id else collapsed + d.id }
                                        .padding(vertical = 8.dp),
                                )
                                if (a.days.size > 1) {
                                    TextButton(
                                        onClick = { if (dayStops == 0) vm.deleteDay(d) else deletingDay = d },
                                        modifier = Modifier.semantics { contentDescription = "删除这天" },
                                    ) { Text("−", style = MaterialTheme.typography.titleLarge) }
                                }
                                TextButton(onClick = { onAddStop(d.id) }) { Text("＋ 加地点") }
                            }
                            if (closed) {
                                if (dayStops > 0) Text("$dayStops 个地点，点标题展开", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else ClothingAdvice.forDay(w)?.let { adv ->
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
                    }
                    is EditorRow.Stop -> {
                        val s = row.stop
                        ReorderableItem(reorderState, key = s.id) { isDragging ->
                            val incoming = legIn[s.id]
                            StopRow(
                                s, legFrom[s.id],
                                date = a.days.firstOrNull { it.id == s.dayId }?.date,
                                incoming = incoming,
                                incomingFrom = incoming?.let { l -> a.stops.firstOrNull { it.id == l.fromStopId } },
                                onPickIncoming = { incoming?.let(onPickMode) },
                                dragging = isDragging,
                                dragModifier = Modifier.longPressDraggableHandle(
                                    onDragStarted = {
                                        draggingId = s.id
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragStopped = { drop() },
                                ),
                                onMoveUp = { vm.moveStop(s, -1) },
                                onMoveDown = { vm.moveStop(s, +1) },
                                onDelete = { vm.deleteStop(s) },
                                onPickMode = { legFrom[s.id]?.let(onPickMode) },
                                onEdit = { onEditStop(s) },
                                onOpen = { onOpenStop(s) },
                            )
                        }
                    }
                }
            }

            item {
                TextButton(onClick = { vm.addDay() }, modifier = Modifier.fillMaxWidth()) { Text("＋ 再加一天") }
            }
        }
        deletingDay?.let { d ->
            AlertDialog(
                onDismissRequest = { deletingDay = null },
                title = { Text("删除 Day ${d.index}？") },
                text = { Text("当天的 ${a.stops.count { it.dayId == d.id }} 个地点会一起删掉，后面的天和日期往前接。不能撤销。") },
                confirmButton = {
                    TextButton(onClick = { deletingDay = null; vm.deleteDay(d) }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { deletingDay = null }) { Text("取消") } },
            )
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
}

private fun rowsOf(a: TripAggregate, collapsed: List<String>): List<EditorRow> {
    val byDay = a.stops.groupBy { it.dayId }
    return a.days.sortedBy { it.index }.flatMap { d ->
        listOf(EditorRow.Day(d)) + byDay[d.id].orEmpty().filter { d.id !in collapsed }.sortedBy { it.order }.map { EditorRow.Stop(it) }
    }
}

/** 行程检查：随行程实时更新。有红灯时默认展开，否则收成一行。 */
@Composable
private fun FindingsCard(list: List<CheckupFinding>, days: List<Day>) {
    val dayNo = days.associate { it.id to it.index }
    val issues = list.count { it.level != CheckupLevel.Green }
    var open by remember { mutableStateOf(list.any { it.level == CheckupLevel.Red }) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            Modifier.fillMaxWidth().clickable(enabled = list.isNotEmpty()) { open = !open }.padding(12.dp),
            Arrangement.spacedBy(6.dp),
        ) {
            if (issues == 0) {
                Text("行程检查通过：里程、节奏、海拔、节假日都没问题", color = TripReel.ok, style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("行程检查：$issues 处要留意" + if (open) " ▾" else " ▸", style = MaterialTheme.typography.titleMedium)
            }
            if (open) list.sortedBy { dayNo[it.dayId] }.forEach { f -> FindingRow(f, dayNo[f.dayId]) }
        }
    }
}

/** 编辑器拖拽行的扁平模型：天头不可拖，站行可拖 */
private sealed class EditorRow {
    abstract val key: String
    data class Day(val day: com.tripreel.core.model.Day) : EditorRow() { override val key = "day-${day.id}" }
    data class Stop(val stop: com.tripreel.core.model.Stop) : EditorRow() { override val key = stop.id }
}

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
                "其他功能（天气、路书、台账…）在右上角 ⋮",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun FindingRow(f: CheckupFinding, day: Int?) {
    val color = when (f.level) {
        CheckupLevel.Red -> MaterialTheme.colorScheme.error
        CheckupLevel.Yellow -> TripReel.warn
        CheckupLevel.Green -> TripReel.ok
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("●", color = color)
        Column(Modifier.padding(start = 8.dp)) {
            Text((day?.let { "Day $it · " } ?: "") + f.message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

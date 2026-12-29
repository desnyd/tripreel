package com.tripreel.app.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tripreel.app.ui.theme.TripReel
import com.tripreel.core.domain.checkup.ChinaHolidays
import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.model.TransportKind
import com.tripreel.core.domain.checkup.RoadbookNumbers.kmDuration
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode

@Composable
internal fun StopRow(
    s: Stop,
    leg: Leg?,
    dragging: Boolean = false,
    dragModifier: Modifier = Modifier,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onDelete: () -> Unit = {},
    onPickMode: () -> Unit = {},
    onEdit: () -> Unit = {},
    onOpen: () -> Unit = {},
    incoming: Leg? = null,
    incomingFrom: Stop? = null,
    onPickIncoming: () -> Unit = {},
    date: String? = null,
) {
    var menu by remember { mutableStateOf(false) }
    // 整张卡可点 = 看介绍和攻略；编辑和其他次要操作收进 ⋮（原来是 4 个 28dp 的字符按钮：触控目标太小，✕ 紧挨 ↓ 极易误删）
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onOpen),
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
                    if (s.suspect) {
                        Text("📍高德找到的是「${s.matchedName}」，可能不对 · 点这里确认", modifier = Modifier.clickable(onClick = onEdit).heightIn(min = 40.dp).padding(top = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    } else if (s.coord == null && s.type == StayType.Attraction) {
                        Text("📍地图上还没定位 · 点这里搜索", modifier = Modifier.clickable(onClick = onEdit).heightIn(min = 40.dp).padding(top = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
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
                if (incoming != null && incomingFrom != null) {
                    val from = if (incomingFrom.type == StayType.Hotel) "昨晚住宿（${incomingFrom.name.removePrefix("住：")}）" else "前一天「${incomingFrom.name}」"
                    LegLine(incoming, "从${from}出发：", date, onPickIncoming)
                }
                s.intro?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                s.notes?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                leg?.let { LegLine(it, "→ ", date, onPickMode) }
            }
        }
    }
}


/** 一段路：点开选交通方式（Q10：载具优先取段标注）；明示可点，并给足 40dp 触控高度。 */
@Composable
private fun LegLine(leg: Leg, prefix: String, date: String?, onPick: () -> Unit) {
    val g = leg.planned
    val dist = g?.distanceKm
    val dur = g?.durationMin
    Text(
        prefix + when {
            dist != null && dur != null && g.source == RouteSource.Planned -> "${leg.mode.label} ${kmDuration(dist, dur)}（已核对）· 换方式"
            dist != null && dur != null -> "${leg.mode.label} 约${kmDuration(dist, dur)}（估算）· 换方式"
            else -> "${leg.mode.label} ${leg.note ?: "还没核对路线"} · 换方式"
        },
        style = MaterialTheme.typography.labelMedium,
        color = if (g?.source == RouteSource.Planned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clickable(onClick = onPick).heightIn(min = 40.dp).padding(top = 8.dp),
    )
    val factor = ChinaHolidays.trafficFactor(date)
    if (factor > 1.0 && dur != null && leg.mode.kind == TransportKind.Road) {
        Text("⚠️ 节假日易堵，建议预留约${Math.round(dur * factor)}分钟", style = MaterialTheme.typography.labelSmall, color = TripReel.warn)
    }
}

/** 一次看全所有交通方式再选，不用一下一下点着轮换。 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ModePicker(leg: Leg, onPick: (TransportMode) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("这段路怎么走") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TransportMode.entries.forEach { m ->
                        FilterChip(selected = m == leg.mode, onClick = { onPick(m) }, label = { Text(m.label) })
                    }
                }
                Text(
                    "里程和耗时会重新核对" + if (leg.actual != null) "，已有的实拍轨迹会保留" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

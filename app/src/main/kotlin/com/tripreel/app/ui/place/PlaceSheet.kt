@file:OptIn(ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.place

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.editor.openNavigation
import com.tripreel.core.ai.SpotGuide
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import kotlinx.coroutines.CancellationException

/** 车站、休息点没什么可介绍的，不为它们花 AI 调用。 */
internal val Stop.wantsGuide: Boolean get() = type != StayType.TransitHub && type != StayType.Rest

/** 地点详情：介绍、玩法、导航。文字版、地图版、途中页共用。 */
@Composable
fun PlaceSheet(stop: Stop, a: TripAggregate, container: AppContainer, onEdit: (() -> Unit)?, onNearby: (() -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val day = a.days.firstOrNull { it.id == stop.dayId }
    val city = a.cityOf(stop)
    val wantsGuide = stop.wantsGuide

    var guide by remember(stop.id) { mutableStateOf<SpotGuide?>(null) }
    var error by remember(stop.id) { mutableStateOf<String?>(null) }
    var loading by remember(stop.id) { mutableStateOf(false) }
    // 第 0 次先读本机存的；之后都是用户点了「重新生成 / 重试」
    var attempt by remember(stop.id) { mutableStateOf(0) }
    LaunchedEffect(stop.id, attempt) {
        if (!wantsGuide) return@LaunchedEffect
        loading = true
        error = null
        try {
            // 打开时只读本机存过的；生成要用户点按钮
            guide = if (attempt == 0) container.savedGuide(stop, city) else container.spotGuide(stop, city, refresh = true)
            if (attempt > 0 && guide == null) error = "还没配置 AI，去「设置」填好 Key 就能看介绍和攻略。"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "攻略没生成出来：${e.message?.take(80) ?: "网络异常"}"
        }
        loading = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stop.name, style = MaterialTheme.typography.titleLarge)
            Text(
                listOfNotNull(
                    day?.let { "Day ${it.index}" },
                    city,
                    stop.startMinutes?.let { s -> clock(s) + (stop.endMinutes?.let { "–${clock(it)}" } ?: "") },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            stop.openTime?.let { Text("营业时间：$it", style = MaterialTheme.typography.bodyMedium) }
            stop.ticketYuan?.let { Text(if (it == 0.0) "门票：免费" else "门票：约 ${if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()} 元/人", style = MaterialTheme.typography.bodyMedium) }
            stop.notes?.let { Text("备注：$it", style = MaterialTheme.typography.bodyMedium) }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                stop.coord?.let { c ->
                    val mode = a.legs.firstOrNull { it.toStopId == stop.id }?.mode ?: a.trip.transportMode
                    Button(onClick = { openNavigation(context, container.toGcj(c), stop.name, mode) }) { Text("导航过去") }
                }
                onNearby?.let { OutlinedButton(onClick = it) { Text("附近") } }
                onEdit?.let { OutlinedButton(onClick = it) { Text("编辑") } }
            }

            val g = guide
            // 攻略没出来之前，先显示行程里自带的一句话介绍
            if (g?.usable != true) stop.intro?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (attempt > 0) Text("正在整理介绍和攻略…", style = MaterialTheme.typography.bodySmall)
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (g != null && !g.usable) Text("AI 对这个地方了解不多，就不乱写了。", style = MaterialTheme.typography.bodySmall)
            if (g != null && g.usable) {
                Text(g.intro, style = MaterialTheme.typography.bodyMedium)
                if (g.duration.isNotBlank()) Text("建议游玩：${g.duration}", style = MaterialTheme.typography.bodyMedium)
                if (g.bestTime.isNotBlank()) Text("最佳时间：${g.bestTime}", style = MaterialTheme.typography.bodyMedium)
                Section("不要错过", g.highlights.map { "• $it" })
                Section("经典玩法", g.route.mapIndexed { i, s -> "${i + 1}. $s" })
                Section("小提醒", g.tips.map { "• $it" })
                Text(
                    "攻略由 AI 整理，可能有误；票价、开放时间和预约要求以官方公告为准。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (wantsGuide && !loading && container.provider(AiFeature.GUIDE) != null) {
                if (g == null && error == null) Button(onClick = { attempt++ }) { Text("✨ 生成景点攻略") }
                else TextButton(onClick = { attempt++ }) { Text(if (error != null) "重试" else "重新生成") }
            }
        }
    }
}

@Composable
private fun Section(title: String, lines: List<String>) {
    if (lines.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

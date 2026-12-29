@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.trips

import com.tripreel.core.model.parseClock
import com.tripreel.core.model.formatClock
import com.tripreel.core.model.DEFAULT_DAY_START
import com.tripreel.app.ui.common.DayTimesRow
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tripreel.app.analytics.FunnelEvent
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.app.jobs.DraftJobs
import com.tripreel.core.ai.brief.BriefDiff
import com.tripreel.core.ai.brief.BriefRules
import com.tripreel.core.ai.brief.CityVisit
import com.tripreel.core.ai.brief.TripBrief
import com.tripreel.core.ai.brief.TripBriefJson
import com.tripreel.core.ai.brief.reviseBrief
import com.tripreel.core.model.PaceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private class ChatMsg(val fromUser: Boolean, val text: String)

private val EXAMPLES = listOf(
    "我从上海出发，终点苏州，3天行程，包括沿途和苏州重点景点",
    "上海去北京玩5天，上海只是出发点，想看故宫长城，不太赶",
    "杭州、苏州、无锡三个城市，周末两天，自驾，爱吃",
)

/** 折进「更多设置」的字段：AI 改到它们时自动展开，别让用户错过变化。 */
private val LOW_FREQUENCY_FIELDS = setOf("节奏", "偏好", "不想去")

// 需求聊到一半去设置填 Key，或 App 被系统回收，回来都接着聊
private val BriefSaver = Saver<TripBrief, String>(save = { TripBriefJson.encode(it) }, restore = { TripBriefJson.decode(it) })
private val ChatSaver = listSaver<SnapshotStateList<ChatMsg>, String>(
    save = { list -> list.map { (if (it.fromUser) "u" else "a") + it.text } },
    restore = { saved -> mutableStateListOf<ChatMsg>().apply { addAll(saved.map { ChatMsg(it[0] == 'u', it.substring(1)) }) } },
)

/**
 * AI 规划：一句话 → 需求确认卡 → 对话/直接修改 → 用户确认 → 才后台生成行程。
 *
 * 三种入口（一句话 / 聊天修改 / 直接改卡片）汇合到同一个 TripBrief，生成永远吃用户最后确认的那份。
 * 确认处展示的是代码从 TripBrief 生成的确定性摘要，而不是模型的复述——用户确认的就是真正会发给起草管线的参数。
 *
 * 渐进披露：首屏只有一句话输入框；分析后才展开需求卡；低频字段折进「更多设置」；
 * AI 每轮改了哪些字段会在卡片上方点名。点「生成」后任务交给应用级 [DraftJobs]，本页立即回首页，不再守着等 1-3 分钟。
 */
@Composable
fun AiPlannerForm(
    container: AppContainer,
    onStarted: () -> Unit,
    goSettings: () -> Unit,
    goManual: () -> Unit,
    initialInput: String? = null,
) {
    val scope = rememberCoroutineScope()
    var brief by rememberSaveable(stateSaver = BriefSaver) { mutableStateOf(TripBrief()) }
    val chat = rememberSaveable(saver = ChatSaver) { mutableStateListOf<ChatMsg>() }
    var warnings by remember { mutableStateOf<List<String>>(emptyList()) }
    var changed by remember { mutableStateOf<List<String>>(emptyList()) }
    var input by rememberSaveable { mutableStateOf("") }
    var thinking by remember { mutableStateOf(false) }
    var formOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var datePick by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val hasAi = container.provider(AiFeature.DRAFT) != null
    val job by container.draftJobs.state.collectAsState()
    val running = job is DraftJobs.State.Running

    /** 直接改卡片：不调模型，只改本地简报。 */
    fun edit(change: (TripBrief) -> TripBrief) { brief = change(brief); error = null }

    fun send(text: String) {
        val message = text.trim()
        if (message.isEmpty() || thinking) return
        val llm = container.provider(AiFeature.DRAFT)
        if (llm == null) {
            error = "一句话规划需要 AI Key。去设置填一个，或用「手动编排」自己排。"
            return
        }
        chat += ChatMsg(true, message)
        input = ""
        thinking = true
        error = null
        scope.launch {
            try {
                val before = brief
                val turn = reviseBrief(llm, before, message)
                container.funnel.hit(FunnelEvent.Analyzed)
                brief = turn.brief
                warnings = turn.warnings
                changed = BriefDiff.changedFields(before, turn.brief)
                if (changed.any { it in LOW_FREQUENCY_FIELDS }) moreOpen = true
                chat += ChatMsg(false, turn.reply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chat += ChatMsg(false, "没能理解这句话。换种说法再试，或者直接在下面的卡片里填。")
                error = "（${e.message?.take(60)}）"
            } finally {
                thinking = false
            }
        }
    }

    // 带着一句话进来（当季灵感）：有 AI 就直接分析，省一次点击；没 AI 只预填输入框
    LaunchedEffect(initialInput) {
        val sentence = initialInput?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (hasAi && chat.isEmpty()) send(sentence) else input = sentence
    }

    // ---- 1. 一句话 / 对话 ----
    if (!hasAi) NoKeyCard(goSettings, goManual)
    if (chat.isEmpty()) {
        Text("一句话说说你想怎么玩", style = MaterialTheme.typography.titleMedium)
        Text("我先整理成需求让你确认，确认后再生成路线和路书。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EXAMPLES.forEach { example ->
                AssistChip(onClick = { input = example }, label = { Text(example.take(13) + "…", style = MaterialTheme.typography.labelSmall) })
            }
        }
    }
    chat.forEach { m -> ChatBubble(m) }
    if (thinking) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
            Text("正在理解需求…", style = MaterialTheme.typography.bodySmall)
        }
    }
    OutlinedTextField(
        value = input, onValueChange = { input = it },
        label = { Text(if (chat.isEmpty()) "例如：我起点上海终点苏州，3天，包括沿途和苏州重点景点" else "还有要改的吗？如：加上无锡 / 改成4天 / 不去园林") },
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp), minLines = 2,
    )
    Button(
        enabled = input.isNotBlank() && !thinking,
        onClick = { send(input) },
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(12.dp),
    ) { Text(if (chat.isEmpty()) "分析需求" else "发送修改") }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

    // ---- 2. 需求卡：分析后（或用户主动要填表）才出现 ----
    val cardVisible = chat.isNotEmpty() || formOpen || brief.origin.isNotBlank() || brief.destination.isNotBlank()
    if (!cardVisible) {
        TextButton(onClick = { formOpen = true }, modifier = Modifier.fillMaxWidth()) { Text("跳过描述，逐项设置 ▸") }
        return
    }
    warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Text("需求确认卡", style = MaterialTheme.typography.titleMedium)
    if (changed.isNotEmpty()) {
        Text("✨ 刚更新了：${changed.joinToString("、")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    }
    BriefCard(
        brief = brief, edit = ::edit, moreOpen = moreOpen, onToggleMore = { moreOpen = !moreOpen },
        onPickDate = { datePick = true },
    )

    // ---- 3. 确认：代码生成的确定性摘要 + 主按钮 ----
    val blocker = BriefRules.blocker(brief)
    Card {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("将按这份需求生成", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(BriefRules.summary(brief), style = MaterialTheme.typography.bodyMedium)
            blocker?.let { Text("还不能生成：$it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
    Button(
        enabled = !running && !thinking && blocker == null && hasAi,
        onClick = {
            val refusal = container.draftJobs.start(brief)
            if (refusal != null) error = refusal else onStarted()
        },
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(14.dp),
    ) {
        Text(if (running) "已有行程在生成…" else "✅  需求没问题，生成行程", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
    }
    Text(
        "生成约需 1-3 分钟，在后台进行——点了就可以回首页做别的，完成后首页会提示。",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (datePick) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = brief.startDate?.let { runCatching { LocalDate.parse(it).toEpochDay() * 86_400_000L }.getOrNull() },
        )
        DatePickerDialog(
            onDismissRequest = { datePick = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        // DatePicker 返回 UTC 午夜毫秒：按 UTC 还原，atZone(systemDefault) 会差一天
                        val date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        edit { it.copy(startDate = date.toString()) }
                    }
                    datePick = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { datePick = false }) { Text("取消") } },
        ) { DatePicker(state = state, showModeToggle = false) }
    }
}

@Composable
private fun NoKeyCard(goSettings: () -> Unit, goManual: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("还没配置 AI Key", style = MaterialTheme.typography.titleSmall)
            Text("一句话规划和生成行程都需要 AI。可以去设置填 Key，或先用「手动编排」自己排（功能齐全）。", style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = goSettings) { Text("去设置 Key") }
                TextButton(onClick = goManual) { Text("手动编排") }
            }
        }
    }
}

@Composable
private fun ChatBubble(m: ChatMsg) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.fromUser) Arrangement.End else Arrangement.Start) {
        Box(
            Modifier.fillMaxWidth(0.88f).clip(RoundedCornerShape(14.dp))
                .background(if (m.fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                .padding(10.dp),
        ) { Text(m.text, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** 需求卡本体：高频字段常驻，低频字段折在「更多设置」里。 */
@Composable
private fun BriefCard(
    brief: TripBrief,
    edit: ((TripBrief) -> TripBrief) -> Unit,
    moreOpen: Boolean,
    onToggleMore: () -> Unit,
    onPickDate: () -> Unit,
) {
    var newCity by remember { mutableStateOf("") }
    var newAvoid by remember { mutableStateOf("") }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(brief.origin, { v -> edit { it.copy(origin = v) } }, label = { Text("起点") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(brief.destination, { v -> edit { it.copy(destination = v) } }, label = { Text("终点") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            SwitchRow("起点城市也安排景点", "关：起点只是出发点（如上海→北京，不排上海）", brief.originHasStops) { v -> edit { it.copy(originHasStops = v) } }
            SwitchRow("终点城市安排景点", "关：终点只是到达/返程（如玩完回上海）", brief.destinationHasStops) { v -> edit { it.copy(destinationHasStops = v) } }
            SwitchRow("沿途顺路景点", "在城市之间的路上顺带安排", brief.alongRoute) { v -> edit { it.copy(alongRoute = v) } }

            Text("途经/想去的城市（按游览顺序）", style = MaterialTheme.typography.labelLarge)
            brief.via.forEachIndexed { i, city ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${i + 1}. ${city.name}", Modifier.weight(1f))
                    OutlinedTextField(
                        value = city.days?.toString() ?: "",
                        onValueChange = { v ->
                            val days = v.filter(Char::isDigit).take(2).toIntOrNull()
                            edit { b -> b.copy(via = b.via.mapIndexed { j, c -> if (j == i) c.copy(days = days) else c }) }
                        },
                        label = { Text("天") }, singleLine = true, modifier = Modifier.width(72.dp),
                    )
                    IconButton(onClick = { edit { b -> b.copy(via = b.via.swapped(i, i - 1)) } }, enabled = i > 0) {
                        Icon(Icons.Filled.ArrowUpward, contentDescription = "上移 ${city.name}")
                    }
                    IconButton(onClick = { edit { b -> b.copy(via = b.via.swapped(i, i + 1)) } }, enabled = i < brief.via.lastIndex) {
                        Icon(Icons.Filled.ArrowDownward, contentDescription = "下移 ${city.name}")
                    }
                    IconButton(onClick = { edit { b -> b.copy(via = b.via.filterIndexed { j, _ -> j != i }) } }) {
                        Icon(Icons.Filled.Close, contentDescription = "删除 ${city.name}", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(newCity, { newCity = it }, label = { Text("添加城市（不填天数=AI 分配）") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedButton(enabled = newCity.isNotBlank(), onClick = {
                    val name = newCity.trim()
                    edit { b -> if (b.via.any { it.name == name }) b else b.copy(via = b.via + CityVisit(name)) }
                    newCity = ""
                }) { Text("加") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    if (brief.days == 0) "" else brief.days.toString(),
                    { v -> edit { it.copy(days = v.filter(Char::isDigit).take(2).toIntOrNull() ?: 0) } },
                    label = { Text("总天数") }, singleLine = true, modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    if (brief.travelers == 0) "" else brief.travelers.toString(),
                    { v -> edit { it.copy(travelers = v.filter(Char::isDigit).take(2).toIntOrNull() ?: 0) } },
                    label = { Text("人数") }, singleLine = true, modifier = Modifier.weight(1f),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPickDate, modifier = Modifier.weight(1f)) {
                    Text(brief.startDate?.let { "出发 $it" } ?: "出发日期（建议填，才有天气）")
                }
                if (brief.startDate != null) TextButton(onClick = { edit { it.copy(startDate = null) } }) { Text("清除") }
            }

            DayTimesRow(parseClock(brief.departTime) ?: DEFAULT_DAY_START, parseClock(brief.arriveBy)) { s, e ->
                edit { it.copy(departTime = formatClock(s), arriveBy = e?.let(::formatClock).orEmpty()) }
            }

            Text("交通方式", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!brief.selfDriving && !brief.mixedTransport, { edit { it.copy(selfDriving = false, mixedTransport = false) } }, label = { Text("公共交通") })
                FilterChip(brief.selfDriving, { edit { it.copy(selfDriving = true, mixedTransport = false) } }, label = { Text("全程自驾") })
                FilterChip(brief.mixedTransport, { edit { it.copy(selfDriving = false, mixedTransport = true) } }, label = { Text("混合") })
            }
            if (brief.mixedTransport) {
                OutlinedTextField(
                    brief.transportNote, { v -> edit { it.copy(transportNote = v) } },
                    label = { Text("怎么组合（可不填）") },
                    placeholder = { Text("如：飞到成都，租车自驾3天，再高铁去重庆") },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
            }

            TextButton(onClick = onToggleMore, modifier = Modifier.fillMaxWidth()) {
                Text(if (moreOpen) "收起更多设置 ▴" else "更多设置：节奏 / 偏好 / 不想去 ▾")
            }
            if (moreOpen) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(brief.pace == PaceMode.Leisure, { edit { it.copy(pace = PaceMode.Leisure) } }, label = { Text("休闲") })
                    FilterChip(brief.pace == PaceMode.Normal, { edit { it.copy(pace = PaceMode.Normal) } }, label = { Text("正常") })
                    FilterChip(brief.pace == PaceMode.Blitz, { edit { it.copy(pace = PaceMode.Blitz) } }, label = { Text("特种兵") })
                }
                OutlinedTextField(
                    brief.preferences, { v -> edit { it.copy(preferences = v) } },
                    label = { Text("偏好：带老人/想拍星空/博物馆迷…") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(newAvoid, { newAvoid = it }, label = { Text("不想去的地方") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedButton(enabled = newAvoid.isNotBlank(), onClick = {
                        val place = newAvoid.trim()
                        edit { b -> if (place in b.avoid) b else b.copy(avoid = b.avoid + place) }
                        newAvoid = ""
                    }) { Text("加") }
                }
                if (brief.avoid.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        brief.avoid.forEach { place ->
                            AssistChip(onClick = { edit { b -> b.copy(avoid = b.avoid - place) } }, label = { Text("$place ✕") })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

/** 交换两项；任一下标越界原样返回（首项↑、末项↓ 已被 enabled 挡住，这里是第二道保险）。 */
private fun <T> List<T>.swapped(i: Int, j: Int): List<T> {
    if (i !in indices || j !in indices) return this
    return toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
}

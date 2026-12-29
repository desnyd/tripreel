@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package com.tripreel.app.ui.trips

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tripreel.app.data.SampleTrip
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.checkup.CheckupScore
import com.tripreel.app.ui.theme.TripReel
import com.tripreel.core.domain.expense.ExpenseSplit
import com.tripreel.core.domain.expense.SplitItem
import com.tripreel.core.model.Trip
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 首页（仪表盘化）：英雄卡 CTA + 每张旅程卡自带状态条——
 * 出发倒计时 / 体检分 / 素材数 / 台账待结算，行后行程直接给「去成片」入口。
 * 亮点不该藏在子页：打开首页就要能看见每段旅程"进行到哪一步"。
 */
@Composable
fun TripListScreen(
    container: AppContainer,
    onOpen: (String) -> Unit,
    /** prefill 非空 = 用户点了「当季去哪儿」的某一句，进规划页后自动分析。 */
    onNewTrip: (prefill: String?) -> Unit,
    onCopyPaste: () -> Unit,
    onFootprint: () -> Unit,
    onSettings: () -> Unit,
    onOpenFilm: (String) -> Unit = {},
    onYearFilm: (Int) -> Unit = {},
) {
    // Flow 必须 remember：watchXxx() 每次调用返回新 Flow，collectAsState 会因 key 变化在每次重组时取消并重订阅
    val trips by remember { container.repo.watchTrips() }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var pendingDelete by remember { mutableStateOf<Trip?>(null) }
    var showYearDialog by remember { mutableStateOf(false) }
    val years = remember(trips) { com.tripreel.app.film.YearFilmFactory.yearsOf(trips) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("旅程", style = MaterialTheme.typography.titleLarge) },
            actions = {
                if (years.isNotEmpty()) {
                    TextButton(onClick = { showYearDialog = true }) { Text("年度", fontWeight = FontWeight.SemiBold) }
                }
                TextButton(onClick = onFootprint) { Text("足迹", fontWeight = FontWeight.SemiBold) }
                IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, contentDescription = "设置") }
            },
        )
    }) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            HeroCard(onNewTrip = { onNewTrip(null) }, onCopyPaste = onCopyPaste)
            DraftJobCard(
                container = container,
                onOpen = onOpen,
                onSettings = onSettings,
                onManual = { onNewTrip(null) },
            )
            SeasonalIdeasRow(onPick = { sentence -> onNewTrip(sentence) })
            Spacer(Modifier.height(14.dp))
            if (trips.isEmpty()) {
                Text(
                    "还没有旅程——上面两种方式，一句话或一篇笔记就能开始",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            if (container.repo.loadAggregate(SampleTrip.ID) == null) {
                                container.repo.saveAggregate(SampleTrip.build(LocalDate.now()))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("🎁 载入「大理·丽江 3 日」示例，先逛一圈所有功能") }
            } else {
                Text(
                    "我的旅程 · ${trips.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(trips, key = { it.id }) { trip ->
                    TripCard(
                        trip = trip,
                        container = container,
                        onClick = { onOpen(trip.id) },
                        onDelete = { pendingDelete = trip },
                        onOpenFilm = { onOpenFilm(trip.id) },
                    )
                }
            }
        }
    }

    pendingDelete?.let { t ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除「${t.name}」？") },
            text = { Text("行程与挂接的照片引用将一并删除（照片文件本身不动）。") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { container.repo.deleteTrip(t.id) }
                    pendingDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }

    if (showYearDialog) {
        AlertDialog(
            onDismissRequest = { showYearDialog = false },
            title = { Text("生成年度回顾影片") },
            text = {
                Column {
                    Text("把选中年份的所有旅程合成一部回顾片——每段旅程浓缩成影片里的一天。",
                        style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    years.forEach { y ->
                        TextButton(
                            onClick = { showYearDialog = false; onYearFilm(y) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("$y 年（${trips.count { it.startDate?.take(4) == y.toString() }} 段旅程）") }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showYearDialog = false }) { Text("取消") } },
        )
    }
}

/** 全宽渐变英雄卡：主 CTA + 次选「抄作业」，替代原右下角 FAB。 */
@Composable
private fun HeroCard(onNewTrip: () -> Unit, onCopyPaste: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.linearGradient(TripReel.HeroGradient), RoundedCornerShape(22.dp))
            .clickable(onClick = onNewTrip)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(Color.White.copy(alpha = 0.22f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) { Text("✨", fontSize = 22.sp) }
            Spacer(Modifier.height(0.dp))
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(
                    "AI 起草行程",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "一句话生成 · 逐站可改 · 高德实测里程",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                .clickable(onClick = onCopyPaste)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("📋", fontSize = 16.sp)
            Text(
                "抄作业：把小红书 / 点评笔记变成行程",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 旅程阶段（纯函数，可单测）：无日期=null；结束日在今天之后=行前；否则=行后。 */
internal fun tripPhase(trip: Trip, today: LocalDate): Pair<Boolean, Long>? {
    val start = trip.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    val ended = start.plusDays((trip.days - 1).coerceAtLeast(0).toLong())
    return if (ended >= today) false to ChronoUnit.DAYS.between(today, start) else true to 0L
}

@Composable
private fun TripCard(
    trip: Trip,
    container: AppContainer,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onOpenFilm: () -> Unit,
) {
    val context = LocalContext.current
    // Flow 必须 remember：每张卡 3 个订阅，不 remember 就是「每次重组都取消并重订阅 = 反复查库」
    val media by remember(trip.id) { container.repo.watchMedia(trip.id) }.collectAsState(initial = emptyList())
    val expenses by remember(trip.id) { container.repo.watchExpenses(trip.id) }.collectAsState(initial = emptyList())
    val payments by remember(trip.id) { container.repo.watchPayments(trip.id) }.collectAsState(initial = emptyList())
    var score by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(trip.id, trip.updatedAt) {
        val a = container.repo.loadAggregate(trip.id)
        // 行程检查是 CPU 活：别占主线程，卡片一多首页滚动会掉帧
        score = a?.let { withContext(Dispatchers.Default) { CheckupScore.score(CheckupScore.run(it)) } }
    }
    val phase = remember(trip.startDate, trip.days) { tripPhase(trip, LocalDate.now()) }
    val postTrip = phase?.first == true
    val unsettled = remember(expenses, payments) {
        val travelers = context.getSharedPreferences("tripreel_trip_cfg", android.content.Context.MODE_PRIVATE)
            .getString("travelers.${trip.id}", "我").orEmpty()
            .split("、", ",", "，").map { it.trim() }.filter { it.isNotEmpty() }
        if (travelers.size > 1 && expenses.isNotEmpty()) {
            ExpenseSplit.settle(
                expenses.filter { it.payer.isNotEmpty() }.map { com.tripreel.app.ui.expense.expenseSplitItem(it, travelers) },
                payments.map { com.tripreel.core.domain.expense.PayItem(it.fromName, it.toName, it.amountCents) },
            ).size
        } else 0
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onDelete),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(trip.name, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(3.dp))
                    val meta = buildString {
                        // 多城市行程显示完整路线（上海 → 苏州 → 杭州），单城保持「出发地 → 」
                        if (trip.meta.waypoints.isNotEmpty()) {
                            append(trip.meta.routeLabel(trip.origin, trip.destination)).append(" · ")
                        } else {
                            trip.origin?.let { append("$it → ") }
                        }
                        append("${trip.days}天")
                        trip.startDate?.let { append(" · $it") }
                        if (trip.travelers > 1) append(" · ${trip.travelers}人")
                    }
                    Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // 阶段徽章：行前带倒计时，行后提示成片
                phase?.let { (post, daysUntil) ->
                    val label = when {
                        post -> "行后"
                        daysUntil == 0L -> "今天出发"
                        daysUntil < 0L -> "进行中"
                        else -> "${daysUntil}天后出发"
                    }
                    Box(
                        Modifier
                            .background(
                                if (post) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.primaryContainer,
                                RoundedCornerShape(999.dp),
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (post) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                // 删除入口原来只有「长按」，没人会发现：给一个看得见的 ⋮（长按仍保留）
                var menuOpen by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "「${trip.name}」的更多操作", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("打开") }, onClick = { menuOpen = false; onClick() })
                        DropdownMenuItem(
                            text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                            onClick = { menuOpen = false; onDelete() },
                        )
                    }
                }
            }
            // 状态条：行程健康分 / 素材 / 台账——亮点前置，不用点进去才知道进度
            val chips = buildList {
                score?.let { add(if (it >= 85) "行程健康 $it 分" else "行程健康 $it 分 · 有风险待看") }
                if (media.isNotEmpty()) add("🎬 ${media.size} 素材")
                if (expenses.isNotEmpty()) {
                    val totalYuan = expenses.sumOf { it.cnyCents } / 100
                    add(if (unsettled > 0) "💸 ¥$totalYuan · $unsettled 笔待转" else "💰 ¥$totalYuan")
                }
            }
            if (chips.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    chips.forEach { c ->
                        Text(c, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (postTrip && media.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenFilm)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("🎞️", fontSize = 15.sp)
                    Text(
                        "${media.size} 张照片等你成片 · 一键生成",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(start = 8.dp).weight(1f),
                    )
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

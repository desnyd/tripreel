@file:OptIn(ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.expense

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.AlertDialog
import androidx.core.content.FileProvider
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.theme.TripReel
import com.tripreel.core.data.repo.Expense
import com.tripreel.core.data.repo.Payment
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.expense.ExpenseCategory
import com.tripreel.core.domain.expense.ExpenseSplit
import com.tripreel.core.domain.expense.PayItem
import com.tripreel.core.domain.expense.SplitItem
import com.tripreel.core.domain.expense.SplitMode
import com.tripreel.core.data.repo.TripSettings
import com.tripreel.core.model.newId
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import java.time.LocalDate

private fun fmtYuan(cents: Long): String {
    val yuan = cents / 100
    val frac = (cents % 100).toInt()
    return "¥" + "%,d".format(yuan) + if (frac > 0) ".%02d".format(frac) else ""
}

internal fun parseYuan(text: String): Long? =
    text.trim().replace(",", "").toDoubleOrNull()?.let { if (it < 0) null else Math.round(it * 100) } // 19.99 * 100 = 1998.99…，直接截断会少一分钱

/** 内置粗汇率（到人民币），录入时可改；本地优先不联网。 */
internal val RATES_TO_CNY = linkedMapOf(
    "CNY" to 1.0, "USD" to 7.1, "EUR" to 7.8, "JPY" to 0.048,
    "THB" to 0.21, "KRW" to 0.0052, "HKD" to 0.92, "TWD" to 0.22,
)

internal fun splitNames(csv: String): List<String> =
    csv.split('，', ',', '、').map { it.trim() }.filter { it.isNotEmpty() }

/** 一笔账 → AA 引擎输入（按外币折人民币结算；参与人空=全员）。 */
fun expenseSplitItem(e: Expense, all: List<String>): SplitItem {
    val parts = splitNames(e.participantNames).ifEmpty { all }
    val shares = e.sharesText.split(',', '，').mapNotNull { it.trim().toLongOrNull() }
    return SplitItem(e.payer, e.cnyCents, parts, SplitMode.from(e.splitMode), shares)
}

private val CAT_COLORS = listOf(
    Color(0xFFE4572E), Color(0xFF17A398), Color(0xFFF4A63A),
    Color(0xFF6C63FF), Color(0xFFD1495B), Color(0xFF4A7C59), Color(0xFF8D817B),
)

/**
 * 支出台账 v2：按笔分摊（四种模式）+ 多币种 + 结算中心（净额/最小转账/标记已结）+ CSV 导出 + 类别环形图。
 * 同行人名单/预算随行程存库、随备份走（本地优先，无账号）。
 */
@Composable
fun ExpenseScreen(container: AppContainer, tripId: String, back: () -> Unit, quickAdd: Boolean = false) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var agg by remember { mutableStateOf<TripAggregate?>(null) }
    LaunchedEffect(tripId) { agg = container.repo.loadAggregate(tripId) }
    // remember：watchXxx() 每次调用都是新 Flow，不包就会每次重组重订阅
    val expenses by remember(tripId) { container.repo.watchExpenses(tripId) }.collectAsState(initial = emptyList())
    val payments by remember(tripId) { container.repo.watchPayments(tripId) }.collectAsState(initial = emptyList())

    val settings by remember(tripId) { container.repo.watchSettings(tripId) }.collectAsState(initial = TripSettings())
    // 输入框以本地文字为准：跟着库走的话，写库的往返延迟会把刚打的字顶回去
    var typedTravelers by remember { mutableStateOf<String?>(null) }
    val travelersText = typedTravelers ?: settings.companions
    val travelers = splitNames(travelersText).ifEmpty { listOf("我") }

    var showDialog by remember { mutableStateOf(quickAdd) }
    var editing by remember { mutableStateOf<Expense?>(null) }
    val budgetCents = settings.budgetCents
    var budgetEdit by remember { mutableStateOf(false) }

    val total = expenses.sumOf { it.cnyCents }
    val byCat = expenses.groupBy { it.category }.mapValues { e -> e.value.sumOf { it.cnyCents } }
    val stopNames = agg?.stops?.associate { it.id to it.name } ?: emptyMap()
    val splitItems = expenses.filter { it.payer.isNotEmpty() }.map { expenseSplitItem(it, travelers) }
    val payItems = payments.map { PayItem(it.fromName, it.toName, it.amountCents) }
    val net = if (travelers.size > 1) ExpenseSplit.netByPerson(splitItems, payItems) else emptyMap()
    val transfers = if (travelers.size > 1) ExpenseSplit.settle(splitItems, payItems) else emptyList()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("台账" + (agg?.trip?.name?.let { " · $it" } ?: "")) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
                actions = {
                    if (expenses.isNotEmpty()) {
                        TextButton(onClick = {
                            val csv = buildCsv(expenses, stopNames)
                            val dir = java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }
                            val f = java.io.File(dir, "ledger-${LocalDate.now()}.csv")
                            f.writeText(csv, Charsets.UTF_8)
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/csv"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { ctx.startActivity(android.content.Intent.createChooser(send, "导出台账 CSV")) }
                                .onFailure { android.widget.Toast.makeText(ctx, "无法启动分享", android.widget.Toast.LENGTH_SHORT).show() }
                        }) { Text("导出") }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { editing = null; showDialog = true },
                containerColor = TripReel.HeroGradient.last(),
                contentColor = androidx.compose.ui.graphics.Color.White,
                text = { Text("记一笔") },
                icon = { Text("+", fontWeight = FontWeight.Bold) },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 8.dp, bottom = 96.dp)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("总支出（折人民币）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtYuan(total), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        val foreign = expenses.filter { it.currency != "CNY" }
                        if (foreign.isNotEmpty()) {
                            Text(
                                "外币 ${foreign.size} 笔：" + foreign.groupBy { it.currency }.entries.joinToString(" ") { (c, es) -> "$c ${"%,.2f".format(es.sumOf { it.amountCents } / 100.0)}" },
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // 预算 vs 实际（B8）：超支变红
                        if (budgetCents > 0L) {
                            val over = total > budgetCents
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("预算 ${fmtYuan(budgetCents)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    if (over) "超支 ${fmtYuan(total - budgetCents)}" else "余 ${fmtYuan(budgetCents - total)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                                )
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(999.dp)),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth((total.toFloat() / budgetCents).coerceIn(0f, 1f))
                                        .height(8.dp)
                                        .background(
                                            if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                            RoundedCornerShape(999.dp),
                                        ),
                                )
                            }
                            TextButton(onClick = { budgetEdit = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp, 2.dp)) {
                                Text("改预算", style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            TextButton(onClick = { budgetEdit = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp, 2.dp)) {
                                Text("＋ 设预算 · 实际对预算一目了然", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (travelers.size > 1 && expenses.isNotEmpty()) {
                            Text("人均 ${fmtYuan(total / travelers.size)}（${travelers.size} 人）",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }

            // 类别环形图 + 图例
            if (byCat.isNotEmpty()) {
                item {
                    Card {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            val sorted = byCat.entries.sortedByDescending { it.value }
                            val sum = sorted.sumOf { it.value }.coerceAtLeast(1L)
                            Canvas(Modifier.size(110.dp)) {
                                var start = -90f
                                sorted.forEachIndexed { i, (_, cents) ->
                                    val sweep = cents.toFloat() / sum * 360f
                                    drawArc(
                                        color = CAT_COLORS[i % CAT_COLORS.size],
                                        startAngle = start, sweepAngle = (sweep - 1.5f).coerceAtLeast(1f),
                                        useCenter = false,
                                        style = Stroke(width = 26.dp.toPx()),
                                    )
                                    start += sweep
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                sorted.forEachIndexed { i, (cat, cents) ->
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(Modifier.size(9.dp).background(CAT_COLORS[i % CAT_COLORS.size], RoundedCornerShape(2.dp)))
                                        Text(ExpenseCategory.from(cat).label, style = MaterialTheme.typography.labelMedium)
                                        Text(fmtYuan(cents), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 结算中心
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("结算中心", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = travelersText,
                            onValueChange = { v ->
                                typedTravelers = v
                                container.appScope.launch { container.repo.updateSettings(tripId) { it.copy(companions = v) } }
                            },
                            label = { Text("同行人（逗号分隔，第一列默认「我」）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        when {
                            travelers.size <= 1 -> Text("填 2 个以上名字后自动算最小转账方案。", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> {
                                if (net.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        net.entries.sortedByDescending { it.value }.forEach { (p, v) ->
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(p, style = MaterialTheme.typography.bodyMedium)
                                                Text(
                                                    if (v > 0) "应收 ${fmtYuan(v)}" else "应付 ${fmtYuan(-v)}",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (v > 0) TripReel.ok else MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        }
                                    }
                                }
                                when {
                                    transfers.isEmpty() -> Text("净额已平，不用转。", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                                    else -> transfers.forEach { tr ->
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${tr.from} → ${tr.to}  ${fmtYuan(tr.amountCents)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                            TextButton(onClick = {
                                                scope.launch {
                                                    container.repo.addPayment(
                                                        Payment(
                                                            id = newId("pm"),
                                                            tripId = tripId,
                                                            fromName = tr.from, toName = tr.to,
                                                            amountCents = tr.amountCents,
                                                            date = LocalDate.now().toString(),
                                                            note = "最小转账方案",
                                                        ),
                                                    )
                                                }
                                            }, contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp, 0.dp)) {
                                                Text("已转", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (payments.isNotEmpty()) {
                            Text("结算记录", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            payments.forEach { pm ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("${pm.fromName} → ${pm.toName}  ${fmtYuan(pm.amountCents)} · ${pm.date.takeLast(5)}",
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { scope.launch { container.repo.deletePayment(pm.id) } }, contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp, 0.dp)) {
                                        Text("撤销", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                        Text("每笔可单独选参与人和分法；「已转」记一笔结算并自动冲净额。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (expenses.isEmpty()) {
                item {
                    Text("还没有记录。右下角「记一笔」开始。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                }
            } else {
                item { Text("共 ${expenses.size} 笔", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(expenses, key = { it.id }) { e ->
                    Card(onClick = { editing = e; showDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(e.date.takeLast(5), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(44.dp))
                            Column(Modifier.weight(1f)) {
                                Text(ExpenseCategory.from(e.category).label + (e.note.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
                                val parts = splitNames(e.participantNames)
                                val extra = listOfNotNull(
                                    e.payer.takeIf { it.isNotBlank() }?.let { "$it 垫付" },
                                    e.splitMode.takeIf { it != "EQUAL" && it.isNotEmpty() }?.let { SplitMode.from(it).label },
                                    e.stopId.takeIf { it.isNotBlank() }?.let { stopNames[it] }?.let { "在$it" },
                                    parts.takeIf { it.size > 1 }?.let { "${it.size} 人分摊" },
                                ).joinToString(" ")
                                if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                if (e.currency != "CNY" && !e.currency.isNullOrEmpty()) {
                                    Text("${"%,.2f".format(e.amountCents / 100.0)} ${e.currency}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(fmtYuan(e.cnyCents), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                } else {
                                    Text(fmtYuan(e.amountCents), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (budgetEdit) {
        var text by remember { mutableStateOf(if (budgetCents > 0) (budgetCents / 100).toString() else "") }
        AlertDialog(
            onDismissRequest = { budgetEdit = false },
            title = { Text("行程预算（元）") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text("整行程预算，留空=取消") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val cents = text.trim().takeIf { it.isNotEmpty() }?.let { parseYuan(it) } ?: 0L
                    container.appScope.launch { container.repo.updateSettings(tripId) { it.copy(budgetCents = cents) } }
                    budgetEdit = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { budgetEdit = false }) { Text("取消") } },
        )
    }

    if (showDialog) {
        ExpenseDialog(
            container = container,
            current = editing,
            tripId = tripId,
            travelers = travelers,
            stops = (agg?.stops ?: emptyList()).map { it.id to it.name },
            defaultDate = agg?.days?.lastOrNull()?.date ?: LocalDate.now().toString(),
            onDismiss = { showDialog = false },
            onSave = { e ->
                showDialog = false
                scope.launch {
                    if (editing == null) container.repo.addExpense(e) else container.repo.updateExpense(e)
                }
            },
            onDelete = { e ->
                showDialog = false
                scope.launch { container.repo.deleteExpense(e.id) }
            },
        )
    }
}

private fun csvCell(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

private fun buildCsv(expenses: List<Expense>, stopNames: Map<String, String>): String {
    val sb = StringBuilder("﻿") // UTF-8 BOM，Excel 不乱码
    sb.append("日期,类别,备注,垫付人,原币金额,币种,汇率,折合人民币,分账方式,参与人,精确分/权重,挂站\n")
    for (e in expenses.sortedBy { it.date }) {
        val parts = splitNames(e.participantNames)
        sb.append(
            listOf(
                e.date, ExpenseCategory.from(e.category).label, e.note, e.payer,
                "%.2f".format(e.amountCents / 100.0), e.currency, e.rateToCny.toString(), "%.2f".format(e.cnyCents / 100.0),
                SplitMode.from(e.splitMode).label, parts.joinToString(" "), e.sharesText, e.stopId.takeIf { it.isNotEmpty() }?.let { stopNames[it] }.orEmpty(),
            ).joinToString(",") { csvCell(it) },
        )
        sb.append('\n')
    }
    return sb.toString()
}

@Composable
private fun ExpenseDialog(
    container: AppContainer,
    current: Expense?,
    tripId: String,
    travelers: List<String>,
    stops: List<Pair<String, String>>,
    defaultDate: String,
    onDismiss: () -> Unit,
    onSave: (Expense) -> Unit,
    onDelete: (Expense) -> Unit,
) {
    var amountText by remember { mutableStateOf(current?.let { fmtYuan(it.amountCents).removePrefix("¥") } ?: "") }
    var category by remember { mutableStateOf(ExpenseCategory.from(current?.category ?: "")) }
    var date by remember { mutableStateOf(current?.date ?: defaultDate) }
    var payer by remember { mutableStateOf(current?.payer?.takeIf { it.isNotEmpty() } ?: travelers.first()) }
    var note by remember { mutableStateOf(current?.note ?: "") }
    var stopId by remember { mutableStateOf(current?.stopId ?: "") }
    var stopMenu by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // v2：分摊 + 币种
    var mode by remember { mutableStateOf(SplitMode.from(current?.splitMode ?: "")) }
    var participants by remember { mutableStateOf(splitNames(current?.participantNames ?: "").ifEmpty { travelers }.toSet().plus(payer)) }
    var exactTexts by remember {
        mutableStateOf(
            splitNames(current?.participantNames ?: "").ifEmpty { travelers }
                .mapIndexed { i, p -> p to (current?.sharesText?.split(',', '，')?.getOrNull(i)?.trim()?.toLongOrNull()?.let { "%.2f".format(it / 100.0) } ?: "") }
                .toMap(),
        )
    }
    var shareTexts by remember {
        mutableStateOf(
            splitNames(current?.participantNames ?: "").ifEmpty { travelers }
                .mapIndexed { i, p -> p to (current?.sharesText?.split(',', '，')?.getOrNull(i)?.trim() ?: "1") }
                .toMap(),
        )
    }
    var currency by remember { mutableStateOf(current?.currency?.takeIf { it.isNotEmpty() } ?: "CNY") }
    var rateText by remember { mutableStateOf(current?.rateToCny?.takeIf { it != 1.0 }?.toString() ?: RATES_TO_CNY[currency]?.toString() ?: "1.0") }
    // v2：AI 小票识别（视觉模型 → 预填，识别不出的不动）
    val dialogScope = rememberCoroutineScope()
    var receiptBusy by remember { mutableStateOf(false) }
    var receiptStatus by remember { mutableStateOf<String?>(null) }
    val receiptPicker = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val llm = container.provider(com.tripreel.app.di.AiFeature.RECEIPT)
        if (llm == null) { receiptStatus = "未配置 AI Key，去设置页"; return@rememberLauncherForActivityResult }
        if (!llm.supportsVision) { receiptStatus = "当前模型不支持视觉，去设置选支持视觉的渠道"; return@rememberLauncherForActivityResult }
        receiptBusy = true; receiptStatus = "识别小票中…"
        dialogScope.launch {
            try {
                val b64 = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.tripreel.app.film.encodeScaledBase64(container.appCtx, uri.toString(), 768) }.getOrNull()
                } ?: throw Exception("读不出图片")
                val r = com.tripreel.core.ai.generateReceipt(llm, b64)
                r.amount?.let { amountText = if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
                r.currency?.takeIf { it in RATES_TO_CNY }?.let { c -> currency = c; rateText = RATES_TO_CNY[c]?.toString() ?: "1.0" }
                r.category?.let { category = ExpenseCategory.from(it) }
                r.date?.takeIf { it.length == 10 }?.let { date = it }
                r.merchant?.takeIf { it.isNotBlank() }?.let { if (note.isBlank()) note = it }
                receiptStatus = "已识别，请核对金额"
            } catch (e: Exception) {
                receiptStatus = "识别失败：${e.message?.take(80)}"
            }
            receiptBusy = false
        }
    }

    val orderedParts = (travelers + participants).filter { it in participants }.distinct()
    val amountCents = parseYuan(amountText)
    val exactSum = orderedParts.sumOf { parseYuan(exactTexts[it].orEmpty()) ?: 0L }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (current == null) "记一笔" else "编辑这笔") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (current == null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { receiptPicker.launch("image/*") }, enabled = !receiptBusy) {
                            Text(if (receiptBusy) "识别中…" else "📷 小票识别")
                        }
                        receiptStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f)) }
                    }
                }
                OutlinedTextField(value = amountText, onValueChange = { amountText = it }, label = { Text(if (currency == "CNY") "金额（元）" else "金额（$currency）") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = error != null, modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RATES_TO_CNY.keys.forEach { c ->
                        FilterChip(selected = currency == c, onClick = { currency = c; rateText = RATES_TO_CNY[c]?.toString() ?: "1.0" }, label = { Text(c) })
                    }
                }
                if (currency != "CNY") {
                    OutlinedTextField(value = rateText, onValueChange = { rateText = it }, label = { Text("1 $currency = ? 元（可改）") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExpenseCategory.entries.forEach { c ->
                        FilterChip(selected = category == c, onClick = { category = c }, label = { Text(c.label) })
                    }
                }
                OutlinedTextField(value = date, onValueChange = { date = it }, label = { Text("日期 yyyy-MM-dd") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("谁垫付：", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    travelers.forEach { p ->
                        FilterChip(selected = payer == p, onClick = { payer = p; participants = participants.plus(p) }, label = { Text(p) })
                    }
                }
                Text("怎么分：", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SplitMode.entries.forEach { m ->
                        FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.label) })
                    }
                }
                if (mode != SplitMode.SELF) {
                    Text("谁参与分摊：", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        travelers.forEach { p ->
                            FilterChip(
                                selected = p in participants,
                                onClick = {
                                    participants = if (p in participants) {
                                        if (p == payer) participants else participants.minus(p)
                                    } else participants.plus(p)
                                },
                                label = { Text(p) },
                            )
                        }
                    }
                    if (mode == SplitMode.EXACT) {
                        orderedParts.forEach { p ->
                            OutlinedTextField(
                                value = exactTexts[p].orEmpty(),
                                onValueChange = { exactTexts = exactTexts + (p to it) },
                                label = { Text(if (p == payer) "$p（垫付人）应担" else "$p 应担") },
                                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (amountCents != null && exactSum > 0 && exactSum != amountCents) {
                            Text(
                                if (exactSum > amountCents) "各人应担合计 ${fmtYuan(exactSum)} 已超过总额" else "差额 ${fmtYuan(amountCents - exactSum)} 自动算垫付人的",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (exactSum > amountCents) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                    if (mode == SplitMode.SHARE) {
                        Text("权重按人头（如按天数 3:1）：", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            orderedParts.forEach { p ->
                                OutlinedTextField(
                                    value = shareTexts[p].orEmpty(),
                                    onValueChange = { shareTexts = shareTexts + (p to it) },
                                    label = { Text(p, fontSize = 11.sp) },
                                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.width(96.dp),
                                )
                            }
                        }
                    }
                } else {
                    Text("这笔由「$payer」自付，不参与 AA。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    OutlinedButton(onClick = { stopMenu = true }) {
                        Text(if (stopId.isEmpty()) "挂到站点（可选）" else "在 ${stops.firstOrNull { it.first == stopId }?.second ?: "?"}")
                    }
                    DropdownMenu(expanded = stopMenu, onDismissRequest = { stopMenu = false }) {
                        DropdownMenuItem(text = { Text("不挂站") }, onClick = { stopId = ""; stopMenu = false })
                        stops.forEach { (id, name) ->
                            DropdownMenuItem(text = { Text(name) }, onClick = { stopId = id; stopMenu = false })
                        }
                    }
                }
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("备注（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val cents = parseYuan(amountText)
                if (cents == null || cents <= 0L) { error = "金额要大于 0 的数字"; return@TextButton }
                if (mode == SplitMode.EXACT && exactSum > cents) { error = "各人应担合计超过总额"; return@TextButton }
                val rate = rateText.toDoubleOrNull()?.takeIf { it > 0 } ?: RATES_TO_CNY[currency] ?: 1.0
                val parts = if (mode == SplitMode.SELF) listOf(payer) else orderedParts
                val shares = when (mode) {
                    SplitMode.EXACT -> parts.joinToString(",") { (parseYuan(exactTexts[it].orEmpty()) ?: 0L).toString() }
                    SplitMode.SHARE -> parts.joinToString(",") { shareTexts[it]?.trim()?.toLongOrNull()?.coerceAtLeast(0L)?.toString() ?: "1" }
                    else -> ""
                }
                onSave(
                    Expense(
                        id = current?.id ?: newId("ex"),
                        tripId = current?.tripId ?: tripId,
                        category = category.name,
                        amountCents = cents,
                        payer = payer,
                        note = note.trim(),
                        date = date.trim().takeIf { it.length == 10 } ?: LocalDate.now().toString(),
                        stopId = stopId,
                        splitMode = mode.name,
                        participantNames = parts.joinToString(","),
                        sharesText = shares,
                        currency = currency,
                        rateToCny = if (currency == "CNY") 1.0 else rate,
                    ),
                )
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (current != null) TextButton(onClick = { onDelete(current) }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

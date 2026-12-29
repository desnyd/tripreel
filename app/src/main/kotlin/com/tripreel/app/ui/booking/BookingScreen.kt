@file:OptIn(ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.booking

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.app.film.encodeScaledBase64
import com.tripreel.app.ui.editor.StartDateDialog
import com.tripreel.core.ai.draft.parseClock
import com.tripreel.core.ai.generateBooking
import com.tripreel.core.data.repo.Booking
import com.tripreel.core.data.repo.BookingKind
import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.model.newId
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 订单证件夹：酒店、车票、门票的订单号和截图，途中页按日期自动显示。 */
@Composable
fun BookingScreen(tripId: String, container: AppContainer, back: () -> Unit) {
    val list by remember(tripId) { container.repo.watchBookings(tripId) }.collectAsState(null)
    val startDate by produceState<String?>(null, tripId) { value = container.repo.trip(tripId)?.startDate }
    var editing by remember { mutableStateOf<Booking?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("订单证件") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { editing = Booking(newId("bk"), tripId, BookingKind.Hotel, "") }) { Text("＋ 添加订单") }
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    if (list?.isEmpty() == true) "把酒店、车票、门票的订单截图放进来，到了那天会自动出现在「途中」页，没网也能打开。"
                    else "点一张订单可以修改。截图只存在这台手机里，不进备份文件。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(list.orEmpty(), key = { it.id }) { b -> BookingCard(b, onClick = { editing = b }) }
        }
    }
    editing?.let { b -> BookingDialog(b, isNew = list.orEmpty().none { it.id == b.id }, startDate, container, onDismiss = { editing = null }) }
}

@Composable
private fun BookingDialog(b: Booking, isNew: Boolean, tripStart: String?, container: AppContainer, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(b.kind) }
    var title by remember { mutableStateOf(b.title) }
    var date by remember { mutableStateOf(b.date) }
    var endDate by remember { mutableStateOf(b.endDate) }
    var time by remember { mutableStateOf(b.startMinutes?.let(::clock).orEmpty()) }
    var code by remember { mutableStateOf(b.code) }
    var note by remember { mutableStateOf(b.note) }
    var images by remember { mutableStateOf(b.images) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) } // "start" / "end"
    var viewing by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val hotel = kind == BookingKind.Hotel
    val timeOk = hotel || time.isBlank() || parseClock(time) != null
    val datesOk = !hotel || date.isEmpty() || endDate.isEmpty() || endDate >= date

    fun drop(names: List<String>) { container.appScope.launch(Dispatchers.IO) { BookingFiles.delete(container.appCtx, names) } }
    /** 不保存就关：这次新加的图片一起清掉。 */
    fun cancel() { drop(images - b.images.toSet()); onDismiss() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val added = withContext(Dispatchers.IO) { uris.mapNotNull { BookingFiles.import(container.appCtx, it) } }
            images = images + added
            status = if (added.size < uris.size) "${uris.size - added.size} 张图片打不开，没加进来" else null
            busy = false
        }
    }

    fun recognize() {
        val llm = container.provider(AiFeature.RECEIPT)
        if (llm == null) { status = "还没配置 AI，可以手动填写"; return }
        if (!llm.supportsVision) { status = "当前 AI 模型看不了图，可以手动填写，或去设置换一个"; return }
        busy = true
        status = "识别中…"
        scope.launch {
            try {
                val uri = android.net.Uri.fromFile(BookingFiles.file(container.appCtx, images.last())).toString()
                val b64 = withContext(Dispatchers.IO) { encodeScaledBase64(container.appCtx, uri, 1600) } ?: error("读不出图片")
                val r = generateBooking(llm, b64, tripStart)
                fun day(s: String?) = s?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
                BookingKind.entries.firstOrNull { it.name == r.kind }?.let { kind = it }
                r.title?.takeIf { it.isNotBlank() }?.let { title = it }
                day(r.date)?.let { date = it }
                day(r.endDate)?.let { endDate = it }
                parseClock(r.time)?.let { time = clock(it) }
                r.code?.takeIf { it.isNotBlank() }?.let { code = it }
                r.note?.takeIf { it.isNotBlank() }?.let { note = it }
                status = "已填好，请对照截图核对一遍"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "没识别出来：${e.message?.take(80) ?: "网络异常"}"
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        title = { Text(if (isNew) "添加订单" else "修改订单") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picker.launch("image/*") }, enabled = !busy) { Text("加截图") }
                    if (images.isNotEmpty()) OutlinedButton(onClick = { recognize() }, enabled = !busy) { Text("AI 帮我填") }
                }
                if (images.isNotEmpty()) {
                    BookingImages(images, onOpen = { viewing = it })
                    Text("「AI 帮我填」会把最后一张截图发给你配置的 AI 服务商。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BookingKind.entries.forEach { k -> FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) }) }
                }
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (hotel) "酒店名" else if (kind == BookingKind.Transport) "车次 / 航班和起终点" else "名称") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picking = "start" }) { Text(date.ifEmpty { if (hotel) "入住日期" else "选日期" }) }
                    if (hotel) OutlinedButton(onClick = { picking = "end" }) { Text(endDate.ifEmpty { "退房日期" }) }
                }
                if (!datesOk) Text("退房不能早于入住", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (!hotel) OutlinedTextField(time, { time = it }, Modifier.fillMaxWidth(), singleLine = true, isError = !timeOk, label = { Text("时间，如 09:30") })
                OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("订单号 / 取票号") })
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), maxLines = 4, label = { Text("备注（座位、房型、检票口…）") })
                if (!isNew) TextButton(onClick = { confirmDelete = true }, enabled = !busy) { Text("删除这张订单", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank() && timeOk && datesOk && !busy,
                onClick = {
                    val saved = b.copy(
                        kind = kind, title = title.trim(), date = date, endDate = if (hotel) endDate else "",
                        startMinutes = if (hotel) null else parseClock(time), code = code.trim(), note = note.trim(), images = images,
                    )
                    container.appScope.launch { container.repo.saveBookings(listOf(saved)) }
                    onDismiss()
                },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = { cancel() }, enabled = !busy) { Text("取消") } },
    )

    picking?.let { which ->
        StartDateDialog(
            (if (which == "end") endDate.ifEmpty { date } else date).ifEmpty { tripStart },
            onPick = { if (which == "end") endDate = it.toString() else date = it.toString(); picking = null },
            onDismiss = { picking = null },
        )
    }
    viewing?.let { BookingViewer(it, onDismiss = { viewing = null }) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除「${b.title}」？") },
            text = { Text("保存在 App 里的截图会一起删掉，相册里的原图不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    container.appScope.launch { container.repo.deleteBooking(b.id) }
                    drop((images + b.images).distinct())
                    onDismiss()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

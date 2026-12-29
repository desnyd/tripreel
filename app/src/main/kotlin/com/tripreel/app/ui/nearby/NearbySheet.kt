@file:OptIn(ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.nearby

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.location.Locator
import com.tripreel.app.ui.editor.openNavigation
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import kotlinx.coroutines.CancellationException

/**
 * 附近：以我的位置或当天某一站为中心找吃的、厕所、停车场等，选中直接加进行程。
 * [around] 为空时从我的位置开始找。[onAdd] 的 near 为空表示在我的位置附近找到的。
 */
@Composable
fun NearbySheet(
    dayStops: List<Stop>,
    around: Stop?,
    container: AppContainer,
    onAdd: (poi: AmapPoi, near: Stop?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val places = remember(dayStops, around) { (listOfNotNull(around) + dayStops).distinctBy { it.id }.filter { it.coord != null } }
    var center by remember { mutableStateOf(around?.takeIf { it.coord != null }) } // null = 我的位置
    var kind by remember { mutableStateOf<NearbyKind?>(NearbyKind.Food) } // null = 按输入的词搜
    var input by remember { mutableStateOf("") }
    var keyword by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<AmapPoi>>(emptyList()) }
    var note by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var hasPermission by remember { mutableStateOf(Locator.granted(context)) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPermission = Locator.granted(context)
        attempt++
    }

    LaunchedEffect(center, kind, keyword, attempt) {
        hits = emptyList()
        note = null
        if (!container.amapConfigured()) { note = "查附近要用高德 Key，去「设置」里填好再来。"; return@LaunchedEffect }
        if (center == null && !hasPermission) {
            note = "允许定位后才能查你身边的；也可以选一个地点查它附近。"
            if (attempt == 0 && around == null) askPermission.launch(Locator.PERMISSIONS)
            return@LaunchedEffect
        }
        loading = true
        try {
            val at = center?.coord ?: Locator.current(context)
            if (at == null) {
                note = "没定到位。检查手机定位有没有打开，或选一个地点查它附近。"
            } else {
                hits = container.amap.searchNearby(at, keywords = keyword.takeIf { kind == null }, types = kind?.types, radiusM = kind?.radiusM ?: 5000)
                if (hits.isEmpty()) note = "附近没找到，换个分类或地点试试。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note = "没查到：${e.message?.take(80) ?: "网络异常"}"
        } finally {
            loading = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("附近有什么", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = center == null, onClick = { center = null; if (!hasPermission) askPermission.launch(Locator.PERMISSIONS) }, label = { Text("📍 我的位置") })
                places.forEach { s -> FilterChip(selected = center?.id == s.id, onClick = { center = s }, label = { Text(s.name, maxLines = 1) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NearbyKind.entries.forEach { k -> FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) }) }
            }
            fun search() { if (input.isNotBlank()) { keyword = input.trim(); kind = null } }
            OutlinedTextField(
                input, { input = it }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("或者直接搜，如 火锅、寄存行李") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                trailingIcon = { TextButton(onClick = { search() }) { Text("搜") } },
            )
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            note?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
                if (container.amapConfigured()) TextButton(onClick = { attempt++ }) { Text("再试一次") }
            }
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            items(hits) { p ->
                Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(p.distanceM?.let(::distanceText), p.rating?.let { "$it 分" }, p.avgPrice?.let { "人均 ${it.toInt()} 元" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    listOfNotNull(p.openTime?.let { "营业 $it" }, p.address).forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { onAdd(p, center) }) { Text("加进行程") }
                        TextButton(onClick = {
                            val mode = if ((p.distanceM ?: 0) <= 1500) TransportMode.Walk else TransportMode.Car
                            openNavigation(context, container.toGcj(p.location), p.name, mode)
                        }) { Text("导航") }
                        p.tel?.let { tel ->
                            TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$tel"))) } }) { Text("打电话") }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

package com.tripreel.app.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 回忆页：先挂照片，再成片；路线素材和结账放在后面。 */
@Composable
internal fun MemoriesTab(
    mediaCount: Int,
    onOpenMedia: () -> Unit,
    onOpenFilm: () -> Unit,
    onImportGpx: () -> Unit,
    onReplay: () -> Unit,
    onOpenExpense: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (mediaCount == 0) "从照片开始" else "已有 $mediaCount 个照片和视频", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (mediaCount == 0) "照片会按位置和时间自动挂到各站，然后一键成片。" else "可以直接成片，也可以继续添加和整理。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val (main, second) = if (mediaCount == 0) onOpenMedia to onOpenFilm else onOpenFilm to onOpenMedia
                Button(onClick = main, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(if (mediaCount == 0) "导入旅途照片" else "生成旅行影片")
                }
                OutlinedButton(onClick = second, modifier = Modifier.fillMaxWidth()) {
                    Text(if (mediaCount == 0) "先看看纯路线影片" else "整理照片")
                }
            }
        }
        MemoryItem("让影片走真实路线", "导入手表或其他 App 导出的 GPX 轨迹。", "导入 GPX", onImportGpx)
        MemoryItem("没有轨迹也行", "按行程里的站序和核对过的路线拼一条。", "用行程生成路线", onReplay)
        MemoryItem("结账", "看总花费，算清谁该转给谁。", "打开台账", onOpenExpense)
    }
}

@Composable
private fun MemoryItem(title: String, body: String, action: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onClick) { Text(action) }
        }
    }
}

package com.tripreel.app.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 离线准备到哪了。数字都是现查的，不是「点过按钮」就算好。 */
data class OfflineStatus(val guides: Int, val guidesTotal: Int, val routes: Int, val routesTotal: Int, val weatherDays: Int, val days: Int) {
    val ready: Boolean get() = guides == guidesTotal && routes == routesTotal
}

@Composable
internal fun OfflineDialog(vm: EditorViewModel, onDismiss: () -> Unit) {
    val s = vm.offline
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("没网也能用") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("出发前趁有网点一次，把整个行程的内容存进手机。")
                if (s != null) {
                    fun line(name: String, n: Int, total: Int) = (if (n == total) "✓ " else "○ ") + "$name $n / $total"
                    Text("✓ 每日安排、订单证件、打包清单")
                    Text(line("景点介绍和攻略", s.guides, s.guidesTotal))
                    Text(line("每段路线", s.routes, s.routesTotal))
                    Text(line("天气", s.weatherDays, s.days))
                }
                if (vm.offlineRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
                vm.offlineNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Text(
                    "没网时地图仍显示地点和路线，但背景街道图只有之前看过的地方才有；查附近、问 AI 也要联网。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.prepareOffline() }, enabled = s != null && !vm.offlineRunning) {
                Text(if (vm.offlineRunning) "正在存…" else if (s?.ready == true) "更新一遍" else "开始存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (vm.offlineRunning) "后台继续" else "关闭") } },
    )
}

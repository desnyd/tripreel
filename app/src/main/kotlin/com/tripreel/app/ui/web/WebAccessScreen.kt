@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.web

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.web.WebAccess

/** 在电脑上看行程：开关、网址、配对码、取消授权。 */
@Composable
fun WebAccessScreen(container: AppContainer, back: () -> Unit) {
    val ctx = LocalContext.current
    val state by WebAccess.state.collectAsState()
    val code by container.webAuth.code.collectAsState()
    val paired by container.webAuth.paired.collectAsState()

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("在电脑上看") },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (val s = state) {
                is WebAccess.State.On -> {
                    Panel("1. 在电脑浏览器里打开") {
                        SelectionContainer { Text(s.url, style = MaterialTheme.typography.headlineSmall) }
                        Hint("电脑和手机要连同一个 WiFi。")
                    }
                    Panel("2. 第一次用，输入配对码") {
                        Text(code.chunked(3).joinToString(" "), style = MaterialTheme.typography.displaySmall)
                        Hint("配对过的电脑不用再输。手机的 WiFi 地址变了，要重新配对一次。")
                    }
                }
                WebAccess.State.WaitingWifi -> Panel("正在等待 WiFi…") { Hint("请让手机连上和电脑同一个 WiFi。") }
                is WebAccess.State.Failed -> Panel("没有打开") { Hint(s.reason) }
                WebAccess.State.Off -> Panel("用电脑浏览器看行程") { Hint("数据仍然只在手机上，电脑直接从手机读取。可以看行程、排地点、改时间和交通方式。") }
            }
            if (state is WebAccess.State.On || state == WebAccess.State.WaitingWifi) {
                OutlinedButton(onClick = { WebAccess.stop(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("关闭") }
            } else {
                Button(
                    onClick = {
                        container.askNotificationPermission()
                        WebAccess.start(ctx)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("打开") }
            }
            Hint("30 分钟没人用会自动关。传输没有加密，请只在家里这样信得过的 WiFi 上用。")
            if (paired > 0) {
                Panel("已配对 $paired 次") {
                    TextButton(onClick = { container.webAuth.revokeAll() }) { Text("全部取消授权", color = MaterialTheme.colorScheme.error) }
                }
            }
            Panel("锁屏后电脑连不上？") {
                Hint("在系统的应用信息里找到「耗电管理」，打开「允许完全后台行为」。不同系统版本叫法可能略有不同。")
                TextButton(onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
                }) { Text("去设置") }
            }
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

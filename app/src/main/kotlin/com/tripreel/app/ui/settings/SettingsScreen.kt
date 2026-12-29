@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.core.ai.LlmConfig
import com.tripreel.core.ai.LlmKind
import com.tripreel.core.ai.createProvider
import com.tripreel.core.ai.listModels
import kotlinx.coroutines.launch

/**
 * 设置页（Q5 BYO Key）：高德 Web 服务 Key + 四家 LLM（Key/模型/BaseURL/视觉模型）。
 * Key 存 Keystore，其余存明文 prefs；功能级模型回落全局默认。
 */
@Composable
fun SettingsScreen(container: AppContainer, back: () -> Unit, onFootprint: () -> Unit, onYearFilm: (Int) -> Unit) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("设置") },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        )
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 48.dp)) {
            item { AppearanceCard() }
            item { AmapCard(container) }
            item { AmapJsCard(container) }
            item { GlobalProviderCard(container) }
            item { FeatureMappingCard(container) }
            items(LlmKind.entries.size) { i ->
                ProviderCard(container, LlmKind.entries[i])
            }
            item {
                Text(
                    "Key 只存本机（Android Keystore AES-GCM 加密），App 完全离线可用；请求直连各服务商。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { RemindersCard(container) }
            item { UsageCard(container) }
            item { BackupCard(container) }
            item { DiagnosticsCard(container) }
            item { FrozenFeaturesCard(container, onFootprint, onYearFilm) }
        }
    }
}

/** 外观（C9）：深色三档。影片/路书渲染自带色板，不受此开关影响。 */
@Composable
private fun AppearanceCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("外观", style = MaterialTheme.typography.titleMedium)
            Text(
                "深色模式只换 App 界面；成片影片与路书导出保持影院/纸感色板不变。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "跟随系统" to com.tripreel.app.ui.theme.ThemePrefs.MODE_SYSTEM,
                    "浅色" to com.tripreel.app.ui.theme.ThemePrefs.MODE_LIGHT,
                    "深色" to com.tripreel.app.ui.theme.ThemePrefs.MODE_DARK,
                ).forEach { (label, m) ->
                    androidx.compose.material3.FilterChip(
                        selected = com.tripreel.app.ui.theme.ThemePrefs.mode == m,
                        onClick = { com.tripreel.app.ui.theme.ThemePrefs.set(ctx, m) },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

/** 足迹和年度影片：不再加新功能，入口从首页收到这里。 */
@Composable
private fun FrozenFeaturesCard(container: AppContainer, onFootprint: () -> Unit, onYearFilm: (Int) -> Unit) {
    val trips by remember { container.repo.watchTrips() }.collectAsState(initial = emptyList())
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("足迹与年度影片", style = MaterialTheme.typography.titleMedium)
            Text("可以继续用，暂不增加新功能。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = onFootprint, label = { Text("足迹地图") })
                com.tripreel.app.film.YearFilmFactory.yearsOf(trips).forEach { y ->
                    AssistChip(onClick = { onYearFilm(y) }, label = { Text("$y 年度影片") })
                }
            }
        }
    }
}

/** 备份/恢复：从首页移入设置（工具动作不占首页视觉位）。 */
@Composable
private fun BackupCard(container: AppContainer) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var status by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val restoreLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                status = "正在恢复…"
                // P0-3：整文件读+JSON 解析挪 IO，不卡主线程
                val text = runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }
                }.getOrNull()
                if (text == null) {
                    status = "读不到所选文件"
                } else {
                    val r = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { container.backup.import(text) } }
                        .getOrElse {
                            status = "恢复失败：${it.message?.take(80)}"
                            return@launch
                        }
                    status = if (r.error != null) r.error
                    else "已恢复 ${r.imported} 个行程（照片引用仅原设备有效，换机请重新挂接；订单截图不在备份里，需重新添加）"
                }
            }
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("备份与恢复", style = MaterialTheme.typography.titleSmall)
            Text("全部行程导出为单个 JSON（不含照片文件，只含引用）；恢复时换 ID 追加，永不覆盖。", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.TextButton(onClick = {
                    scope.launch {
                        try {
                            shareBackup(ctx, container)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // 磁盘满 / FileProvider 失败：给可见提示，而不是闪退
                            status = "备份失败：${e.message?.take(80)}"
                        }
                    }
                }) { Text("备份全部行程") }
                androidx.compose.material3.TextButton(onClick = { restoreLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("恢复备份") }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

/** 备份文件含全部行程数据：导出前先清掉历史备份，别让旧的全量备份一直留在缓存目录里。 */
private suspend fun shareBackup(ctx: android.content.Context, container: AppContainer) {
    val io = kotlinx.coroutines.Dispatchers.IO
    // P0-3：全行程序列化+落盘挪 IO
    val json = kotlinx.coroutines.withContext(io) { container.backup.exportAll() }
    val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    val out = kotlinx.coroutines.withContext(io) {
        val dir = java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles { f -> f.name.startsWith("tripreel-backup-") }?.forEach { it.delete() }
        java.io.File(dir, "tripreel-backup-$stamp.json").also { it.writeText(json) }
    }
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", out)
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(android.content.Intent.EXTRA_STREAM, uri)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(android.content.Intent.createChooser(send, "备份文件保存到…").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** 行程提醒总开关：出发前天气穿衣 / 出发当天 / 行后成片 / 后台生成完成。只用本机数据，每条只发一次。 */
@Composable
private fun RemindersCard(container: AppContainer) {
    var enabled by remember { mutableStateOf(container.remindersEnabled()) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("行程提醒", style = MaterialTheme.typography.titleMedium)
                Text(
                    "出发前 3 天提醒看真实天气和穿衣、出发当天提醒带上路书、回来后提醒成片；后台生成完成也会通知。每个提醒只发一次。",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            androidx.compose.material3.Switch(checked = enabled, onCheckedChange = { enabled = it; container.setRemindersEnabled(it) })
        }
    }
}

/** 使用统计：只在本机计数（不上传、不含任何内容），告诉你自己或试用的人卡在哪一步。可关、可清零。 */
@Composable
private fun UsageCard(container: AppContainer) {
    var tick by remember { mutableStateOf(0) }
    var enabled by remember { mutableStateOf(container.funnel.enabled) }
    val counts = remember(tick, enabled) { container.funnel.counts() }
    val lines = remember(counts) { com.tripreel.app.analytics.FunnelReport.lines(counts) }
    val drop = remember(counts) { com.tripreel.app.analytics.FunnelReport.biggestDrop(counts) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("使用统计（仅本机）", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                androidx.compose.material3.Switch(checked = enabled, onCheckedChange = { enabled = it; container.funnel.enabled = it })
            }
            Text(
                "只在本机数数，不上传、不含任何行程内容。用来看自己或试用的人在哪一步停下了。",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            drop?.let { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            androidx.compose.material3.TextButton(onClick = { container.funnel.reset(); tick++ }) { Text("清零") }
        }
    }
}

/** 自用调试版：一键导出崩溃日志+环境信息，闪退/报错不用再截图。 */
@Composable
private fun DiagnosticsCard(container: AppContainer) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("调试", style = MaterialTheme.typography.titleSmall)
            Text("崩溃日志与运行环境汇总（不含任何 Key），出问题发给开发者。", style = MaterialTheme.typography.bodySmall)
            androidx.compose.material3.TextButton(onClick = {
                runCatching {
                    val dir = java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }
                    val f = java.io.File(dir, "tripreel-diag.txt")
                    f.writeText(com.tripreel.app.TripReelApp.diagnostics(ctx))
                    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(android.content.Intent.createChooser(send, "导出诊断信息").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text("导出诊断信息") }
        }
    }
}

@Composable
private fun AmapCard(container: AppContainer) {
    var key by remember { mutableStateOf(container.keyStore.get(AppContainer.KEY_AMAP) ?: "") }
    var saved by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
            Text("高德地图 Web 服务 Key", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = key, onValueChange = { key = it; saved = false },
                label = { Text("restapi.amap.com 申请的 Web服务 Key") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Button(onClick = { container.keyStore.set(AppContainer.KEY_AMAP, key.trim()); saved = true }) { Text("保存") }
                androidx.compose.material3.TextButton(enabled = !testing, onClick = {
                    testing = true; testMsg = null
                    container.keyStore.set(AppContainer.KEY_AMAP, key.trim())
                    scope.launch {
                        val t0 = System.currentTimeMillis()
                        testMsg = runCatching {
                            val hit = container.amap.searchPlace("西湖", "杭州", limit = 1).firstOrNull()
                                ?: error("搜索无结果（Key 可能不是「Web服务」类型）")
                            "✔ 通了（${System.currentTimeMillis() - t0}ms）：${hit.name}"
                        }.fold({ true to it }, { false to "✘ ${it.message?.take(140)}（${System.currentTimeMillis() - t0}ms）" })
                        testing = false
                    }
                }) { Text(if (testing) "测试中…" else "测试连接") }
                if (saved && testMsg == null) Text("已保存 ✓", color = MaterialTheme.colorScheme.primary)
            }
            testMsg?.let { (ok, msg) -> Text(msg, style = MaterialTheme.typography.bodySmall, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
            Text("可选。有 Key：POI 校验+路线实测+天气（地图版）。没有也能用：AI 起草文字版行程（估算里程）+ 地图底图/影片（不耗高德配额）。个人开发者免费额度足够日常。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 电脑网页上的地图要用另一种高德 Key，和上面那个不通用。 */
@Composable
private fun AmapJsCard(container: AppContainer) {
    var key by remember { mutableStateOf(container.keyStore.get(AppContainer.KEY_AMAP_JS) ?: "") }
    var code by remember { mutableStateOf(container.keyStore.get(AppContainer.KEY_AMAP_JS_CODE) ?: "") }
    var saved by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
            Text("电脑网页的地图 Key", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = key, onValueChange = { key = it; saved = false }, label = { Text("Web端(JS API) 的 Key") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = code, onValueChange = { code = it; saved = false }, label = { Text("安全密钥") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Button(onClick = {
                    listOf(AppContainer.KEY_AMAP_JS to key, AppContainer.KEY_AMAP_JS_CODE to code).forEach { (id, v) ->
                        if (v.isBlank()) container.keyStore.delete(id) else container.keyStore.set(id, v.trim())
                    }
                    saved = true
                }) { Text("保存") }
                if (saved) Text("已保存 ✓", color = MaterialTheme.colorScheme.primary)
            }
            Text(
                "可选，只有「在电脑上看」的地图用到。在 lbs.amap.com 控制台 → 应用管理 → 添加 Key，服务平台选「Web端(JS API)」。会发给配对过的电脑。",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GlobalProviderCard(container: AppContainer) {
    var selected by remember { mutableStateOf(container.selectedKind()) }
    Card {
        Column(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
            Text("默认 AI 服务商", style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LlmKind.entries.forEach { k ->
                    val hasKey = !container.apiKeyFor(k).isNullOrBlank()
                    AssistChip(
                        onClick = { container.setSelectedKind(k); selected = k },
                        label = { Text(k.label() + if (hasKey) " ✓" else "") },
                    )
                }
            }
            Text("当前：${selected.label()}。未配 Key 的服务商功能入口会引导回本页。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FeatureMappingCard(container: AppContainer) {
    Card {
        Column(Modifier.padding(14.dp), Arrangement.spacedBy(6.dp)) {
            Text("每个功能单独选模型（可选）", style = MaterialTheme.typography.titleMedium)
            AiFeature.entries.forEach { f ->
                FeatureKindRow(container, f)
            }
        }
    }
}

@Composable
private fun FeatureKindRow(container: AppContainer, f: AiFeature) {
    var expanded by remember { mutableStateOf(false) }
    val kind = container.kindFor(f)
    val perFeature = container.featureOverrideKind(f)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(f.label(), Modifier.weight(1f))
        AssistChip(onClick = { expanded = true }, label = { Text((perFeature ?: kind).label() + (if (perFeature == null) "（跟随默认）" else "")) })
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem(text = { Text("跟随默认") }, onClick = { container.setKindFor(f, null); expanded = false })
            LlmKind.entries.forEach { k ->
                DropdownMenuItem(text = { Text(k.label()) }, onClick = { container.setKindFor(f, k); expanded = false })
            }
        }
    }
}

@Composable
private fun ProviderCard(container: AppContainer, kind: LlmKind) {
    var key by remember { mutableStateOf(container.apiKeyFor(kind) ?: "") }
    var model by remember { mutableStateOf(container.modelFor(kind)) }
    var baseUrl by remember { mutableStateOf(container.baseUrlFor(kind) ?: "") }
    var vision by remember { mutableStateOf(container.visionModelFor(kind) ?: "") }
    var saved by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var listing by remember { mutableStateOf(false) }
    var listMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    Card(colors = CardDefaults.cardColors(containerColor = if (!key.isBlank()) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
            Text(kind.label(), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = key, onValueChange = { key = it; saved = false },
                label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = model, onValueChange = { model = it; saved = false },
                label = { Text("文本模型") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("默认 ${AppContainer.defaultModel(kind)}") },
                trailingIcon = if (models.isEmpty()) null else {
                    { ModelPicker(models) { model = it; saved = false } }
                },
            )
            androidx.compose.material3.TextButton(enabled = !listing, onClick = {
                // 同「测试连接」：按当前填写的内容拉，不要求先保存
                val useKey = key.trim().ifBlank { if (kind == LlmKind.OPENAI_COMPAT_CUSTOM) "not-needed" else "" }
                if (useKey.isEmpty()) { listMsg = false to "✘ 先填 API Key"; return@TextButton }
                listing = true; listMsg = null
                scope.launch {
                    try {
                        models = listModels(LlmConfig(kind, useKey, model, baseUrl.trim()))
                        listMsg = true to "✔ 拿到 ${models.size} 个模型，点输入框右侧 ▾ 选择"
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        models = emptyList()
                        listMsg = false to "✘ ${e.message?.take(180)}"
                    } finally {
                        listing = false
                    }
                }
            }) { Text(if (listing) "获取中…" else "获取可用模型") }
            listMsg?.let { (ok, msg) ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            if (kind == LlmKind.OPENAI_COMPAT_CUSTOM) {
                OutlinedTextField(
                    value = baseUrl, onValueChange = { baseUrl = it; saved = false },
                    label = { Text("Base URL") },
                    supportingText = { Text("如 https://dashscope.aliyuncs.com/compatible-mode/v1") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(
                value = vision, onValueChange = { vision = it; saved = false },
                label = { Text("视觉模型（可选，照片配文/截图抄作业用）") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                trailingIcon = if (models.isEmpty()) null else {
                    { ModelPicker(models) { vision = it; saved = false } }
                },
            )
            androidx.compose.material3.Button(onClick = {
                container.setApiKey(kind, key.trim())
                container.setModelFor(kind, model.ifBlank { AppContainer.defaultModel(kind) })
                container.setBaseUrlFor(kind, baseUrl)
                container.setVisionModelFor(kind, vision)
                saved = true
            }) { Text("保存") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(enabled = !testing, onClick = {
                    // 按「当前填写的内容」测，未保存也准
                    val useKey = key.trim().ifBlank { if (kind == LlmKind.OPENAI_COMPAT_CUSTOM) "not-needed" else "" }
                    if (useKey.isEmpty()) { testMsg = false to "✘ 先填 API Key"; return@TextButton }
                    testing = true; testMsg = null
                    scope.launch {
                        val t0 = System.currentTimeMillis()
                        testMsg = runCatching {
                            val llm = createProvider(
                                LlmConfig(
                                    kind = kind,
                                    apiKey = useKey,
                                    model = model.ifBlank { AppContainer.defaultModel(kind) },
                                    baseUrl = baseUrl.trim().takeIf { it.isNotBlank() },
                                    visionModel = vision.trim().takeIf { it.isNotBlank() },
                                ),
                            )
                            val reply = llm.completeJson(
                                system = "测试连通性。只输出 {\"ok\":true}，不要其他字符。",
                                user = "ping",
                                // 网关强制结构化输出时小预算会被截成 finish_reason=length；思考型也要预算
                                maxTokens = 1024,
                            )
                            "✔ 通了（${System.currentTimeMillis() - t0}ms）：${reply.take(60)}"
                        }.fold({ true to it }, { false to "✘ ${it.message?.take(180)}（${System.currentTimeMillis() - t0}ms）" })
                        testing = false
                    }
                }) { Text(if (testing) "测试中…" else "测试连接") }
                if (saved && testMsg == null) Text("已保存 ✓", color = MaterialTheme.colorScheme.primary)
            }
            testMsg?.let { (ok, msg) ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ModelPicker(models: List<String>, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.TextButton(onClick = { expanded = true }) { Text("▾") }
        DropdownMenu(expanded, { expanded = false }) {
            models.forEach { m ->
                DropdownMenuItem(text = { Text(m) }, onClick = { onPick(m); expanded = false })
            }
        }
    }
}

private fun LlmKind.label(): String = when (this) {
    LlmKind.DEEPSEEK -> "DeepSeek"
    LlmKind.OPENAI -> "OpenAI"
    LlmKind.ANTHROPIC -> "Claude"
    LlmKind.OPENAI_COMPAT_CUSTOM -> "自定义兼容"
}

private fun AiFeature.label(): String = when (this) {
    AiFeature.DRAFT -> "行程起草"
    AiFeature.COPY -> "抄作业提取"
    AiFeature.PACKING -> "打包清单"
    AiFeature.CAPTION -> "照片配文"
    AiFeature.RECEIPT -> "小票与订单识别"
    AiFeature.GUIDE -> "景点介绍与攻略"
}

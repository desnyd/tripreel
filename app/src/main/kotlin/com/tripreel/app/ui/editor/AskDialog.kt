package com.tripreel.app.ui.editor

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tripreel.app.location.Locator

private val EXAMPLES = listOf("附近有什么好吃的？", "下雨了改去哪？", "有点累，下午轻松点", "现在去下一站来得及吗？")

/** 随身问：答问题，也能改行程（改动要用户点「应用修改」才生效）。 */
@Composable
internal fun AskDialog(vm: EditorViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf("") }
    val scroll = rememberScrollState()
    LaunchedEffect(vm.chat.size, vm.proposal, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.askWithLocation = Locator.granted(context)
    }
    var voiceNote by rememberSaveable { mutableStateOf<String?>(null) }
    // 借系统的语音识别界面，不需要录音权限；说完直接发送
    val speak = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (!said.isNullOrEmpty()) {
            if (vm.revising) input = said else vm.revise(said)
        }
    }
    fun listen() {
        voiceNote = null
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
        try {
            speak.launch(intent)
        } catch (e: ActivityNotFoundException) {
            voiceNote = "这台手机没有系统语音识别，请点输入框，用键盘上的麦克风说话。"
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("问 AI") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (vm.chat.isEmpty()) {
                        Text("它知道你的行程、天气和现在几点。可以问路上的事，也可以让它直接改行程。", style = MaterialTheme.typography.bodySmall)
                        EXAMPLES.forEach { q -> SuggestionChip(onClick = { vm.revise(q) }, label = { Text(q) }) }
                    }
                    vm.chat.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (vm.revising) Text("思考中…", style = MaterialTheme.typography.bodySmall)
                    vm.proposal?.let { p ->
                        p.summary.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { vm.applyRevision() }) { Text("应用修改") }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = { listen() }, label = { Text("🎤 说话") })
                    FilterChip(
                        selected = vm.askWithLocation,
                        onClick = {
                            if (vm.askWithLocation) vm.askWithLocation = false
                            else if (Locator.granted(context)) vm.askWithLocation = true
                            else askPermission.launch(Locator.PERMISSIONS)
                        },
                        label = { Text(if (vm.askWithLocation) "📍 参考我的位置：开" else "📍 参考我的位置：关") },
                    )
                }
                voiceNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), placeholder = { Text("想问什么，或想怎么改？") }, maxLines = 3)
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.revise(input.trim()); input = "" }, enabled = input.isNotBlank() && !vm.revising) { Text("发送") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

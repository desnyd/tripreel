package com.tripreel.app.ui.trips

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.film.FilmExports
import com.tripreel.app.jobs.DraftJobs
import com.tripreel.core.domain.guide.SeasonalIdeas
import kotlinx.coroutines.delay
import java.time.LocalDate

/**
 * 后台生成任务卡：生成中（阶段 + 计时 + 可取消）/ 完成（一键打开）/ 失败（人话原因 + 下一步按钮）。
 * 任务挂在应用级 [DraftJobs] 上：离开新建页、切走再回来它都在。
 */
@Composable
internal fun DraftJobCard(
    container: AppContainer,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onManual: () -> Unit,
) {
    val state by container.draftJobs.state.collectAsState()
    val job = state ?: return
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val running = job is DraftJobs.State.Running
    LaunchedEffect(running) {
        while (running) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    Spacer(Modifier.height(10.dp))
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (job is DraftJobs.State.Failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (job) {
                is DraftJobs.State.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text("正在生成：${job.title}", style = MaterialTheme.typography.titleSmall)
                        Text("${job.stage}（已 ${((now - job.startedAtMs) / 1000).coerceAtLeast(0)}s）", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { container.draftJobs.cancel() }) { Text("取消") }
                }
                is DraftJobs.State.Done -> {
                    Text("✅ 已生成：${job.title}", style = MaterialTheme.typography.titleSmall)
                    Text(job.note, style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { container.draftJobs.dismiss(); onOpen(job.tripId) }) { Text("打开行程", fontWeight = FontWeight.SemiBold) }
                        TextButton(onClick = { container.draftJobs.dismiss() }) { Text("稍后") }
                    }
                }
                is DraftJobs.State.Failed -> {
                    Text("生成失败：${job.error.title}", style = MaterialTheme.typography.titleSmall)
                    Text(job.error.hint, style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { container.draftJobs.dismiss(); container.draftJobs.start(job.brief) }) { Text("重试", fontWeight = FontWeight.SemiBold) }
                        if (job.error.offerSettings) TextButton(onClick = onSettings) { Text("去设置") }
                        if (job.error.offerManual) TextButton(onClick = { container.draftJobs.dismiss(); onManual() }) { Text("手动编排") }
                        TextButton(onClick = { container.draftJobs.dismiss() }) { Text("关闭") }
                    }
                }
            }
        }
    }
}

/** 影片在后台导出时，首页看得到进度和结果。年度影片（key 不是行程）只显示状态。 */
@Composable
internal fun FilmExportCard(container: AppContainer, onOpenFilm: (String) -> Unit) {
    val state by container.filmExports.state.collectAsState()
    val s = state ?: return
    val open: (() -> Unit)? = if (s.key.startsWith("year-")) null else ({ onOpenFilm(s.key) })
    Spacer(Modifier.height(10.dp))
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (s is FilmExports.State.Failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (s) {
                    is FilmExports.State.Running -> "正在导出影片 ${(s.progress * 100).toInt()}%"
                    is FilmExports.State.Done -> if (s.inGallery) "影片已存入相册" else "影片已导出，还没存进相册"
                    is FilmExports.State.Failed -> "影片没导出来：${s.message}"
                },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            open?.let { TextButton(onClick = it) { Text("查看") } }
            if (s is FilmExports.State.Running) TextButton(onClick = { container.filmExports.cancel() }) { Text("取消") }
            else TextButton(onClick = { container.filmExports.dismiss() }) { Text("关闭") }
        }
    }
}

/**
 * 「当季去哪儿」：每月 3 句可直接用的需求。用户不必想「写什么」，点一下就带着这句话进规划。
 */
@Composable
internal fun SeasonalIdeasRow(onPick: (sentence: String) -> Unit) {
    val ideas = remember { SeasonalIdeas.forMonth(LocalDate.now().monthValue) }
    Spacer(Modifier.height(10.dp))
    Text("当季去哪儿 · 点一下直接开始", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ideas.forEach { idea ->
            AssistChip(onClick = { onPick(idea.sentence) }, label = { Text(idea.label) })
        }
    }
}

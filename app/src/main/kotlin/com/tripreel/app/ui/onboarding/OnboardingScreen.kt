package com.tripreel.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tripreel.app.ui.theme.TripReel
import kotlinx.coroutines.launch

private data class IntroPage(val emoji: String, val title: String, val body: String)

private val pages = listOf(
    IntroPage(
        "🗺️", "行前：行程你说了算",
        "AI 起草只是初稿——逐站可编辑、高德实测每段里程、行程体检挑硬伤（长途预警/海拔阶梯/节假日核验），" +
            "小红书攻略截图也能一键变行程。",
    ),
    IntroPage(
        "🎬", "行后：一键出旅行影片",
        "按行程日期自动从相册挑代表照，地图镜头沿真实路线推进，载具、字幕、配乐自动合成——" +
            "导出干净的 1080p 竖屏影片，直接发朋友圈。",
    ),
    IntroPage(
        "🔒", "本地优先：钥匙自己拿",
        "无账号、无后端，行程与照片全在你手机里。AI 用你自己的 Key：DeepSeek / OpenAI / Claude，" +
            "或局域网里的本地模型都可以。还没有 Key？先看示例、手动排行程都不需要。",
    ),
)

/**
 * 首启向导：三页讲清两大卖点（行前可定制 / 行后成片）+ 隐私承诺。
 * 最后一页的主按钮不是「开始」而是「先看个示例旅程」——用户还没配 Key 之前就能摸到成品。
 * @param finish trySample=true 表示带用户直接进示例旅程
 */
@Composable
fun OnboardingScreen(finish: (trySample: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(pageCount = { pages.size })
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { i ->
            val p = pages[i]
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(120.dp)
                        .background(Brush.linearGradient(TripReel.HeroGradient), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Text(p.emoji, fontSize = 52.sp) }
                Spacer(Modifier.height(28.dp))
                Text(
                    p.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    p.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            pages.indices.forEach { i ->
                val active = pager.currentPage == i
                Text(
                    "●",
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { finish(false) }) { Text(if (pager.currentPage == pages.size - 1) "直接开始" else "跳过") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pager.currentPage > 0) {
                    TextButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) {
                        Text("上一步")
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Button(
                    onClick = {
                        if (pager.currentPage < pages.size - 1) {
                            scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                        } else {
                            finish(true)
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = androidx.compose.ui.graphics.Color(0xFFE4572E),
                        contentColor = androidx.compose.ui.graphics.Color.White,
                    ),
                ) {
                    Text(
                        if (pager.currentPage < pages.size - 1) "下一步" else "先看个示例旅程",
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

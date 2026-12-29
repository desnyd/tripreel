@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.footprint

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.theme.TripReel
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.footprint.Footprint
import com.tripreel.core.domain.footprint.FootprintStat
import com.tripreel.core.domain.footprint.PinCoord
import com.tripreel.feature.map.StopMarker
import com.tripreel.feature.map.TripMapView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 足迹屏：自有行程库 → 点亮城市（本地优先，无打卡无云）。
 * 城市坐标 = 高德地理编码解析一次缓存 city_pins；地图复用 TripMapView（高德栅格）。
 */
@Composable
fun FootprintScreen(container: AppContainer, back: () -> Unit) {
    // remember：watchXxx() 每次调用都是新 Flow，不包就会每次重组重订阅
    val trips by remember { container.repo.watchTrips() }.collectAsState(initial = emptyList())
    val pins by remember { container.repo.watchPins() }.collectAsState(initial = emptyList())
    var aggs by remember { mutableStateOf<List<TripAggregate>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(trips) {
        aggs = trips.filter { it.id != com.tripreel.app.data.SampleTrip.ID }.mapNotNull { runCatching { container.repo.loadAggregate(it.id) }.getOrNull() }
    }

    val stat: FootprintStat = remember(aggs, pins) {
        val pinMap = pins.associate { Footprint.normalizeCity(it.name) to PinCoord(Footprint.normalizeCity(it.name), it.province, it.lat, it.lng) }
        val perTrip = aggs.map { a ->
            val fallback = a.trip.destination?.takeIf { it.isNotBlank() }
            a.days.map { d -> (d.city?.takeIf { it.isNotBlank() } ?: fallback ?: "") to d.date }
                .ifEmpty { listOf((fallback ?: "") to a.trip.startDate) }
        }
        Footprint.aggregate(perTrip, pinMap)
    }

    val shareLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("足迹", style = MaterialTheme.typography.titleLarge) },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        )
    }) { pad ->
        LazyColumn(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(2.dp)) }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                "${stat.cities.size}",
                                style = MaterialTheme.typography.displaySmall,
                                fontWeight = FontWeight.Black,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(" 城 · ", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                "${stat.provinces.size}",
                                style = MaterialTheme.typography.displaySmall,
                                fontWeight = FontWeight.Black,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(" 省", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                        }
                        Spacer(Modifier.height(4.dp))
                        val range = listOfNotNull(stat.firstDate, stat.lastDate).let {
                            if (it.size == 2 && it[0] != it[1]) "${it[0]} → ${it[1]}" else it.firstOrNull() ?: ""
                        }
                        Text(
                            buildString {
                                append("${stat.tripCount} 段行程")
                                if (range.isNotEmpty()) append(" · $range")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (stat.cities.isNotEmpty()) {
                item {
                    TripMapView(
                        markers = stat.cities.mapIndexed { i, c -> StopMarker(i + 1, c.name, com.tripreel.core.model.LatLng(c.lat, c.lng)) },
                        routes = emptyList(),
                        toGcj = container.toGcj,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp)
                            .clip(RoundedCornerShape(18.dp)),
                    )
                }
            } else if (aggs.isEmpty()) {
                item {
                    Text(
                        "还没有行程——先创建一段行程，去过的城市会自动点亮在这里。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (stat.unresolved.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        ),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("待点亮：${stat.unresolved.joinToString("、")}", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(8.dp))
                            if (container.amapConfigured()) {
                                OutlinedButton(onClick = {
                                    if (busy != null) return@OutlinedButton
                                    scope.launch {
                                        busy = "正在解析城市坐标…"
                                        val n = runCatching { withContext(Dispatchers.IO) { container.footprint.resolveMissing(aggs) } }.getOrDefault(0)
                                        busy = null
                                        msg = if (n > 0) "已点亮 $n 个城市" else "解析失败：检查高德 Key 或稍后重试"
                                    }
                                }, enabled = aggs.isNotEmpty()) { Text("用高德点亮它们") }
                            } else {
                                Text(
                                    "未配高德 Key：在设置页填入后即可点亮这些城市。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            for (province in stat.provinces) {
                item(key = "p-$province") {
                    Column {
                        Text(
                            province,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stat.cities.filter { it.province == province }.joinToString("　") { "${it.name}（${it.tripCount}）" },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
            msg?.let { m ->
                item { Text(m, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
            if (busy != null) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(" ${busy}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
            if (stat.cities.isNotEmpty()) {
                item {
                    Button(
                        onClick = {
                            if (busy != null) return@Button
                            scope.launch {
                                busy = "正在生成足迹卡…"
                                val out = runCatching {
                                    withContext(Dispatchers.IO) {
                                        val bmp = renderFootprintCard(stat)
                                        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                                        val f = File(dir, "footprint-${System.currentTimeMillis()}.png")
                                        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                        f
                                    }
                                }.getOrNull()
                                busy = null
                                if (out == null) {
                                    msg = "足迹卡生成失败"
                                    return@launch
                                }
                                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { shareLauncher.launch(Intent.createChooser(send, "分享足迹卡")) }
                                    .onFailure { msg = "分享失败：${it.message}" }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("导出足迹卡") }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

/** 纸感分享卡（1080×1440）：影片与路书之外，纸感保留的第三处——分享图属于「作品」不属于 App 界面。 */
private fun renderFootprintCard(stat: FootprintStat): Bitmap {
    val w = 1080
    val h = 1440
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val ink = Color.parseColor("#26211A")
    val soft = Color.parseColor("#6E6A64")
    val accent = Color.parseColor("#E4572E")
    c.drawColor(Color.parseColor("#F6F1E4"))

    var y = 170f
    val title = Paint().apply { isAntiAlias = true; color = ink; textSize = 68f; typeface = Typeface.create("sans-serif", Typeface.BOLD) }
    c.drawText("我的旅行足迹", 90f, y, title)
    y += 64f
    val sub = Paint().apply { isAntiAlias = true; color = soft; textSize = 34f }
    val range = listOfNotNull(stat.firstDate, stat.lastDate).let {
        if (it.size == 2 && it[0] != it[1]) "${it[0]} → ${it[1]}" else it.firstOrNull() ?: ""
    }
    c.drawText("${stat.tripCount} 段行程" + if (range.isNotEmpty()) " · $range" else "", 90f, y, sub)

    y += 150f
    val big = Paint().apply { isAntiAlias = true; color = accent; textSize = 120f; typeface = Typeface.create("sans-serif-black", Typeface.BOLD) }
    val unit = Paint().apply { isAntiAlias = true; color = ink; textSize = 46f }
    val nCity = stat.cities.size.toString()
    val nProv = stat.provinces.size.toString()
    c.drawText(nCity, 90f, y, big)
    var x = 90f + big.measureText(nCity) + 14f
    c.drawText("城", x, y, unit)
    x += unit.measureText("城") + 56f
    c.drawText(nProv, x, y, big)
    x += big.measureText(nProv) + 14f
    c.drawText("省", x, y, unit)
    y += 70f
    val divider = Paint().apply { color = Color.parseColor("#D9D5CD"); strokeWidth = 2f }
    c.drawLine(90f, y, (w - 90).toFloat(), y, divider)
    y += 96f

    val provPaint = Paint().apply { isAntiAlias = true; color = ink; textSize = 40f; typeface = Typeface.create("sans-serif", Typeface.BOLD) }
    val cityPaint = Paint().apply { isAntiAlias = true; color = soft; textSize = 36f }
    val maxRight = (w - 90).toFloat()
    for (p in stat.provinces) {
        if (y > h - 260) {
            c.drawText("……", 90f, y, cityPaint)
            break
        }
        c.drawText(p, 90f, y, provPaint)
        y += 58f
        val names = stat.cities.filter { it.province == p }.map { it.name }
        var line = StringBuilder()
        for (nm in names) {
            val candidate = if (line.isEmpty()) nm else "$line　$nm"
            if (cityPaint.measureText(candidate) > maxRight - 90f) {
                c.drawText(line.toString(), 90f, y, cityPaint)
                y += 52f
                line = StringBuilder(nm)
                if (y > h - 260) break
            } else {
                line = StringBuilder(candidate)
            }
        }
        if (line.isNotEmpty() && y <= h - 200) {
            c.drawText(line.toString(), 90f, y, cityPaint)
            y += 96f
        }
    }

    val footer = Paint().apply { isAntiAlias = true; color = soft; textSize = 30f }
    c.drawText("tripreel · 每一段旅程都算数", 90f, (h - 90).toFloat(), footer)
    return bmp
}

package com.tripreel.app.ui.editor

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tripreel.app.tracker.TrackRecorder
import com.tripreel.app.ui.booking.BookingCard
import com.tripreel.core.data.repo.Booking
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.domain.export.AmapLink
import com.tripreel.core.domain.guide.OnTrip
import com.tripreel.core.domain.weather.ClothingAdvice
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.delay

/** 途中页：站在路边单手能用——今天、下一站、导航、记账、录轨迹。 */
@Composable
internal fun OnTripTab(
    a: TripAggregate,
    toGcj: (LatLng) -> LatLng,
    rec: TrackRecorder.RecState,
    leftoverTrack: Boolean,
    bookings: List<Booking>,
    onToggleRecord: () -> Unit,
    onReviewTrack: () -> Unit,
    onQuickExpense: () -> Unit,
    onOpenPacking: () -> Unit,
    onOpenStop: (Stop) -> Unit,
    onNearby: () -> Unit,
    onAsk: () -> Unit,
    onOpenBookings: () -> Unit,
) {
    val context = LocalContext.current
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = LocalDateTime.now()
        }
    }
    val today = OnTrip.today(a.trip, a.days, now.toLocalDate())
    val day = today ?: a.days.minByOrNull { it.index }
    val stops = a.stops.filter { it.dayId == day?.id }.sortedBy { it.order }
    val next = if (today != null) OnTrip.next(stops, now.hour * 60 + now.minute) else stops.firstOrNull()
    val dayBookings = day?.date?.let { d -> bookings.filter { it.isFor(d) } }.orEmpty()
    val legTo = a.legs.associateBy { it.toStopId }
    fun modeTo(s: Stop) = legTo[s.id]?.mode ?: a.trip.transportMode
    fun navigate(s: Stop) { s.coord?.let { openNavigation(context, toGcj(it), s.name, modeTo(s)) } }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
    ) {
        if (day == null) return@LazyColumn
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    (if (today != null) "今天 · " else "") + "Day ${day.index}" + (day.city?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (today == null) {
                    Text(notTodayNote(a, now.toLocalDate()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                day.weather?.let { w ->
                    val temp = listOfNotNull(w.lowC, w.highC).joinToString("~").let { if (it.isEmpty()) "" else " $it℃" }
                    Text(w.text + temp + if (w.isClimateReference) "（气候参考）" else "", style = MaterialTheme.typography.bodyMedium)
                    ClothingAdvice.forDay(w)?.let { Text("👕 ${it.outfit}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (next == null) {
                        Text(if (stops.isEmpty()) "这天还没有安排" else "今天的安排都走完了", style = MaterialTheme.typography.titleMedium)
                    } else {
                        Text(if (today != null) "下一站" else "第一站", style = MaterialTheme.typography.labelMedium)
                        Text(next.name, style = MaterialTheme.typography.headlineSmall)
                        Text(
                            listOfNotNull(next.startMinutes?.let { "计划 ${clock(it)} 到" }, modeTo(next).label, next.openTime?.let { "营业 $it" }).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (next.suspect) Text("位置可能不对：高德找到的是「${next.matchedName}」", style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { navigate(next) }, enabled = next.coord != null, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                            Text(if (next.coord != null) "导航过去" else "还没定位，去「行前」补上", style = MaterialTheme.typography.titleMedium)
                        }
                        OutlinedButton(onClick = { onOpenStop(next) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("看介绍和攻略") }
                    }
                }
            }
        }
        items(dayBookings, key = { it.id }) { BookingCard(it, day = day.date) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onNearby, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("附近") }
                OutlinedButton(onClick = onAsk, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("问 AI") }
                OutlinedButton(onClick = onOpenBookings, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("订单") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onQuickExpense, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("记一笔") }
                OutlinedButton(onClick = onOpenPacking, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("打包清单") }
            }
        }
        item {
            val mine = rec.recording && rec.tripId == a.trip.id
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        when {
                            mine -> "正在录轨迹 · ${rec.points} 个点 · ${"%.1f".format(rec.km)} km"
                            leftoverTrack -> "有一段录好的轨迹还没写入行程"
                            else -> "录下今天真实走过的路"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        if (leftoverTrack && !mine) "可以接着录，也可以现在写入" else "锁屏也会继续录；影片会沿这条真实路线播放",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onToggleRecord) { Text(if (mine) "停止并保存" else if (leftoverTrack) "接着录" else "开始录制") }
                        if (leftoverTrack && !mine) TextButton(onClick = onReviewTrack) { Text("写入行程") }
                    }
                }
            }
        }
        items(stops, key = { it.id }) { s ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { onOpenStop(s) }.heightIn(min = 48.dp), Arrangement.Center) {
                    Text(
                        listOfNotNull(s.startMinutes?.let { clock(it) }, s.name).joinToString("  "),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (s.id == next?.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    s.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                if (s.coord != null) TextButton(onClick = { navigate(s) }) { Text("导航") }
            }
        }
    }
}

private fun notTodayNote(a: TripAggregate, today: LocalDate): String {
    val start = a.trip.startDate ?: return "还没设出发日期。设好后，这里每天自动翻到当天。"
    return if (today.toString() < start) "$start 出发。到时这里每天自动翻到当天，先看看第一天。" else "行程已经结束，去「回忆」整理照片吧。"
}

/** 优先拉起高德 App，没装就开网页版。[to] 已是 GCJ-02。 */
internal fun openNavigation(context: Context, to: LatLng, name: String, mode: TransportMode) {
    fun open(uri: String, pkg: String?) =
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    try {
        open(AmapLink.route(to, name, mode), "com.autonavi.minimap")
    } catch (_: ActivityNotFoundException) {
        try {
            open(AmapLink.web(to, name, mode), null)
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(context, "没有能打开导航的应用", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

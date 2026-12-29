@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.mapview

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.place.PlaceSheet
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.feature.map.StopMarker
import com.tripreel.feature.map.TripMapView

/** 每天一个颜色，超过 7 天循环。都压得住白字。 */
private val DAY_COLORS = listOf("#C2410C", "#0E7C66", "#1D5FBF", "#8A3FA8", "#A15C00", "#B0234F", "#3F6B1F")

private fun dayColor(index: Int): String = DAY_COLORS[(index - 1).mod(DAY_COLORS.size)]

/** 行程地图：按天筛选，点地点看介绍和攻略。改顺序在文字版里做。 */
@Composable
fun MapScreen(tripId: String, container: AppContainer, back: () -> Unit) {
    val agg by remember(tripId) { container.repo.watchAggregate(tripId) }.collectAsState(initial = null)
    var dayId by rememberSaveable { mutableStateOf<String?>(null) } // null = 全程
    var openStopId by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(agg?.trip?.name?.let { "$it · 地图" } ?: "地图", maxLines = 1) },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        )
    }) { pad ->
        val a = agg
        if (a == null) {
            Column(Modifier.padding(pad).fillMaxSize()) { Text("加载中…", style = MaterialTheme.typography.bodyMedium) }
            return@Scaffold
        }
        val days = a.days.sortedBy { it.index }.filter { dayId == null || it.id == dayId }
        // 编号按天重新数，和文字版的顺序对得上；住宿不占编号，标「宿」
        val markers = days.flatMap { d ->
            var n = 0
            a.stops.filter { it.dayId == d.id }.sortedBy { it.order }.mapNotNull { s ->
                val hotel = s.type == StayType.Hotel
                if (!hotel) n++
                s.coord?.let { StopMarker(n, s.name, it, id = s.id, label = if (hotel) "宿" else "$n", color = dayColor(d.index)) }
            }
        }
        val dayIds = days.map { it.id }.toSet()
        val missing = a.stops.count { it.dayId in dayIds && it.coord == null }
        val stopById = a.stops.associateBy { it.id }
        val routes = a.legs.filter { stopById[it.toStopId]?.dayId in dayIds }.mapNotNull { leg ->
            val from = stopById[leg.fromStopId]?.coord
            val to = stopById[leg.toStopId]?.coord
            val g = (if (leg.actual?.source == RouteSource.Gps) leg.actual else leg.planned)
            when {
                g != null && g.points.size >= 2 -> g.points
                from != null && to != null -> listOf(from, to)
                else -> null
            }
        }
        Column(Modifier.padding(pad).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(selected = dayId == null, onClick = { dayId = null }, label = { Text("全程") })
                a.days.sortedBy { it.index }.forEach { d ->
                    FilterChip(
                        selected = dayId == d.id,
                        onClick = { dayId = d.id },
                        label = { Text("Day ${d.index}") },
                        leadingIcon = { Box(Modifier.size(10.dp).background(Color(android.graphics.Color.parseColor(dayColor(d.index))), CircleShape)) },
                    )
                }
            }
            Text(
                when {
                    markers.isEmpty() -> "这里还没有定位好的地点，回文字版点开地点搜索定位"
                    missing > 0 -> "点地点看介绍和攻略 · 还有 $missing 个地点没定位，没画出来"
                    else -> "点地点看介绍和攻略"
                },
                Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TripMapView(
                markers = markers,
                routes = routes,
                toGcj = container.toGcj,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                onMarkerClick = { openStopId = it.id },
            )
        }
        openStopId?.let { stopById[it] }?.let { s ->
            PlaceSheet(s, a, container, onEdit = null, onNearby = null, onDismiss = { openStopId = null })
        }
    }
}

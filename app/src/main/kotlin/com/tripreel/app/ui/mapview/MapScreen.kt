@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.tripreel.app.ui.mapview

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.tripreel.app.di.AppContainer
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.feature.map.StopMarker
import com.tripreel.feature.map.TripMapView

/**
 * 行程总览地图（Q7 双视图的地图侧，v1 只读展示；拖拽重排编辑在时间轴侧做）。
 */
@Composable
fun MapScreen(tripId: String, container: AppContainer, back: () -> Unit) {
    var agg by remember { mutableStateOf<TripAggregate?>(null) }
    LaunchedEffect(tripId) { agg = container.repo.loadAggregate(tripId) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(agg?.trip?.name?.let { "$it · 地图" } ?: "地图") },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
        )
    }) { pad ->
        val a = agg
        if (a == null) {
            Column(Modifier.padding(pad).fillMaxSize()) { Text("加载中…", style = MaterialTheme.typography.bodyMedium) }
            return@Scaffold
        }
        val dayIndex = a.days.associate { it.id to it.index }
        // 只画有坐标的点；编号按天序+日内 order，住宿不编号（是过夜点不是游览点）
        val numbered = a.stops
            .filter { it.coord != null && it.type != StayType.Hotel }
            .sortedWith(compareBy({ dayIndex[it.dayId] ?: 0 }, { it.order }))
        val markers = numbered.mapIndexed { i, s -> StopMarker(i + 1, s.name, s.coord!!) }
        val stopById = a.stops.associateBy { it.id }
        val routes = a.legs.mapNotNull { leg ->
            val from = stopById[leg.fromStopId]?.coord
            val to = stopById[leg.toStopId]?.coord
            val g = (if (leg.actual?.source == RouteSource.Gps) leg.actual else leg.planned)
            when {
                g != null && g.points.size >= 2 -> g.points
                from != null && to != null -> listOf(from, to)
                else -> null
            }
        }
        TripMapView(
            markers = markers,
            routes = routes,
            toGcj = container.toGcj,
            modifier = Modifier.padding(pad).fillMaxSize(),
        )
    }
}

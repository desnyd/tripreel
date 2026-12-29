package com.tripreel.app.ui.film

import kotlinx.coroutines.CancellationException
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.MediaRef
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tripreel.app.di.AppContainer
import com.tripreel.app.film.FilmEngine
import com.tripreel.app.film.FilmTimelineFactory
import com.tripreel.app.film.YearFilmFactory
import kotlinx.coroutines.flow.first

/**
 * 年度总结影片：把这一年所有行程合成一部回顾片（每段行程 = 一个 DAY 卡）。
 * 复用 FilmPreview + FilmEngine 整条管线——预览=导出，与单行程影片完全同源。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YearFilmScreen(year: Int, container: AppContainer, onBack: () -> Unit) {
    var source by remember { mutableStateOf<Pair<TripAggregate, List<MediaRef>>?>(null) }
    var tripCount by remember { mutableStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val options = remember { FilmOptions() }

    LaunchedEffect(year) {
        try {
            val trips = container.repo.watchTrips().first()
                .filter { it.id != com.tripreel.app.data.SampleTrip.ID && it.startDate?.take(4) == year.toString() }
                .sortedBy { it.startDate }
            tripCount = trips.size
            val inputs = trips.mapNotNull { t ->
                container.repo.loadAggregate(t.id)?.let { YearFilmFactory.Input(it, container.repo.mediaOnce(t.id)) }
            }
            source = YearFilmFactory.build(year, inputs)
            if (source == null) loadError = if (tripCount == 0) "$year 年还没有行程记录" else "$year 年的行程都没有已定位的地点，没法成片"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "加载失败"
        }
    }
    val prepared = remember(source, options.pace) {
        source?.let { (agg, media) -> runCatching { FilmTimelineFactory.prepare(agg, media, 1080, options.pace) }.getOrNull() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("$year 年度影片") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        },
    ) { pad ->
        val s = source
        if (s == null || prepared == null) {
            Text(
                loadError ?: if (s != null) "$year 年的行程都没有已定位的地点，没法成片" else "正在汇总这一年的行程…",
                modifier = Modifier.padding(pad).padding(24.dp),
            )
            return@Scaffold
        }
        FilmWorkbench(
            exportKey = "year-$year",
            trip = s.first.trip,
            prepared = prepared,
            options = options,
            container = container,
            note = "这一年共 $tripCount 段行程，每段浓缩成影片里的一天。",
            onTuning = null,
            modifier = Modifier.padding(pad),
        )
    }
}

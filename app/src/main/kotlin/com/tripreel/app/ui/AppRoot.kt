package com.tripreel.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.tripreel.app.analytics.FunnelEvent
import com.tripreel.app.data.SampleTrip
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.copy.CopyPasteScreen
import com.tripreel.app.ui.editor.EditorScreen
import com.tripreel.app.ui.expense.ExpenseScreen
import com.tripreel.app.ui.film.FilmStudioScreen
import com.tripreel.app.ui.film.YearFilmScreen
import com.tripreel.app.ui.footprint.FootprintScreen
import com.tripreel.app.ui.mapview.MapScreen
import com.tripreel.app.ui.media.MediaAssignScreen
import com.tripreel.app.ui.onboarding.OnboardingScreen
import com.tripreel.app.ui.settings.SettingsScreen
import com.tripreel.app.ui.trips.NewTripScreen
import com.tripreel.app.ui.trips.TripListScreen
import java.time.LocalDate

sealed interface Dest {
    data object Trips : Dest
    data object Settings : Dest
    /** prefill：首页「当季去哪儿」带来的一句话，进页面后自动分析。 */
    data class NewTrip(val prefill: String? = null) : Dest
    data object CopyPaste : Dest
    data object Footprint : Dest
    data class Editor(val tripId: String) : Dest
    data class Map(val tripId: String) : Dest
    data class Media(val tripId: String) : Dest
    data class Film(val tripId: String) : Dest
    data class YearFilm(val year: Int) : Dest
    data class Expense(val tripId: String) : Dest
}

/** 外部 App（小红书/微信/相册…）分享进来的内容，落地到抄作业页预填 */
data class SharedContent(val text: String?, val images: List<android.net.Uri>)

/** 点系统通知进来要直达的行程；film=true 直达影片工作室，否则行程编辑。 */
data class OpenTrip(val tripId: String, val film: Boolean)

/**
 * 手写回退栈导航（v1 不引 navigation 依赖；单 Activity，ADR-0001）。
 */
@Composable
fun AppRoot(
    container: AppContainer,
    share: SharedContent? = null,
    onShareConsumed: () -> Unit = {},
    openTrip: OpenTrip? = null,
    onOpenTripConsumed: () -> Unit = {},
) {
    var showIntro by remember { mutableStateOf(!container.onboardedDone()) }
    // 向导里选了「先看示例」：首页出来后再去建示例并跳进去（向导阶段还没有导航栈）
    var wantSample by remember { mutableStateOf(false) }
    // 分享进来优先于首启向导（用户意图明确，别拦路）
    if (showIntro && share == null) {
        OnboardingScreen(finish = { trySample ->
            container.markOnboarded()
            showIntro = false
            wantSample = trySample
        })
        return
    }
    val stack = remember { mutableStateListOf<Dest>(Dest.Trips) }
    fun push(d: Dest) { stack.add(d) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun replaceCurrent(d: Dest) { stack[stack.lastIndex] = d }

    // 首启「先看个示例旅程」：不用先配 Key，30 秒内让用户亲手摸到拖拽/天气/路书
    LaunchedEffect(wantSample) {
        if (!wantSample) return@LaunchedEffect
        wantSample = false
        if (container.repo.loadAggregate(SampleTrip.ID) == null) {
            container.repo.saveAggregate(SampleTrip.build(LocalDate.now()))
        }
        container.funnel.hit(FunnelEvent.SampleOpened)
        push(Dest.Editor(SampleTrip.ID))
    }

    // 点通知直达：清栈回首页再进目标，返回键不会落在旧页面上；行程已被删则忽略
    LaunchedEffect(openTrip) {
        val target = openTrip ?: return@LaunchedEffect
        onOpenTripConsumed()
        if (container.repo.trip(target.tripId) == null) return@LaunchedEffect
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        push(if (target.film) Dest.Film(target.tripId) else Dest.Editor(target.tripId))
    }

    // 分享落地：预填内容 + 跳到抄作业页（已在该页则只刷新预填）
    var copyInit by remember { mutableStateOf<SharedContent?>(null) }
    LaunchedEffect(share) {
        if (share != null) {
            copyInit = share
            onShareConsumed()
            if (stack.last() != Dest.CopyPaste) push(Dest.CopyPaste)
        }
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    when (val cur = stack.last()) {
        Dest.Trips -> TripListScreen(
            container = container,
            onOpen = { push(Dest.Editor(it)) },
            onNewTrip = { prefill -> push(Dest.NewTrip(prefill)) },
            onCopyPaste = { push(Dest.CopyPaste) },
            onFootprint = { push(Dest.Footprint) },
            onSettings = { push(Dest.Settings) },
            onOpenFilm = { push(Dest.Film(it)) },
            onYearFilm = { push(Dest.YearFilm(it)) },
        )
        Dest.Footprint -> FootprintScreen(container = container, back = { pop() })
        is Dest.NewTrip -> NewTripScreen(
            container = container,
            back = { pop() },
            onCreated = { tripId -> replaceCurrent(Dest.Editor(tripId)) },
            goSettings = { push(Dest.Settings) },
            prefill = cur.prefill,
        )
        Dest.CopyPaste -> CopyPasteScreen(
            container = container,
            back = { pop() },
            onCreated = { tripId -> replaceCurrent(Dest.Editor(tripId)) },
            goSettings = { push(Dest.Settings) },
            initialText = copyInit?.text,
            initialImages = copyInit?.images ?: emptyList(),
        )
        is Dest.Editor -> {
            LaunchedEffect(cur.tripId) { container.funnel.hit(FunnelEvent.EditorOpened) }
            EditorScreen(
                tripId = cur.tripId, container = container, back = { pop() },
                onOpenMap = { push(Dest.Map(cur.tripId)) },
                onOpenMedia = { push(Dest.Media(cur.tripId)) },
                onOpenFilm = { push(Dest.Film(cur.tripId)) },
                onOpenExpense = { push(Dest.Expense(cur.tripId)) },
            )
        }
        is Dest.Map -> MapScreen(tripId = cur.tripId, container = container, back = { pop() })
        is Dest.Media -> MediaAssignScreen(
            tripId = cur.tripId, container = container, onBack = { pop() },
            onOpenFilm = { push(Dest.Film(cur.tripId)) },
        )
        is Dest.Film -> {
            LaunchedEffect(cur.tripId) { container.funnel.hit(FunnelEvent.FilmOpened) }
            FilmStudioScreen(tripId = cur.tripId, container = container, onBack = { pop() })
        }
        is Dest.YearFilm -> YearFilmScreen(year = cur.year, container = container, onBack = { pop() })
        is Dest.Expense -> ExpenseScreen(container = container, tripId = cur.tripId, back = { pop() })
        Dest.Settings -> SettingsScreen(container = container, back = { pop() })
    }
}

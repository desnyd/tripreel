package com.tripreel.app.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.tripreel.app.analytics.FunnelEvent
import com.tripreel.app.data.SampleTrip
import com.tripreel.app.di.AppContainer
import com.tripreel.app.ui.booking.BookingScreen
import com.tripreel.app.ui.copy.CopyPasteScreen
import com.tripreel.app.ui.editor.EditorScreen
import com.tripreel.app.ui.editor.EditorViewModel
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
import com.tripreel.app.ui.web.WebAccessScreen
import java.time.LocalDate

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
    // 栈和分享内容放在向导之前：分享进来时向导还没走完，也不能丢
    val stack = rememberSaveable(saver = DestCodec.stackSaver) { mutableStateListOf(Dest.Trips) }
    val pages = rememberSaveableStateHolder()
    fun keyAt(i: Int) = "$i/" + DestCodec.encode(stack[i])
    fun push(d: Dest) { stack.add(d) }
    fun pop() {
        if (stack.size <= 1) return
        pages.removeState(keyAt(stack.lastIndex)) // 退出的页面不留旧输入
        stack.removeAt(stack.lastIndex)
    }
    fun replaceCurrent(d: Dest) { pages.removeState(keyAt(stack.lastIndex)); stack[stack.lastIndex] = d }

    var showIntro by rememberSaveable { mutableStateOf(!container.onboardedDone()) }
    // 向导里选了「先看示例」：首页出来后再去建示例并跳进去
    var wantSample by remember { mutableStateOf(false) }

    // 分享落地：预填内容 + 跳到抄作业页（已在该页则只刷新预填）。
    // 首启时先让路给分享，向导留到下次打开再看
    var copyInit by remember { mutableStateOf<SharedContent?>(null) }
    LaunchedEffect(share) {
        if (share != null) {
            copyInit = share
            showIntro = false
            if (stack.last() != Dest.CopyPaste) push(Dest.CopyPaste)
            onShareConsumed()
        }
    }
    if (showIntro) {
        if (share == null) {
            OnboardingScreen(finish = { trySample ->
                container.markOnboarded()
                showIntro = false
                wantSample = trySample
            })
        }
        return
    }

    // 首启「先看个示例行程」：不用先配 Key，30 秒内让用户亲手摸到拖拽/天气/路书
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
        while (stack.size > 1) pop()
        push(if (target.film) Dest.Film(target.tripId) else Dest.Editor(target.tripId))
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    // 每页各存各的输入和滚动位置：去一趟设置再回来，填到一半的内容还在
    pages.SaveableStateProvider(keyAt(stack.lastIndex)) { when (val cur = stack.last()) {
        Dest.Trips -> TripListScreen(
            container = container,
            onOpen = { push(Dest.Editor(it)) },
            onNewTrip = { prefill -> push(Dest.NewTrip(prefill)) },
            onCopyPaste = { push(Dest.CopyPaste) },
            onSettings = { push(Dest.Settings) },
            onWeb = { push(Dest.Web) },
            onOpenFilm = { push(Dest.Film(it)) },
        )
        Dest.Footprint -> FootprintScreen(container = container, back = { pop() })
        Dest.Web -> WebAccessScreen(container = container, back = { pop() })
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
            onInitialUsed = { copyInit = null },
        )
        is Dest.Editor -> {
            LaunchedEffect(cur.tripId) { container.funnel.hit(FunnelEvent.EditorOpened) }
            EditorScreen(
                vm = editorViewModel(cur.tripId, container), container = container, back = { pop() },
                onOpenMap = { push(Dest.Map(cur.tripId)) },
                onOpenMedia = { push(Dest.Media(cur.tripId)) },
                onOpenFilm = { push(Dest.Film(cur.tripId)) },
                onOpenBookings = { push(Dest.Bookings(cur.tripId)) },
                onOpenExpense = { quickAdd -> push(Dest.Expense(cur.tripId, quickAdd)) },
            )
        }
        is Dest.Bookings -> BookingScreen(tripId = cur.tripId, container = container, back = { pop() })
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
        is Dest.Expense -> ExpenseScreen(container = container, tripId = cur.tripId, back = { pop() }, quickAdd = cur.quickAdd)
        Dest.Settings -> SettingsScreen(
            container = container, back = { pop() },
            onFootprint = { push(Dest.Footprint) },
            onYearFilm = { push(Dest.YearFilm(it)) },
        )
    } }
}

/** 按行程存在 Activity 上：离开编辑器去看地图或成片，正在跑的保存和路线核对不会断。 */
@Composable
private fun editorViewModel(tripId: String, container: AppContainer): EditorViewModel {
    val activity = LocalContext.current as ComponentActivity
    return remember(tripId) {
        val factory = viewModelFactory { initializer { EditorViewModel(tripId, container) } }
        ViewModelProvider(activity, factory)["editor-$tripId", EditorViewModel::class.java]
    }
}

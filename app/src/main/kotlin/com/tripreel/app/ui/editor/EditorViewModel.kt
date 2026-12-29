package com.tripreel.app.ui.editor

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tripreel.app.analytics.FunnelEvent
import com.tripreel.app.di.AiFeature
import com.tripreel.app.di.AppContainer
import com.tripreel.app.location.Locator
import com.tripreel.app.tracker.TrackRecorder
import com.tripreel.app.ui.checkup.CheckupScore
import com.tripreel.app.ui.nearby.stayTypeOf
import com.tripreel.app.ui.place.wantsGuide
import com.tripreel.app.ui.poster.RoadbookPoster
import com.tripreel.core.ai.generatePacking
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.data.pipeline.AskContext
import com.tripreel.core.data.pipeline.ReviseService
import com.tripreel.core.data.pipeline.Revision
import com.tripreel.core.data.pipeline.TripEditor
import com.tripreel.core.data.pipeline.WeatherService
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.checkup.AltitudeTable
import com.tripreel.core.domain.export.RoadbookExporter
import com.tripreel.core.domain.leg.LegSync
import com.tripreel.core.model.StayType
import com.tripreel.core.domain.leg.StopLayout
import com.tripreel.core.domain.packing.PackingTemplate
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.PackingItem
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.newId
import com.tripreel.core.track.GpxAssign
import com.tripreel.core.track.GpxParser
import com.tripreel.core.track.Track
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 编辑器的数据与动作。页面只观察 [agg]：任何写库都会自动推回最新行程，没有「改完记得刷新」这回事。
 * 改站点、路段和天数都经过 [editor]（和网页共用，ADR-0010），这里只管提示文案。
 */
class EditorViewModel(private val tripId: String, private val container: AppContainer) : ViewModel() {

    /** 一条底部消息；undo 非空时带「撤销」。不是 data class：同样的文字再说一次也要重新弹。 */
    class Message(val text: String, val undo: Stop? = null, val running: Boolean = false)

    /** 等用户确认写入的轨迹。 */
    class PendingTrack(val track: Track, val kind: Kind) {
        enum class Kind { Gpx, Recorded, Replay }
    }

    private val repo = container.repo
    private val whileShown = SharingStarted.WhileSubscribed(5_000)
    val agg = repo.watchAggregate(tripId).stateIn(viewModelScope, whileShown, null)
    val packingCount = repo.watchPacking(tripId).map { it.size }.stateIn(viewModelScope, whileShown, 0)
    val bookings = repo.watchBookings(tripId).stateIn(viewModelScope, whileShown, emptyList())
    val mediaCount = repo.watchMedia(tripId).map { it.size }.stateIn(viewModelScope, whileShown, 0)

    var message by mutableStateOf<Message?>(null)
        private set
    var showPacking by mutableStateOf(false)
    var pendingTrack by mutableStateOf<PendingTrack?>(null)

    /** 有录好但还没写入行程的轨迹（没点停止就被杀、或上次选了「稍后」）。 */
    var leftoverTrack by mutableStateOf(false)
        private set

    private val editor = container.editor(tripId)

    fun say(text: String) { message = Message(text) }
    private fun busy(text: String) { message = Message(text, running = true) }
    fun messageShown(m: Message) { if (message === m) message = null }

    private fun act(onFail: String, block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say("$onFail：${e.message?.take(80) ?: "未知错误"}")
        }
    }

    /** 每次进入编辑器：缺天气就静默补一次，顺便看看有没有没处理的录制。 */
    fun onOpen() {
        act("读取失败") {
            leftoverTrack = withContext(Dispatchers.IO) { TrackRecorder.load(container.appCtx, tripId) } != null
            val a = repo.loadAggregate(tripId) ?: return@act
            if (container.weatherAvailable() && a.trip.startDate != null && a.days.any { it.weather == null }) refreshWeather()
            syncLegs(); editor.ensureEndpoints()
        }
    }

    // ---------- 站点与路段 ----------

    /** 旧版本存的行程缺「住宿 → 次日首站」这些段，打开时补上。录过轨迹的行程不动，免得丢轨迹。 */
    private suspend fun syncLegs() = editor.exclusive {
        val cur = repo.loadAggregate(tripId) ?: return@exclusive
        if (cur.legs.any { it.actual != null }) return@exclusive
        val legs = LegSync.resync(cur.days, cur.stops, cur.legs)
        if (legs.map { it.fromStopId to it.toStopId }.toSet() == cur.legs.map { it.fromStopId to it.toStopId }.toSet()) return@exclusive
        repo.editStops(tripId, emptyList(), emptyList(), legs)
        editor.measureQuietly(legs.count { it.planned == null })
    }

    fun reorder(layout: List<StopLayout.Item>) = act("调整失败") {
        val r = editor.reorder(layout) ?: return@act
        say(
            (if (r.crossDay) "已跨天调整" else "已调整顺序") + when {
                r.pending == 0 -> "，路段已跟着更新"
                container.amapConfigured() -> "，${r.pending} 段路线待核对（自动核对中）"
                else -> "，${r.pending} 段路线待核对（配高德 Key 后可核对）"
            },
        )
    }

    /** 当天内上移/下移一位。 */
    fun moveStop(stop: Stop, dir: Int) = act("调整失败") {
        editor.edit { cur ->
            val ds = cur.stops.filter { it.dayId == stop.dayId }.sortedBy { it.order }.toMutableList()
            val i = ds.indexOfFirst { it.id == stop.id }
            val j = i + dir
            if (i < 0 || j !in ds.indices) return@edit null
            ds.add(j, ds.removeAt(i))
            TripEditor.Edit(upserts = ds.mapIndexed { n, s -> s.copy(order = n + 1) })
        } ?: say(if (dir < 0) "已经是当天第一个了" else "已经是当天最后一个了")
    }

    fun deleteStop(stop: Stop) = act("删除失败") {
        editor.deleteStop(stop.id)
        message = Message("已删除「${stop.name}」，前后地点已自动衔接", undo = stop)
    }

    fun undoDelete(stop: Stop) = act("撤销失败") {
        if (editor.restoreStop(stop) == null) say("那一天已经删掉了，恢复不了") else say("已恢复「${stop.name}」")
    }

    fun saveStop(edited: Stop, toDayId: String, done: String = "站点已更新") = act("保存失败") {
        val movedTo = editor.saveStop(edited, toDayId)
        say(movedTo?.let { "已移到 Day $it，路段已重建" } ?: done)
    }

    suspend fun addStop(dayId: String, make: (order: Int, autoStart: Int) -> Stop) { editor.addStop(dayId, make = make) }

    /**
     * 把附近搜到的地方加进那天的行程。[near] 非空 = 排在它后面；
     * 空 = 在我的位置附近找到的，排在 [next]（下一站）前面，时间从现在算起。
     */
    fun addNearby(poi: AmapPoi, dayId: String, near: Stop?, next: Stop?, nowMinutes: Int?) = act("添加失败") {
        var after: String? = null
        editor.edit { cur ->
            val ds = cur.stops.filter { it.dayId == dayId }.sortedBy { it.order }
            val anchor = ds.indexOfFirst { it.id == (near ?: next)?.id }
            val closing = ds.indexOfLast { !(it.type == StayType.Hotel || LegSync.isArrival(it)) } + 1
            val at = if (anchor < 0) closing else if (near != null) anchor + 1 else anchor
            val prev = ds.getOrNull(at - 1)
            after = prev?.name
            val stop = Stop(
                id = newId("$tripId-s"), dayId = dayId, order = 0, name = poi.name, type = stayTypeOf(poi.type),
                coord = poi.location, amapPoiId = poi.id, verified = true, openTime = poi.openTime, matchedName = poi.name,
                startMinutes = if (near == null && nowMinutes != null) nowMinutes else prev?.let { it.endMinutes ?: it.startMinutes?.plus(60) }?.takeIf { it < 24 * 60 },
            )
            val old = ds.associateBy { it.id }
            TripEditor.Edit(upserts = (ds.take(at) + stop + ds.drop(at)).mapIndexed { i, s -> s.copy(order = i + 1) }.filter { it != old[it.id] })
        }
        say("已加入「${poi.name}」" + (after?.let { "，排在「$it」后面" } ?: ""))
    }

    fun setMode(leg: Leg, mode: TransportMode) = act("切换失败") {
        if (leg.mode == mode) return@act
        editor.setMode(leg.id, mode)
        say("已改为${mode.label}" + if (container.amapConfigured()) "，正在重新核对这段路线" else "")
    }

    fun measure() {
        if (!container.amapConfigured()) { say("没配高德 Key，没法核对路线（文字版照常可用，配 Key 后再来）"); return }
        act("核对路线失败") {
            editor.measureWith {
                act("核对路线失败") {
                    val running = Message("核对路线中…", running = true)
                    message = running
                    try {
                        val s = container.measure.measureTrip(repo, tripId)
                        say(
                            "已核对 ${s.measuredPlanned} 段，估算 ${s.estimated} 段" +
                                (if (s.skipped > 0) "，${s.skipped} 段缺坐标没法算" else "") +
                                (if (s.failed > 0) "，${s.failed} 段没请求成功，稍后再点一次" else ""),
                        )
                    } finally {
                        messageShown(running)
                    }
                }
            }
        }
    }

    // ---------- 对话改行程 ----------

    var showRevise by mutableStateOf(false)
    var chat by mutableStateOf<List<String>>(emptyList())
        private set
    var proposal by mutableStateOf<Revision?>(null)
        private set
    var revising by mutableStateOf(false)
        private set

    /** 提问时参考当前位置：途中页打开且已授权时默认开，用户随时可关。 */
    var askWithLocation by mutableStateOf(false)

    fun revise(text: String) {
        if (revising) return
        val llm = container.provider(AiFeature.DRAFT)
        if (llm == null) { chat = chat + "助手：还没配 AI，先到设置里填 API Key"; return }
        val history = chat
        chat = chat + "我：$text"
        proposal = null
        revising = true
        viewModelScope.launch {
            try {
                val cur = repo.loadAggregate(tripId) ?: return@launch
                val here = if (askWithLocation) Locator.current(container.appCtx) else null
                if (askWithLocation && here == null) chat = chat + "（没定到位，这次按行程回答）"
                val r = ReviseService(llm, container.amap).propose(cur, history, text, AskContext(LocalDateTime.now(), here))
                chat = chat + "助手：${r.reply.ifBlank { if (r.summary.isEmpty()) "这个我没查到，换个说法再问问" else "建议这样改" }}"
                proposal = r.takeIf { it.summary.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chat = chat + "助手：出错了，${e.message?.take(100) ?: "再试一次"}"
            } finally {
                revising = false
            }
        }
    }

    fun applyRevision() {
        val r = proposal ?: return
        proposal = null
        showRevise = false // 关掉对话框，改动直接在行程上看到
        busy("正在应用修改…")
        act("修改失败") {
            editor.edit { cur -> r.apply(cur).let { TripEditor.Edit(it.upserts, it.deleteIds) } }
            chat = chat + "（已应用：${r.summary.joinToString("；")}）"
            say("已改好：${r.summary.joinToString("；").take(60)}")
        }
    }

    // ---------- 离线准备 ----------

    var showOffline by mutableStateOf(false)
        private set
    var offline by mutableStateOf<OfflineStatus?>(null)
        private set
    var offlineRunning by mutableStateOf(false)
        private set
    var offlineNote by mutableStateOf<String?>(null)
        private set

    fun openOffline() {
        showOffline = true
        if (!offlineRunning) offlineNote = null
        act("读取失败") { refreshOffline() }
    }

    fun closeOffline() { showOffline = false }

    private suspend fun refreshOffline() {
        val a = repo.loadAggregate(tripId) ?: return
        val spots = a.stops.filter { it.wantsGuide }
        offline = OfflineStatus(
            guides = spots.count { container.savedGuide(it, a.cityOf(it)) != null }, guidesTotal = spots.size,
            routes = a.legs.count { it.planned != null || it.actual != null }, routesTotal = a.legs.size,
            weatherDays = a.days.count { it.weather != null }, days = a.days.size,
        )
    }

    /** 路线和天气写在行程里、攻略写在本机，都存好就能断网看。关掉弹窗也继续。 */
    fun prepareOffline() {
        if (offlineRunning) return
        offlineRunning = true
        offlineNote = null
        viewModelScope.launch {
            val problems = linkedSetOf<String>()
            try {
                val a = repo.loadAggregate(tripId) ?: return@launch
                if (!container.amapConfigured()) {
                    if (a.legs.any { it.planned == null }) problems += "没配高德 Key，路线没法核对"
                } else {
                    editor.exclusive { editor.measureQuietly(a.legs.count { it.planned == null }) }
                    editor.awaitMeasured()
                    refreshOffline()
                }
                if (a.trip.startDate == null) problems += "没设出发日期，查不了天气"
                else if (container.weatherAvailable() && refreshWeather() == null) problems += "天气没更新成功"
                saveGuides(a)?.let { problems += it }
                refreshOffline()
                if (offline?.let { it.routes < it.routesTotal } == true && container.amapConfigured()) problems += "有的路段没算出来，可能地点还没定位"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problems += "没存完：${e.message?.take(80) ?: "未知错误"}"
            } finally {
                offlineRunning = false
                offlineNote = problems.joinToString("；").ifEmpty { null }
            }
            if (!showOffline) say(if (problems.isEmpty()) "行程已存好，没网也能看" else "离线内容没存全，点「没网也能用」查看")
        }
    }

    /** 同时生成 3 篇；连着失败 3 次就停，不拿剩下的地点去撞同一个错。返回问题说明，null = 都好了。 */
    private suspend fun saveGuides(a: TripAggregate): String? {
        val todo = a.stops.filter { it.wantsGuide && container.savedGuide(it, a.cityOf(it)) == null }
        if (todo.isEmpty()) return null
        if (container.provider(AiFeature.GUIDE) == null) return "没配 AI，攻略生成不了"
        val gate = Semaphore(3)
        var failed = 0
        var reason = ""
        coroutineScope {
            todo.forEach { s ->
                launch {
                    gate.withPermit {
                        if (failed >= 3) return@withPermit
                        try {
                            container.spotGuide(s, a.cityOf(s), refresh = false)
                            refreshOffline()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed++
                            reason = e.message?.take(60) ?: "网络异常"
                        }
                    }
                }
            }
        }
        return if (failed == 0) null else "有攻略没生成成功（$reason），可以再点一次"
    }

    // ---------- 天与日期 ----------

    fun addDay() = act("加一天失败") {
        val day = editor.addDay() ?: return@act
        say("已加 Day ${day.index}${day.date?.let { "（$it）" } ?: ""}")
    }

    fun deleteDay(day: Day) = act("删除失败") {
        if (editor.deleteDay(day.id)) say("已删除 Day ${day.index}，后面的行程已往前接上")
    }

    fun setDayTimes(start: Int, end: Int?) = act("设置时间失败") {
        if (end != null && end <= start) say("最晚到达要晚于出发时间") else editor.setDayTimes(start, end)
    }

    fun setStartDate(start: LocalDate) = act("设置日期失败") {
        editor.setStartDate(start)
        if (!container.weatherAvailable()) { say("出发日期已设为 $start（天气需要先配高德 Key 或 AI Key）"); return@act }
        busy("出发日期已设为 $start，正在查询天气…")
        val r = refreshWeather()
        say(
            if (r == null) "出发日期已设为 $start，天气没查到，稍后可在 ⋮ 里刷新"
            else "出发日期 $start · 真实预报 ${r.forecast} 天 + 气候参考 ${r.climate} 天",
        )
    }

    /** 天气是增强项：失败返回 null。 */
    private suspend fun refreshWeather(): WeatherService.Result? = softly { container.weather.refreshDetailed(tripId) }

    fun updateWeather() {
        val a = agg.value ?: return
        if (!container.weatherAvailable()) { say("天气需要高德 Key（真实预报）或 AI Key（气候参考），请先在设置里配置一个"); return }
        if (a.trip.startDate == null) { say("先设出发日期才能查天气"); return }
        act("天气查询失败") {
            busy("查询天气中…")
            val r = refreshWeather()
            say(
                when {
                    r == null -> "天气查询失败，稍后再试"
                    r.total == 0 -> "没有可补的天气（日期已过，或需先配高德/AI Key）"
                    r.climate == 0 -> "已更新 ${r.forecast} 天真实预报"
                    r.forecast == 0 -> "已补 ${r.climate} 天「气候参考」（典型气温，非预报；临近出发再点一次换成真实预报）"
                    else -> "真实预报 ${r.forecast} 天 + 气候参考 ${r.climate} 天"
                },
            )
        }
    }

    // ---------- 打包清单 ----------

    /** 已有清单直接打开（勾选打卡是主用途）；空的才生成。没配 AI 用内置规则。 */
    fun openPacking() = act("打包清单生成失败") {
        if (repo.watchPacking(tripId).first().isEmpty()) {
            busy("打包清单生成中…")
            val byAi = generatePackingList()
            message = null
            if (!byAi) say("已按天气/海拔/自驾规则生成基础清单（设置里配 AI Key 可重新智能生成）")
        }
        showPacking = true
    }

    /** @return true = AI 生成；false = 没配 AI，用的内置规则 */
    suspend fun generatePackingList(): Boolean {
        val a = repo.loadAggregate(tripId) ?: error("行程不存在")
        val llm = container.provider(AiFeature.PACKING)
        val items: List<Triple<String, String, Boolean>> = if (llm != null) {
            generatePacking(llm, packingSummary(a)).items.map { Triple(it.category.ifBlank { "通用" }, it.name, it.essential) }
        } else {
            PackingTemplate.build(
                dayWeather = a.days.map { d -> Triple(d.weather?.text, d.weather?.lowC, d.weather?.highC) },
                altitudeM = AltitudeTable.lookup(a.trip.destination),
                selfDriving = a.trip.transportMode == TransportMode.Car,
                days = a.days.size,
            ).map { Triple(it.category, it.name, it.essential) }
        }
        repo.replacePacking(tripId, items.map { (group, name, must) -> PackingItem(newId("pk"), tripId, group, if (must) "★$name" else name) })
        return llm != null
    }

    private fun packingSummary(a: TripAggregate): String = buildString {
        append("目的地 ${a.trip.destination}，${a.trip.days} 天")
        a.trip.startDate?.let { append("，$it 出发") }
        append("，${a.trip.travelers} 人同行")
        AltitudeTable.lookup(a.trip.destination)?.let { append("，过夜海拔约 ${it.toInt()}m") }
        if (a.trip.paceMode.name == "Blitz") append("，特种兵节奏")
    }

    // ---------- 导出 ----------

    fun exportRoadbook() = act("导出失败") {
        val a = agg.value ?: return@act
        val withMaps = container.amapConfigured()
        busy("正在生成路书…")
        val maps = if (withMaps) softly { buildDayMaps(container, a) } ?: emptyMap() else emptyMap()
        withContext(Dispatchers.IO) {
            val html = RoadbookExporter.render(
                a.trip, a.days, a.stops, a.legs, container.toGcj, LocalDate.now().toString(),
                maps, AltitudeTable.lookup(a.trip.destination),
            )
            shareRoadbook(container.appCtx, tripId, html)
        }
        message = null
        if (withMaps && maps.isEmpty()) say("静态地图没抓到（检查高德 Key/网络），已导出文字版")
        container.funnel.hit(FunnelEvent.RoadbookExported)
    }

    fun exportPoster() = act("海报生成失败") {
        val a = agg.value ?: return@act
        busy("生成海报…")
        val png = if (container.amapConfigured()) softly { buildOverviewMap(container, a) } else null
        val out = withContext(Dispatchers.IO) {
            val bmp = RoadbookPoster.render(
                a.trip, a.days, a.stops, a.legs, CheckupScore.score(CheckupScore.run(a)), png, LocalDate.now().toString(),
            )
            val dir = File(container.appCtx.cacheDir, "exports").apply { mkdirs() }
            File(dir, "poster-${System.currentTimeMillis()}.png").also { f ->
                f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        message = null
        if (container.amapConfigured() && png == null) say("静态地图没抓到，海报为纯文字版")
        container.funnel.hit(FunnelEvent.PosterMade)
        sharePoster(container.appCtx, out)
    }

    // ---------- 轨迹 ----------

    fun importGpx(uri: Uri) = act("GPX 解析失败") {
        val track = withContext(Dispatchers.IO) {
            val xml = container.appCtx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("无法读取文件")
            GpxParser.parse(xml)
        }
        pendingTrack = PendingTrack(track, PendingTrack.Kind.Gpx)
    }

    /** 停止录制并给用户确认；没录到东西就清掉空文件。 */
    fun reviewRecording() = act("轨迹读取失败") {
        TrackRecorder.stop(container.appCtx)
        val track = withContext(Dispatchers.IO) { TrackRecorder.load(container.appCtx, tripId) }
        leftoverTrack = track != null
        if (track == null) {
            TrackRecorder.discard(container.appCtx, tripId)
            say("没录到有效轨迹点（GPS 未定位？到户外开阔处再试）")
        } else {
            pendingTrack = PendingTrack(track, PendingTrack.Kind.Recorded)
        }
    }

    fun discardRecording() {
        TrackRecorder.discard(container.appCtx, tripId)
        leftoverTrack = false
        pendingTrack = null
    }

    fun replay() {
        val track = agg.value?.let { buildWizardTrack(it) }
        if (track == null) say("行程回放需要至少两个带坐标的地点（先给地点「定位」）")
        else pendingTrack = PendingTrack(track, PendingTrack.Kind.Replay)
    }

    fun applyTrack(p: PendingTrack) = act("轨迹写入失败") {
        pendingTrack = null
        val n = editor.exclusive {
            val a = repo.loadAggregate(tripId) ?: return@exclusive 0
            val ordered = GpxAssign.orderedLegs(a.legs, a.stops, a.days.associate { it.id to it.index })
            GpxAssign.applyTrack(p.track, ordered, a.stops.associateBy { it.id }, LocalDate.now().toString())
                .onEach { repo.upsertLeg(tripId, it) }
                .also { editor.measureQuietly(a.legs.count { it.planned == null }) }
                .size
        }
        if (n == 0) { say("没有可写入的段：先给地点定位，相邻地点之间才会有路段"); return@act }
        if (p.kind == PendingTrack.Kind.Recorded) discardRecording() // 写进行程了，原始记录才能删
        say(if (p.kind == PendingTrack.Kind.Replay) "回放路线已写入 $n 段——去「生成旅行影片」看效果" else "已写入 $n 段实拍轨迹，影片和地图会优先使用")
    }
}

/** 失败降级为 null，但绝不吞协程取消（runCatching 会把取消当普通失败吃掉，页面退出后协程还在发请求）。 */
internal suspend inline fun <T> softly(block: () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

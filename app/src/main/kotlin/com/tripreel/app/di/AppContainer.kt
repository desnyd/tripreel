package com.tripreel.app.di

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.tripreel.core.ai.LlmConfig
import com.tripreel.core.ai.LlmKind
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.createProvider
import com.tripreel.core.ai.SpotGuide
import com.tripreel.core.ai.generateClimate
import com.tripreel.core.ai.generateSpotGuide
import com.tripreel.app.analytics.LocalFunnel
import com.tripreel.app.film.FilmExports
import com.tripreel.app.jobs.DraftJobs
import com.tripreel.app.ui.booking.BookingFiles
import com.tripreel.app.ui.editor.softly
import com.tripreel.app.web.PhoneWebBackend
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.CoordTransform
import com.tripreel.core.amap.OkHttpAMapClient
import com.tripreel.core.data.db.RoomAmapCache
import com.tripreel.core.data.db.TripDatabase
import com.tripreel.core.data.pipeline.ItineraryDraftService
import com.tripreel.core.data.pipeline.RouteMeasureService
import com.tripreel.core.data.pipeline.TripEditor
import com.tripreel.core.data.pipeline.WeatherService
import com.tripreel.core.data.repo.TripRepository
import com.tripreel.core.data.repo.TripSettings
import com.tripreel.core.data.secret.AndroidKeystoreApiKeyStore
import com.tripreel.core.data.secret.ApiKeyStore
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Stop
import com.tripreel.core.web.FileWebDeviceStore
import com.tripreel.core.web.MapKey
import com.tripreel.core.web.WebAuth
import java.io.File
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** AI 用途（Q5：每个功能可选模型，未单独配置则回落到全局默认）。 */
enum class AiFeature { DRAFT, COPY, PACKING, CAPTION, RECEIPT, GUIDE }

/**
 * 手动依赖图（无 Hilt：模块边界即测试缝，ADR-0001 本地优先）。
 */
class AppContainer(app: Application) {

    val appCtx: Context = app.applicationContext

    private val db = TripDatabase.get(app)
    val repo = TripRepository(db.tripDao(), db.mediaDao(), db.packingDao(), db.cityPinDao(), db.expenseDao(), db.paymentDao(), db.bookingDao())

    /** 不跟页面走的小写入（设置项等）：主线程排队保证先后顺序，用户立刻返回也不会丢最后一次输入。 */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val backup = com.tripreel.core.data.backup.BackupService(repo)

    // P0-3：Keystore 解密走内存缓存（每个高德请求解密一次 → 只解密一次）
    val keyStore: ApiKeyStore = com.tripreel.core.data.secret.CachingApiKeyStore(AndroidKeystoreApiKeyStore(app))

    private val cfg: SharedPreferences = app.getSharedPreferences("tripreel_ai_cfg", Context.MODE_PRIVATE)

    init {
        // 个人构建预填（BuildConfig ← local.properties，不进 git）：高德 Key 一次性种入 Keystore；
        // 自定义渠道 BaseURL/模型非空则全局默认选「自定义」。设置页改过/删过不再覆盖（seeded 闸）。
        if (!cfg.getBoolean("seeded", false)) {
            cfg.edit().apply {
                if (com.tripreel.app.BuildConfig.AMAP_WEB_KEY.isNotBlank() && keyStore.get(KEY_AMAP).isNullOrBlank()) {
                    keyStore.set(KEY_AMAP, com.tripreel.app.BuildConfig.AMAP_WEB_KEY)
                }
                if (com.tripreel.app.BuildConfig.CUSTOM_BASE_URL.isNotBlank() && cfg.getString("selected", null) == null) {
                    putString("selected", LlmKind.OPENAI_COMPAT_CUSTOM.name)
                }
                putString("seeded_model", com.tripreel.app.BuildConfig.CUSTOM_MODEL)
                putBoolean("seeded", true)
            }.apply()
        }
        // 预填升级：APK 里预填的自定义模型名换了（本机模型改名），而 prefs 里还是上一次种入的值
        // （用户没手改过）→ 清掉让新 BuildConfig 生效；用户手改过（≠上次种入值）则不动。
        val newModel = com.tripreel.app.BuildConfig.CUSTOM_MODEL
        val modelKey = "model.${LlmKind.OPENAI_COMPAT_CUSTOM.name}"
        val seededModel = cfg.getString("seeded_model", null)
        val curModel = cfg.getString(modelKey, null)
        if (newModel.isNotBlank() && curModel != null && curModel != newModel && (seededModel == null || curModel == seededModel)) {
            cfg.edit().remove(modelKey).putString("seeded_model", newModel).apply()
        } else if (newModel.isNotBlank() && seededModel == null) {
            cfg.edit().putString("seeded_model", newModel).apply()
        }
    }

    val amap: AMapClient = OkHttpAMapClient(
        keyProvider = { keyStore.get(KEY_AMAP) ?: "" },
        cache = RoomAmapCache(db.amapCacheDao()), // P0-2：重复操作零高德请求
    )

    val footprint = com.tripreel.core.data.pipeline.FootprintService(amap, repo)

    /** 高德 Key 是否已配置：false = 文字版模式（AI 起草可用，POI 校验/实测/天气跳过；地图底图无需 Key）。 */
    fun amapConfigured(): Boolean = !keyStore.get(KEY_AMAP).isNullOrBlank()

    /** 首启向导只看一次。 */
    fun onboardedDone(): Boolean = cfg.getBoolean("onboarded", false)
    fun markOnboarded() { cfg.edit().putBoolean("onboarded", true).apply() }

    val measure = RouteMeasureService(amap, { LocalDate.now().toString() }, keyAvailable = { amapConfigured() })

    private val editors = ConcurrentHashMap<String, TripEditor>()

    /** 这个行程的编辑入口。App 和网页拿到的是同一个，两边同时改也会排队。 */
    fun editor(tripId: String): TripEditor = editors.computeIfAbsent(tripId) {
        TripEditor(
            tripId, repo, appScope, canMeasure = { amapConfigured() }, cityCoord = { city -> if (amapConfigured()) amap.geocodeCity(city)?.location else null },
            measureTrip = { measure.measureTrip(repo, tripId) },
        )
    }

    /** 领域坐标 WGS-84 → 高德/GCJ 出口（地图与导出用）。 */
    val toGcj: (LatLng) -> LatLng = { CoordTransform.wgs84ToGcj02(it) }

    /**
     * 天气 = 高德预报（真实，约 4 天内）+ AI「气候参考」（窗口外，标注非预报）。
     * 气候参考是轻量任务，借用「打包清单」那一档模型配置（不新增一个设置项）；未配 AI 时 provider=null → 静默跳过。
     */
    val weather = WeatherService(
        amap, repo,
        climate = { qs -> provider(AiFeature.PACKING)?.let { generateClimate(it, qs) } },
        amapAvailable = { amapConfigured() },
    ) { LocalDate.now().toString() }

    /** 天气是否可能有内容：有高德 Key（真实预报）或有 AI（气候参考）。编辑器据此决定要不要自动补天气。 */
    fun weatherAvailable(): Boolean = amapConfigured() || provider(AiFeature.PACKING) != null

    /** 本机使用漏斗：只在 SharedPreferences 里计数，不上传、不含行程内容（ADR-0001）。 */
    val funnel = LocalFunnel(app.getSharedPreferences("tripreel_funnel", Context.MODE_PRIVATE))

    /** 前台标志：后台生成完成时，只有 App 不在前台才发系统通知（前台有首页任务卡，别重复打扰）。 */
    @Volatile var inForeground: Boolean = false

    /** 由 MainActivity 注入：在「有价值的时刻」（第一次点生成）请求通知权限，而不是一启动就弹。 */
    var askNotificationPermission: () -> Unit = {}

    /** 行程提醒总开关（出发前天气穿衣 / 出发当天 / 行后成片 / 后台生成完成），默认开。 */
    fun remindersEnabled(): Boolean = cfg.getBoolean("reminders", true)
    fun setRemindersEnabled(enabled: Boolean) { cfg.edit().putBoolean("reminders", enabled).apply() }

    val filmExports = FilmExports()

    val webBackend by lazy {
        PhoneWebBackend(
            repo, { repo.watchTrips().first() }, ::editor, amap, ::amapConfigured,
            readMapKey = { keyStore.get(KEY_AMAP_JS)?.takeIf { it.isNotBlank() }?.let { MapKey(it, keyStore.get(KEY_AMAP_JS_CODE).orEmpty()) } },
            onDateChanged = { id -> appScope.launch { softly { weather.refreshDetailed(id) } } },
            spotGuide = { stop, city, generate ->
                withContext(Dispatchers.Main.immediate) { if (generate) spotGuide(stop, city, false) else savedGuide(stop, city) }
            },
        )
    }

    /** 浏览器版的配对记录。放 noBackup 目录：换了手机要重新配对，授权不跟着备份走。 */
    val webAuth by lazy { WebAuth(FileWebDeviceStore(File(appCtx.noBackupFilesDir, "web_devices.json"))) }

    /** 旧 SharedPreferences 里的行程设置搬进库（只搬还存在的行程；搬完删键，下次启动什么都不做）。 */
    fun migrateLegacyTripSettings() {
        val prefs = appCtx.getSharedPreferences(LegacyTripSettings.PREFS, Context.MODE_PRIVATE)
        val legacy = LegacyTripSettings.parse(prefs.all)
        if (legacy.isEmpty()) return
        appScope.launch {
            legacy.forEach { (id, old) ->
                // 已经在新版里改过的不覆盖
                if (repo.trip(id) != null) repo.updateSettings(id) { cur -> if (cur == TripSettings()) old else cur }
            }
            prefs.edit().apply { prefs.all.keys.filter(LegacyTripSettings::isLegacyKey).forEach(::remove) }.apply()
        }
    }

    /** 后台行程生成：不绑定任何页面，点「生成」后用户可立刻回首页。 */
    val draftJobs = DraftJobs(this)

    // ---- AI 配置（模型/BaseURL 明文存 prefs，Key 走 Keystore） ----

    fun selectedKind(): LlmKind = cfg.getString("selected", null)?.let { runCatching { LlmKind.valueOf(it) }.getOrNull() } ?: LlmKind.DEEPSEEK

    fun setSelectedKind(kind: LlmKind) = cfg.edit().putString("selected", kind.name).apply()

    fun kindFor(feature: AiFeature): LlmKind =
        cfg.getString("feature.${feature.name}", null)?.let { runCatching { LlmKind.valueOf(it) }.getOrNull() } ?: selectedKind()

    /** 功能级显式覆盖（null=跟随全局默认）。 */
    fun featureOverrideKind(feature: AiFeature): LlmKind? =
        cfg.getString("feature.${feature.name}", null)?.let { runCatching { LlmKind.valueOf(it) }.getOrNull() }

    fun setKindFor(feature: AiFeature, kind: LlmKind?) =
        cfg.edit().apply { if (kind == null) remove("feature.${feature.name}") else putString("feature.${feature.name}", kind.name) }.apply()

    fun modelFor(kind: LlmKind): String = cfg.getString("model.${kind.name}", null)
        ?.takeUnless { it in RETIRED_MODELS } // 旧版默认值被存进了 prefs：模型已退役，回落新默认
        ?: com.tripreel.app.BuildConfig.CUSTOM_MODEL.takeIf { kind == LlmKind.OPENAI_COMPAT_CUSTOM && it.isNotBlank() }
        ?: defaultModel(kind)

    fun setModelFor(kind: LlmKind, model: String) = cfg.edit().putString("model.${kind.name}", model).apply()

    fun baseUrlFor(kind: LlmKind): String? = cfg.getString("baseurl.${kind.name}", null)
        ?: com.tripreel.app.BuildConfig.CUSTOM_BASE_URL.takeIf { kind == LlmKind.OPENAI_COMPAT_CUSTOM && it.isNotBlank() }

    fun setBaseUrlFor(kind: LlmKind, url: String?) = cfg.edit().apply { if (url.isNullOrBlank()) remove("baseurl.${kind.name}") else putString("baseurl.${kind.name}", url) }.apply()

    fun visionModelFor(kind: LlmKind): String? = cfg.getString("vision.${kind.name}", null)

    fun setVisionModelFor(kind: LlmKind, model: String?) = cfg.edit().apply { if (model.isNullOrBlank()) remove("vision.${kind.name}") else putString("vision.${kind.name}", model) }.apply()

    fun apiKeyFor(kind: LlmKind): String? = keyStore.get(kind.prefId())

    fun setApiKey(kind: LlmKind, key: String) {
        if (key.isBlank()) keyStore.delete(kind.prefId()) else keyStore.set(kind.prefId(), key)
    }

    fun configFor(kind: LlmKind): LlmConfig = LlmConfig(
        kind = kind,
        apiKey = apiKeyFor(kind) ?: "",
        model = modelFor(kind),
        baseUrl = baseUrlFor(kind),
        visionModel = visionModelFor(kind),
    )

    /** 各家 AI 共用一个 client：连接池与线程池只有一份，连续调用能复用连接。 */
    private val llmHttp = com.tripreel.core.ai.defaultHttp()

    /** 未配 Key 返回 null：UI 引导去设置页，绝不吞错继续。例外：局域网自定义渠道可不带 Key。 */
    fun provider(feature: AiFeature): LlmProvider? {
        val kind = kindFor(feature)
        var key = apiKeyFor(kind) ?: ""
        if (key.isBlank()) {
            if (kind != LlmKind.OPENAI_COMPAT_CUSTOM) return null
            key = "not-needed" // 局域网 Ollama/LM Studio 不校验，占位过 Bearer 头
        }
        return createProvider(configFor(kind).copy(apiKey = key), llmHttp)
    }

    fun draftServiceOrNull(): ItineraryDraftService? =
        provider(AiFeature.DRAFT)?.let { ItineraryDraftService(it, amap, measure, repo, amapAvailable = { amapConfigured() }) }

    private val guideStore = RoomAmapCache(db.amapCacheDao())
    private val guideJobs = HashMap<String, Deferred<SpotGuide>>() // 只在主线程读写

    /**
     * 地点介绍与攻略：先读本机存的（断网也能看），没有才问 AI。没配 AI 返回 null，生成失败抛异常。
     * 生成不跟面板走：中途关掉也会写进本机，马上再点开则接着等同一次请求。只在主线程调用。
     */
    suspend fun spotGuide(stop: Stop, city: String?, refresh: Boolean): SpotGuide? {
        if (!refresh) savedGuide(stop, city)?.let { return it }
        val key = guideKey(stop, city)
        val running = guideJobs[key]
        if (running != null) return running.await()
        val llm = provider(AiFeature.GUIDE) ?: return null
        val job = appScope.async {
            generateSpotGuide(llm, stop.name, city, stop.type.name).also { guideStore.put(key, it.encode()) }
        }
        guideJobs[key] = job
        job.invokeOnCompletion { appScope.launch { guideJobs.remove(key, job) } }
        return job.await()
    }

    /** 已经存在本机的攻略；没有返回 null，不会去问 AI。 */
    suspend fun savedGuide(stop: Stop, city: String?): SpotGuide? = guideStore.get(guideKey(stop, city), Long.MAX_VALUE)?.let(SpotGuide::decode)

    private fun guideKey(stop: Stop, city: String?) = "guide-v1|${city.orEmpty()}|${stop.name}|${stop.type.name}"

    /** 删行程，连同它的订单截图。 */
    fun deleteTrip(tripId: String) {
        appScope.launch {
            val images = repo.watchBookings(tripId).first().flatMap { it.images }
            repo.deleteTrip(tripId)
            withContext(Dispatchers.IO) { BookingFiles.delete(appCtx, images) }
        }
    }

    fun sweepBookingImages() {
        appScope.launch(Dispatchers.IO) { runCatching { BookingFiles.sweep(appCtx, repo.bookingImages()) } }
    }

    companion object {
        const val KEY_AMAP = "amap"
        const val KEY_AMAP_JS = "amap_js"
        const val KEY_AMAP_JS_CODE = "amap_js_code"

        /** 本 App 曾经的默认值、现已被供应商下线的模型名。 */
        internal val RETIRED_MODELS = setOf("claude-3-5-haiku-latest", "claude-3-5-haiku-20241022")

        fun defaultModel(kind: LlmKind): String = when (kind) {
            LlmKind.DEEPSEEK -> "deepseek-chat"
            LlmKind.OPENAI -> "gpt-4o-mini"
            LlmKind.ANTHROPIC -> "claude-haiku-5-5"
            LlmKind.OPENAI_COMPAT_CUSTOM -> "qwen-plus"
        }

        fun LlmKind.prefId(): String = name.lowercase()
    }
}

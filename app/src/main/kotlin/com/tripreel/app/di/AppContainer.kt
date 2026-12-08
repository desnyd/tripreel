package com.tripreel.app.di

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.tripreel.core.ai.LlmConfig
import com.tripreel.core.ai.LlmKind
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.createProvider
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.amap.CoordTransform
import com.tripreel.core.amap.OkHttpAMapClient
import com.tripreel.core.data.db.RoomAmapCache
import com.tripreel.core.data.db.TripDatabase
import com.tripreel.core.data.pipeline.ItineraryDraftService
import com.tripreel.core.data.pipeline.RouteMeasureService
import com.tripreel.core.data.pipeline.WeatherService
import com.tripreel.core.data.repo.TripRepository
import com.tripreel.core.data.secret.AndroidKeystoreApiKeyStore
import com.tripreel.core.data.secret.ApiKeyStore
import com.tripreel.core.model.LatLng
import java.time.LocalDate

/** AI 用途（Q5：每个功能可选模型，未单独配置则回落到全局默认）。 */
enum class AiFeature { DRAFT, COPY, PACKING, CAPTION, RECEIPT }

/**
 * 手动依赖图（无 Hilt：模块边界即测试缝，ADR-0001 本地优先）。
 */
class AppContainer(app: Application) {

    val appCtx: Context = app.applicationContext

    private val db = TripDatabase.get(app)
    val repo = TripRepository(db.tripDao(), db.mediaDao(), db.packingDao(), db.cityPinDao(), db.expenseDao(), db.paymentDao())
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

    /** 领域坐标 WGS-84 → 高德/GCJ 出口（地图与导出用）。 */
    val toGcj: (LatLng) -> LatLng = { CoordTransform.wgs84ToGcj02(it) }

    val weather = WeatherService(amap, repo) { LocalDate.now().toString() }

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

    /** 未配 Key 返回 null：UI 引导去设置页，绝不吞错继续。例外：局域网自定义渠道可不带 Key。 */
    fun provider(feature: AiFeature): LlmProvider? {
        val kind = kindFor(feature)
        var key = apiKeyFor(kind) ?: ""
        if (key.isBlank()) {
            if (kind != LlmKind.OPENAI_COMPAT_CUSTOM) return null
            key = "not-needed" // 局域网 Ollama/LM Studio 不校验，占位过 Bearer 头
        }
        return createProvider(configFor(kind).copy(apiKey = key))
    }

    fun draftServiceOrNull(): ItineraryDraftService? =
        provider(AiFeature.DRAFT)?.let { ItineraryDraftService(it, amap, measure, repo, amapAvailable = { amapConfigured() }) }

    companion object {
        const val KEY_AMAP = "amap"

        fun defaultModel(kind: LlmKind): String = when (kind) {
            LlmKind.DEEPSEEK -> "deepseek-chat"
            LlmKind.OPENAI -> "gpt-4o-mini"
            LlmKind.ANTHROPIC -> "claude-3-5-haiku-latest"
            LlmKind.OPENAI_COMPAT_CUSTOM -> "qwen-plus"
        }

        fun LlmKind.prefId(): String = name.lowercase()
    }
}

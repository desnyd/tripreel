package com.tripreel.core.data.pipeline

import com.tripreel.core.ai.LlmException
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.draft.ConversionResult
import com.tripreel.core.ai.draft.ItineraryDraft
import com.tripreel.core.ai.draft.PoiResolver
import com.tripreel.core.ai.draft.ResolvedPoi
import com.tripreel.core.ai.draft.TripSkeleton
import com.tripreel.core.ai.draft.UnresolvedStop
import com.tripreel.core.ai.draft.convertDraft
import com.tripreel.core.ai.draft.toTrip
import com.tripreel.core.ai.prompt.ItineraryPrompts
import com.tripreel.core.ai.sanitizeToJson
import com.tripreel.core.amap.AMapClient
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.PaceMode
import com.tripreel.core.model.Provenance
import com.tripreel.core.model.Stop
import com.tripreel.core.model.WeatherInfo
import java.time.LocalDate
import kotlinx.serialization.json.Json

/**
 * AI 起草管线（Q7）：LLM 严格JSON → convertDraft（POI 强制校验硬闸）→ 入库 → 全段路线实测。
 */
class ItineraryDraftService(
    private val llm: LlmProvider,
    private val amap: AMapClient,
    private val measure: RouteMeasureService,
    private val store: TripStore,
    /** false = 文字版模式（无高德 Key）：跳过 POI 校验与路线实测，AI 估算里程进 notes。 */
    private val amapAvailable: () -> Boolean = { true },
) {
    data class Request(
        val tripId: String,
        val origin: String,
        val destination: String,
        val days: Int,
        val startDate: String?,
        val travelersText: String,
        val travelers: Int = 1,
        val extraPrefs: String? = null,
        val pace: PaceMode = PaceMode.Normal,
        val foodie: Boolean = false,
        val selfDriving: Boolean = false,
        val avoid: List<String> = emptyList(),
    )

    sealed interface Outcome {
        data class Success(
            val tripId: String,
            val unresolved: List<UnresolvedStop>,
            val summary: RouteMeasureService.MeasureSummary,
        ) : Outcome

        /** stage 供 UI 文案：LLM=网络/配额，PARSE=模型输出不合约定。 */
        data class Failed(val stage: String, val message: String) : Outcome
    }

    suspend fun generate(req: Request, onStage: (String) -> Unit = {}): Outcome {
      return try {
        val t0 = System.currentTimeMillis()
        onStage("联系模型（长行程要 1-3 分钟；思考型模型更久，可点取消）…")
        val sys = ItineraryPrompts.system(req.pace, req.foodie, req.selfDriving, req.avoid)
        val usr = ItineraryPrompts.user(req.origin, req.destination, req.days, req.startDate ?: "日期未定", req.travelersText, req.extraPrefs)
        val raw = try {
            llm.completeJson(
                system = sys,
                user = usr,
                onEvent = { ev -> onStage(if (ev.startsWith("已流式")) ev else "模型连接：$ev") },
            )
        } catch (e: LlmException) {
            return Outcome.Failed("LLM", e.message ?: "调用失败")
        } catch (e: Exception) {
            // 兜底：任何异常都不许冒出协程（曾经裸 IOException 直接闪退）
            return Outcome.Failed("LLM", "${e.javaClass.simpleName}: ${e.message?.take(160)}")
        }
        onStage("模型已回（${(System.currentTimeMillis() - t0) / 1000}s），解析 JSON…")
        val draft = try {
            JSON.decodeFromString<ItineraryDraft>(sanitizeToJson(raw))
        } catch (e: Exception) {
            // ADR-0004 规则3：解析失败自动重试一次（附修复指令回喂），再失败报给用户不硬猜
            onStage("输出没按约定来，自动重试一次…")
            val raw2 = try {
                llm.completeJson(
                    system = sys,
                    user = usr + "\n\n【重要】你上一次的输出解析失败：${e.message?.take(120)}。这次只输出符合约定 schema 的纯 JSON，不要解释、不要代码围栏。",
                    onEvent = { ev -> onStage(if (ev.startsWith("已流式")) ev else "模型连接：$ev") },
                )
            } catch (e2: Exception) {
                return Outcome.Failed("PARSE", "输出不是约定 JSON：${e.message?.take(100)}｜原文开头「${raw.take(160)}」")
            }
            try {
                JSON.decodeFromString<ItineraryDraft>(sanitizeToJson(raw2))
            } catch (e3: Exception) {
                return Outcome.Failed("PARSE", "重试后仍解析失败：${e3.message?.take(100)}｜原文开头「${raw2.take(160)}」")
            }
        }
        if (draft.days.isEmpty()) return Outcome.Failed("PARSE", "草稿没有任何天｜原文开头「${raw.take(160)}」")

        val amapOn = amapAvailable()
        if (amapOn) {
            onStage("高德逐站校验（${draft.days.sumOf { it.attractions.size }} 站，未命中的会红标）…")
        } else {
            onStage("未配高德 Key：生成文字版（跳过 POI 校验与实测）…")
        }
        val conv = convertDraft(draft, req.tripId, if (amapOn) amapResolver() else PoiResolver { _, _ -> null })
        store.saveAggregate(toAggregate(conv, req))
        val summary = if (amapOn) {
            onStage("逐段路线实测（段多时约 1 分钟，失败段自动估算）…")
            measure.measureTrip(store, req.tripId)
        } else {
            RouteMeasureService.MeasureSummary(0, 0, 0)
        }
        Outcome.Success(req.tripId, conv.unresolved, summary)
      } catch (e: Exception) {
        Outcome.Failed("STORE", "${e.javaClass.simpleName}: ${e.message?.take(160)}")
      }
    }

    /** 高德解析：POI 文本搜索（citylimit 优先），失败去掉城市限制再试一次。 */
    fun amapResolver(): PoiResolver = PoiResolver { query, city ->
        val hit = amap.searchPlace(query, city, limit = 1).firstOrNull()
            ?: city?.let { amap.searchPlace(query, null, limit = 1).firstOrNull() }
        hit?.let { ResolvedPoi(it.id, it.name, it.location, it.cityName) }
    }

    companion object {
        internal val JSON = Json { ignoreUnknownKeys = true }

        /** 骨架 → 聚合。Stop.id 统一加 tripId 前缀防跨行程撞号，Leg 端点同步重映射。 */
        fun toAggregate(conv: ConversionResult, req: Request): TripAggregate {
            val skeleton = conv.tripSkeleton
            val trip = skeleton.toTrip(req.tripId, req.origin, req.startDate, req.pace, req.travelers)
            val start = req.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val days = skeleton.days.map { sd ->
                Day(
                    id = "${req.tripId}-d${sd.index}",
                    tripId = req.tripId,
                    index = sd.index,
                    date = start?.plusDays((sd.index - 1).toLong())?.toString(),
                    title = sd.title,
                    city = sd.city,
                )
            }
            val dayIdOf = skeleton.days.associate { it.index to "${req.tripId}-d${it.index}" }
            val stops = skeleton.days.flatMap { sd ->
                sd.stops.map { sk ->
                    Stop(
                        id = "${req.tripId}-${sk.localId}",
                        dayId = dayIdOf.getValue(sd.index),
                        order = sk.order,
                        name = sk.name,
                        type = sk.type,
                        coord = sk.coord,
                        amapPoiId = sk.amapPoiId,
                        verified = sk.verified,
                        startMinutes = sk.startMinutes,
                        endMinutes = sk.endMinutes,
                        intro = sk.intro,
                        ticketYuan = sk.ticketYuan,
                        ticketProvenance = sk.ticketYuan?.let {
                            Provenance(source = "ai-draft", note = "AI 估价，购票前核实")
                        },
                        notes = sk.notes,
                    )
                }
            }
            val legs = skeleton.legs.map { it.copy(fromStopId = "${req.tripId}-${it.fromStopId}", toStopId = "${req.tripId}-${it.toStopId}") }
            return TripAggregate(trip, days, stops, legs)
        }
    }
}

/**
 * 抄作业候选解析（Q16）：AI 提取的 POI 逐个过校验；勾选成程由 UI 拿坐标建 Stop。
 */
class CopyPasteService(
    private val amap: AMapClient,
) {
    data class Candidate(
        val name: String,
        val city: String?,
        val why: String,
        val suggestMinutes: Int?,
        val category: String,
        val poiId: String?,
        val coord: com.tripreel.core.model.LatLng?,
    ) {
        val resolved: Boolean get() = coord != null
    }

    suspend fun resolveAll(pois: List<com.tripreel.core.ai.draft.CopyPoi>): List<Candidate> =
        pois.map { p ->
            // 无 Key/限流时逐个降级为未解析候选（UI 灰显），绝不整体失败
            val hit = runCatching {
                amap.searchPlace(p.name, p.city, limit = 1).firstOrNull()
                    ?: p.city?.let { amap.searchPlace(p.name, null, limit = 1).firstOrNull() }
            }.getOrNull()
            Candidate(p.name, p.city ?: hit?.cityName, p.why, p.suggestMinutes, p.category, hit?.id, hit?.location)
        }
}

/**
 * 无 AI 兜底切词（离线抄作业）：把笔记按标点/换行切成候选地名，宁多勿漏——
 * 高德逐点校验会把误报筛掉（resolved=false 灰显），所以召回优先于精度。
 */
object NoteSplitter {
    private val SPLIT = Regex("[\\n\\r,，。；;、！？!？→·|/｜>》]+")
    private val DAY_PREFIX = Regex("^(Day\\s*\\d+|第[一二三四五六七八九十\\d]+天|周[一二三四五六日天]|\\d{1,2}[.、)])\\s*[:：\\-]?\\s*", RegexOption.IGNORE_CASE)
    private val PAREN = Regex("[（(【\\[「《][^）)】\\]」》]*[）)】\\]」》]")
    private val DURATION_SUFFIX = Regex("(游玩|建议|逛|约|大概|停留)?\\s*\\d+(\\.\\d+)?\\s*(小时|h|H|分钟|min|天)\\s*$")
    private val SYMBOLS = Regex("[\\p{So}\\p{Sk}\\p{Cf}]")

    fun poiNames(raw: String, limit: Int = 30): List<String> {
        val out = LinkedHashSet<String>()
        raw.split(SPLIT).forEach { piece0 ->
            var p = piece0.trim()
            // 反复剥「Day1:」「1.」等前缀（可能叠加，如 "Day1 1."）
            var prev: String
            do {
                prev = p
                p = DAY_PREFIX.replace(p, "").trim()
            } while (p != prev)
            p = PAREN.replace(p, "")
            p = DURATION_SUFFIX.replace(p, "")
            p = SYMBOLS.replace(p, "")
            p = p.trim().trim('-', '—', ':', '：', ' ', '~', '～')
            // 形如 "上午 古城" 的时间头也剥掉
            p = Regex("^(上午|中午|下午|晚上|清晨|傍晚)\\s*").replace(p, "").trim()
            if (p.length in 2..25 && !Regex("^[\\d.\\s]+$").matches(p)) out.add(p)
        }
        return out.take(limit).toList()
    }
}

/**
 * 天气回填：按天所在城市拉预报（高德仅支持未来约4天，超出留空）。
 */
class WeatherService(
    private val amap: AMapClient,
    private val store: TripStore,
    private val today: () -> String,
) {
    suspend fun refresh(tripId: String): Int {
        val agg = store.loadAggregate(tripId) ?: return 0
        var patched = 0
        // P1-3 同城去重：5 天同城从 5 次请求降到 1 次（跨次调用另有 P0-2 缓存兜底）
        val memo = HashMap<String, List<com.tripreel.core.amap.WeatherDaily>?>()
        val newDays = agg.days.map { d ->
            val city = d.city ?: agg.trip.destination ?: return@map d
            if (d.date == null) return@map d
            val daily = memo.getOrPut(city) { runCatching { amap.forecast(city) }.getOrNull() }
                ?.firstOrNull { it.date == d.date } ?: return@map d
            patched++
            d.copy(weather = WeatherInfo(daily.dayWeather, daily.tempLowC, daily.tempHighC, com.tripreel.core.model.Provenance("amap-v3-weather", queriedAt = today())))
        }
        if (patched > 0) store.saveAggregate(agg.copy(days = newDays))
        return patched
    }
}

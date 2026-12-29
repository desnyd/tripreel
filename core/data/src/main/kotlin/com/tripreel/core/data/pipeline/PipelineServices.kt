package com.tripreel.core.data.pipeline

import com.tripreel.core.model.parseClock
import com.tripreel.core.model.DEFAULT_DAY_START
import com.tripreel.core.model.TransportMode
import com.tripreel.core.ai.draft.mapTravelMode
import com.tripreel.core.domain.checkup.ChinaHolidays
import com.tripreel.core.domain.leg.LegSync
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.ai.LlmException
import com.tripreel.core.ai.LlmProvider
import com.tripreel.core.ai.brief.BriefRules
import com.tripreel.core.ai.brief.CityVisit
import com.tripreel.core.ai.brief.TripBrief
import com.tripreel.core.ai.draft.ClimateDraft
import com.tripreel.core.ai.draft.ClimateQuery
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
import com.tripreel.core.amap.AmapPoi
import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.data.repo.TripStore
import com.tripreel.core.domain.poi.PoiMatch
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.PaceMode
import com.tripreel.core.model.Provenance
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TripMeta
import com.tripreel.core.model.WeatherInfo
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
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
        /** 非 null = 混合交通。 */
        val mixedNote: String? = null,
        val departTime: String = "08:00",
        val arriveBy: String = "",
        val avoid: List<String> = emptyList(),
        /** 起点与终点之间要游览/途经的城市，按游览顺序（可带每城天数）。 */
        val via: List<CityVisit> = emptyList(),
        /** 起/终点城市是否安排景点：上海→北京，上海只是出发点；玩完回上海，终点上海只是返程。 */
        val originHasStops: Boolean = false,
        val destinationHasStops: Boolean = true,
        /** 城市之间沿途顺路安排景点。 */
        val alongRoute: Boolean = false,
        /** 用户原话，随行程留档。 */
        val requirement: String? = null,
    ) {
        /**
         * 真正安排景点的城市序列（按游览顺序）。口径与需求卡摘要共用 BriefRules.visitPlan，
         * 旧调用方不传 via/开关时退化为 [目的地]，行为与单城起草一致。
         */
        val visits: List<CityVisit>
            get() = BriefRules.visitPlan(
                TripBrief(
                    origin = origin, destination = destination, via = via,
                    originHasStops = originHasStops, destinationHasStops = destinationHasStops,
                ),
            ).ifEmpty { listOf(CityVisit(destination)) }

        fun scope() = ItineraryPrompts.RouteScope(origin, destination, visits, originHasStops, destinationHasStops, alongRoute)
    }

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
        val scope = req.scope()
        val sys = ItineraryPrompts.system(req.pace, req.foodie, req.selfDriving, req.avoid, scope, req.mixedNote, req.departTime, req.arriveBy)
        val usr = ItineraryPrompts.user(req.origin, req.destination, req.days, req.startDate ?: "日期未定", req.travelersText, listOfNotNull(req.extraPrefs, holidayNote(req.startDate, req.days)).joinToString("；").ifBlank { null }, scope)
        val raw = try {
            llm.completeJson(
                system = sys,
                user = usr,
                onEvent = { ev -> onStage(if (ev.startsWith("已流式")) ev else "模型连接：$ev") },
            )
        } catch (e: CancellationException) {
            throw e // 用户点了取消：必须让取消传出去，否则会被当成「LLM 失败」弹出错误卡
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
            } catch (e2: CancellationException) {
                throw e2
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
        val conv = convertDraft(draft, req.tripId, if (amapOn) amapResolver() else PoiResolver { _, _ -> null }, req.selfDriving)
        var agg = toAggregate(conv, req)
        // 从出发地出发、最后一天到达终点，这两段路必须算进行程
        suspend fun coordOf(city: String) = if (amapOn && city.isNotBlank()) softly { amap.geocodeCity(city) }?.location else null
        agg = finishRoute(
            agg, coordOf(req.origin), coordOf(req.destination),
            draft.originTravel?.toFirst?.mode, draft.originTravel?.fromLast?.mode,
        )
        // 先实测再入库：中途取消就什么都没写，不会留下半成品行程
        val (measured, summary) = if (amapOn) {
            onStage("逐段路线实测（段多时约 1 分钟）…")
            measure.measureAll(agg)
        } else {
            agg to RouteMeasureService.MeasureSummary(0, 0, 0)
        }
        store.saveAggregate(measured)
        Outcome.Success(req.tripId, conv.unresolved, summary)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Outcome.Failed("STORE", "${e.javaClass.simpleName}: ${e.message?.take(160)}")
      }
    }

    /** 高德解析：单个地点搜索失败（限流/断网）降级为「没找到」，不拖垮整份草稿。 */
    fun amapResolver(): PoiResolver = PoiResolver { query, city -> softly { amap.findPoi(query, city) } }

    companion object {
        internal val JSON = Json { ignoreUnknownKeys = true }

        /**
         * 用户确认过的需求简报 → 起草请求。UI 不再手拼 Request：简报是唯一入口，
         * 终点为空（只填了途经城市）时取最后一个途经城市作为目的地。
         */
        fun requestFrom(tripId: String, b: TripBrief): Request = Request(
            tripId = tripId,
            origin = b.origin,
            destination = b.destination.ifBlank { b.via.lastOrNull()?.name.orEmpty() },
            days = b.days,
            startDate = b.startDate,
            travelersText = "${b.travelers}人",
            travelers = b.travelers,
            extraPrefs = b.preferences.ifBlank { null },
            pace = b.pace,
            foodie = b.foodie,
            selfDriving = b.selfDriving,
            mixedNote = b.transportNote.takeIf { b.mixedTransport },
            departTime = b.departTime,
            arriveBy = b.arriveBy,
            avoid = b.avoid,
            via = b.via,
            originHasStops = b.originHasStops,
            destinationHasStops = b.destinationHasStops,
            alongRoute = b.alongRoute,
            requirement = b.requirement,
        )

        /** 补上出发和到达两站，并按住宿、起终点重排路段。 */
        fun finishRoute(
            agg: TripAggregate, originCoord: LatLng?, destCoord: LatLng?,
            departMode: String? = null, arriveMode: String? = null,
        ): TripAggregate {
            val stops = LegSync.withEndpoints(agg.trip, agg.days, agg.stops, originCoord, destCoord)
            val byId = stops.associateBy { it.id }
            val legs = LegSync.resync(agg.days, stops, agg.legs).map { leg ->
                // 出发、到达两段以模型说的交通方式为准（飞过去/高铁回），没说才按距离猜
                val raw = when {
                    byId[leg.fromStopId]?.let(LegSync::isDeparture) == true -> departMode
                    byId[leg.toStopId]?.let(LegSync::isArrival) == true -> arriveMode
                    else -> null
                }
                val mode = raw?.let(::mapTravelMode)?.takeIf { it != TransportMode.Other }
                if (mode == null) leg else leg.copy(mode = mode)
            }
            return agg.copy(stops = stops, legs = legs)
        }

        /** 行程落在节假日时提醒模型给车程留余量。 */
        fun holidayNote(startDate: String?, days: Int): String? {
            val start = startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
            val busy = (0 until days).mapNotNull { i ->
                val f = ChinaHolidays.trafficFactor(start.plusDays(i.toLong()).toString())
                if (f > 1.0) "Day ${i + 1}×$f" else null
            }
            if (busy.isEmpty()) return null
            return "节假日易堵车，这些天的公路车程按平时乘以系数安排（${busy.joinToString("、")}），早点出发，景点别排太满"
        }

        /** 骨架 → 聚合。Stop.id 统一加 tripId 前缀防跨行程撞号，Leg 端点同步重映射。 */
        fun toAggregate(conv: ConversionResult, req: Request): TripAggregate {
            val skeleton = conv.tripSkeleton
            // 终点取用户确认的那个，而不是模型回的 destination（多城市时模型常写成「苏州杭州」之类）
            val trip = skeleton.toTrip(
                req.tripId, req.origin, req.startDate, req.pace, req.travelers,
                destination = req.destination.ifBlank { null },
                meta = TripMeta(
                    waypoints = req.via.map { it.name },
                    originHasStops = req.originHasStops,
                    destinationHasStops = req.destinationHasStops,
                    alongRoute = req.alongRoute,
                    requirement = req.requirement,
                    transportNote = req.mixedNote,
                    dayStart = parseClock(req.departTime) ?: DEFAULT_DAY_START,
                    dayEnd = parseClock(req.arriveBy),
                ),
            ).copy(transportMode = if (req.selfDriving || req.mixedNote != null) TransportMode.Car else TransportMode.HighspeedRail)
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
                        openTime = sk.openTime,
                        matchedName = sk.matchedName,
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
        /** false 且有坐标 = 疑似：默认不勾选，由用户看过命中名再决定。 */
        val confident: Boolean = false,
        val matchedName: String? = null,
        val openTime: String? = null,
    ) {
        val resolved: Boolean get() = coord != null
    }

    suspend fun resolveAll(pois: List<com.tripreel.core.ai.draft.CopyPoi>): List<Candidate> =
        pois.map { p ->
            // 无 Key/限流时逐个降级为未解析候选（UI 灰显），绝不整体失败
            val hit = softly { amap.findPoi(p.name, p.city) }
            Candidate(
                p.name, p.city ?: hit?.cityName, p.why, p.suggestMinutes, p.category, hit?.poiId, hit?.coord,
                confident = hit?.confident == true, matchedName = hit?.label,
                openTime = hit?.takeIf { it.confident }?.openTime,
            )
        }
}

/** 找地点：先限定城市，没有再放开全国；前几条里优先取名称和城市都对得上的，否则取第一条并标为疑似。 */
internal suspend fun AMapClient.findPoi(name: String, city: String?): ResolvedPoi? {
    val hits = searchPlace(name, city, limit = 5).ifEmpty { if (city == null) emptyList() else searchPlace(name, null, limit = 5) }
    fun ok(p: AmapPoi) = PoiMatch.confident(name, city, p.name, p.cityName, p.adName)
    val hit = hits.firstOrNull(::ok) ?: hits.firstOrNull() ?: return null
    return ResolvedPoi(hit.id, hit.name, hit.location, hit.cityName, confident = ok(hit), openTime = hit.openTime)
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
 * 失败降级为 null，但绝不吞协程取消：runCatching 会把 CancellationException 当普通失败吃掉，
 * 用户退出页面/点取消后协程还会继续发请求、写库。
 */
internal suspend inline fun <T> softly(block: () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

/**
 * 天气回填：高德预报（真实，仅覆盖未来约 4 天）优先；窗口外的日期若配了 AI，补「气候参考」
 * （典型气温，非预报，Provenance=ai-climate，界面/路书必须标注）。进入高德窗口后真实预报会自动顶替气候参考。
 * 只定向写 days / trip.meta，不碰站点与路段——回填期间用户可能正在拖拽编辑。
 */
class WeatherService(
    private val amap: AMapClient,
    private val store: TripStore,
    /** 气候参考提供者；null = 未配 AI。返回 null = 调用失败（静默跳过：天气是增强项不是必需项）。 */
    private val climate: (suspend (List<ClimateQuery>) -> ClimateDraft?)? = null,
    /** false = 无高德 Key：不发任何高德请求，只走气候参考。 */
    private val amapAvailable: () -> Boolean = { true },
    private val today: () -> String,
) {
    data class Result(val forecast: Int, val climate: Int) {
        val total: Int get() = forecast + climate
    }

    suspend fun refresh(tripId: String): Int = refreshDetailed(tripId).total

    suspend fun refreshDetailed(tripId: String): Result {
        val agg = store.loadAggregate(tripId) ?: return Result(0, 0)
        val now = today()
        val changed = LinkedHashMap<String, Day>()

        // ① 高德预报。同城去重：5 天同城 = 1 次请求（跨次调用另有响应缓存兜底）
        var forecast = 0
        if (amapAvailable()) {
            val memo = HashMap<String, List<com.tripreel.core.amap.WeatherDaily>?>()
            for (d in agg.days) {
                val city = d.city ?: agg.trip.destination ?: continue
                val date = d.date ?: continue
                val daily = memo.getOrPut(city) { softly { amap.forecast(city) } }
                    ?.firstOrNull { it.date == date } ?: continue
                changed[d.id] = d.copy(
                    weather = WeatherInfo(daily.dayWeather, daily.tempLowC, daily.tempHighC, Provenance("amap-v3-weather", queriedAt = now)),
                )
                forecast++
            }
        }

        // ② 气候参考：只补「今天及以后、仍没有任何天气」的天；已有气候参考的不重复烧 token
        var climateFilled = 0
        var notes: List<String> = emptyList()
        val provider = climate
        if (provider != null) {
            val need = agg.days.filter { d ->
                val date = d.date
                d.id !in changed && d.weather == null && date != null && date >= now &&
                    (d.city ?: agg.trip.destination) != null
            }
            val queries = need.map { ClimateQuery((it.city ?: agg.trip.destination)!!, it.date!!) }
                .distinct().take(MAX_CLIMATE_QUERIES)
            if (queries.isNotEmpty()) {
                val draft = softly { provider(queries) }
                if (draft != null) {
                    val byKey = draft.days.associateBy { it.city to it.date }
                    for (d in need) {
                        val e = byKey[(d.city ?: agg.trip.destination)!! to d.date!!] ?: continue
                        if (e.text.isBlank() && e.low == null && e.high == null) continue // 模型没把握就别硬写
                        changed[d.id] = d.copy(
                            weather = WeatherInfo(
                                e.text.ifBlank { "—" }, e.low, e.high,
                                Provenance(WeatherInfo.CLIMATE_SOURCE, queriedAt = now, note = "典型气候，非实时预报"),
                            ),
                        )
                        climateFilled++
                    }
                    notes = draft.notes.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_CLIMATE_NOTES)
                }
            }
        }

        if (changed.isNotEmpty()) store.updateDayWeather(tripId, changed.values.toList())
        if (notes.isNotEmpty() && notes != agg.trip.meta.climateNotes) {
            store.updateTripMeta(tripId, agg.trip.meta.copy(climateNotes = notes))
        }
        return Result(forecast, climateFilled)
    }

    private companion object {
        const val MAX_CLIMATE_QUERIES = 40
        const val MAX_CLIMATE_NOTES = 4
    }
}

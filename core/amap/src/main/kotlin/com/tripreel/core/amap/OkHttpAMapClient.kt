package com.tripreel.core.amap

import com.tripreel.core.model.LatLng
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 高德 Web 服务 API 客户端（v3 端点族，用户 BYO Key）。
 * 出参在边界处统一 GCJ-02 → WGS-84（ADR-0002）；数字全部来自高德并保留原始字符串供 Provenance。
 * 沙箱 443 封锁 → 本模块只能做 fixture 级测试，联调必须真机/正常网络。
 *
 * 个人 Key 并发 QPS 只有 2-3（CUQPS_HAS_EXCEEDED_THE_LIMIT=10021），而起草/实测是逐站循环调用。
 * 这里做全局节流（任意两次请求间隔 ≥[minIntervalMs]）+ 限流类错误自动退避重试，
 * 所有调用方（POI 校验/路线实测/抄作业/天气）统一受益，不必各自 sleep。
 */
class OkHttpAMapClient(
    private val http: OkHttpClient = OkHttpClient(),
    private val keyProvider: () -> String,
    private val baseUrl: String = "https://restapi.amap.com",
    private val minIntervalMs: Long = 400,
    private val qpsRetries: Int = 2,
    private val imageIntervalMs: Long = 200,
    private val cache: AmapCache? = null,
) : AMapClient {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    // P1-3 分道节流：配额类（POI/地理编码/路线）与图片类（静态图/天气，独立配额服务）互不排队
    private val gateQuota = kotlinx.coroutines.sync.Mutex()
    private var lastQuotaAt = 0L
    private val gateImage = kotlinx.coroutines.sync.Mutex()
    private var lastImageAt = 0L

    override suspend fun searchPlace(keywords: String, city: String?, types: String?, limit: Int): List<AmapPoi> {
        val params = mutableMapOf(
            "keywords" to keywords,
            "offset" to limit.toString(),
            "page" to "1",
            // business.open_time 只在 extensions=all 返回（营业时间体检 B7）
            "extensions" to "all",
        )
        if (!city.isNullOrBlank()) {
            params["city"] = city
            params["citylimit"] = "true"
        }
        if (!types.isNullOrBlank()) params["types"] = types
        val root = get("/v3/place/text", params)
        return parsePlaceResponse(json, root)
    }

    override suspend fun searchNearby(center: LatLng, keywords: String?, types: String?, radiusM: Int, limit: Int): List<AmapPoi> {
        val gcj = CoordTransform.wgs84ToGcj02(center)
        val params = buildMap {
            put("location", "${fmt6(gcj.lng)},${fmt6(gcj.lat)}") // 高德要求小数不超过 6 位
            put("radius", radiusM.toString())
            put("sortrule", "distance")
            put("offset", limit.toString())
            put("page", "1")
            put("extensions", "all")
            if (!keywords.isNullOrBlank()) put("keywords", keywords)
            if (!types.isNullOrBlank()) put("types", types)
        }
        return parsePlaceResponse(json, get("/v3/place/around", params, cached = false))
    }

    /** POI 搜索优先、地理编码兜底（旧项目 geocoder.py 实战顺序）。 */
    override suspend fun resolvePoint(name: String, city: String?): LatLng? {
        searchPlace(name, city, limit = 1).firstOrNull()?.let { return it.location }
        val root = get("/v3/geocode/geo", mutableMapOf("address" to name).apply { if (!city.isNullOrBlank()) put("city", city) })
        return parseGeocodeResponse(json, root)
    }

    override suspend fun routeDriving(origin: LatLng, destination: LatLng, strategy: String): RouteResult {
        val root = get(
            "/v3/direction/driving",
            mapOf(
                "origin" to gcjParam(origin),
                "destination" to gcjParam(destination),
                "strategy" to strategy,
                "extensions" to "base",
            ),
        )
        return parseDrivingResponse(json, root)
    }

    override suspend fun routeWalking(origin: LatLng, destination: LatLng): RouteResult {
        val root = get(
            "/v3/direction/walking",
            mapOf("origin" to gcjParam(origin), "destination" to gcjParam(destination)),
        )
        return parseWalkingResponse(json, root)
    }

    /** 公交/地铁换乘实测（v3 transit/integrated，strategy=0 最快捷）。city1/city2 必须城市名或 adcode。 */
    override suspend fun routeTransit(origin: LatLng, destination: LatLng, city1: String, city2: String): RouteResult {
        val root = get(
            "/v3/direction/transit/integrated",
            mapOf(
                "origin" to gcjParam(origin),
                "destination" to gcjParam(destination),
                "city1" to city1,
                "city2" to city2,
                "strategy" to "0",
            ),
        )
        return parseTransitResponse(json, root)
    }

    /** city 传城市名或 adcode；type=all 逐日预报（最多 4 天）。 */
    override suspend fun forecast(city: String): List<WeatherDaily> {
        val root = get("/v3/weather/weatherInfo", mapOf("city" to city, "extensions" to "all"))
        return parseForecastResponse(json, root)
    }

    /** 城市级地理编码：POI 搜索优先（对"自治州/盟"等别名更稳），地理编码补省份。 */
    override suspend fun geocodeCity(name: String): AmapCityGeo? {
        val root = get("/v3/geocode/geo", mutableMapOf("address" to name))
        parseGeocodeCity(json, root)?.let { return it }
        val poi = searchPlace(name, limit = 1).firstOrNull() ?: return null
        val cn = poi.cityName.orEmpty()
        return AmapCityGeo(province = cn, city = cn.ifBlank { poi.name }, location = poi.location)
    }

    /**
     * 高德静态地图 PNG（路书地图版，Q13 增强）。center/markers/paths 均为 GCJ-02。
     * 成功返回图片字节；业务失败返回 null（导出不应被单日瓦片失败卡死，调用方降级文字版）。
     */
    override suspend fun staticMapPng(centerGcj: LatLng, zoom: Int, markers: List<String>, paths: List<String>, size: String): ByteArray? {
        val params = buildMap {
            put("location", "${fmt6(centerGcj.lng)},${fmt6(centerGcj.lat)}")
            put("zoom", zoom.coerceIn(3, 17).toString())
            put("size", size)
            if (markers.isNotEmpty()) put("markers", markers.joinToString("|"))
            if (paths.isNotEmpty()) put("paths", paths.joinToString("|"))
        }
        // P0-2：静态图按 base64 缓存（同一天行程重导出零请求；base64 只存缓存层，不暴露 Key）
        val c = cache
        val ck = c?.let { AmapCachePolicy.keyFor("/v3/staticmap", params) }
        if (c != null && ck != null) {
            c.get(ck, AmapCachePolicy.maxAgeMs("/v3/staticmap"))?.let { hit ->
                runCatching { java.util.Base64.getDecoder().decode(hit) }.getOrNull()?.let { return it }
            }
        }
        var attempt = 0
        while (true) {
            throttle(laneOf("/v3/staticmap"))
            val bytes = rawGetBytes("/v3/staticmap", params)
            // 高德出错时返回 JSON 而非图片：嗅探开头
            val head = String(bytes, 0, minOf(bytes.size, 64), Charsets.ISO_8859_1).trimStart()
            if (head.startsWith("{")) {
                val code = INFOCODE_REGEX.find(head)?.groupValues?.get(1) ?: "0"
                if (code in RETRYABLE_CODES && attempt < qpsRetries) {
                    attempt++
                    kotlinx.coroutines.delay(1200L * attempt)
                    continue
                }
                return null
            }
            if (c != null && ck != null) {
                runCatching { c.put(ck, java.util.Base64.getEncoder().encodeToString(bytes)) }
            }
            return bytes
        }
    }

    private fun gcjParam(wgs: LatLng): String {
        val gcj = CoordTransform.wgs84ToGcj02(wgs)
        return "${gcj.lng},${gcj.lat}"
    }

    private suspend fun get(path: String, params: Map<String, String>, cached: Boolean = true): String {
        // P0-2：幂等 GET 先查缓存（业务错误体不入缓存，命中侧再防一手）
        val c = cache.takeIf { cached }
        val ck = c?.let { AmapCachePolicy.keyFor(path, params) }
        if (c != null && ck != null) {
            c.get(ck, AmapCachePolicy.maxAgeMs(path))?.let { hit ->
                if (STATUS_REGEX.find(hit)?.groupValues?.get(1) != "0") return hit
            }
        }
        var attempt = 0
        while (true) {
            throttle(laneOf(path))
            val body = rawGet(path, params)
            // 高德 HTTP 200 + status=0 也算业务错误
            val status = STATUS_REGEX.find(body)?.groupValues?.get(1)
            if (status == "0") {
                val info = INFO_REGEX.find(body)?.groupValues?.get(1) ?: "unknown"
                val code = INFOCODE_REGEX.find(body)?.groupValues?.get(1) ?: "0"
                if (code in RETRYABLE_CODES && attempt < qpsRetries) {
                    attempt++
                    kotlinx.coroutines.delay(1200L * attempt) // 1.2s / 2.4s 退避
                    continue
                }
                throw AMapException("0", info, code)
            }
            if (c != null && ck != null) {
                runCatching { c.put(ck, body) }
            }
            return body
        }
    }

    /** 天气/静态图走独立配额道，其余（POI/地理编码/路线）走配额道。 */
    private fun laneOf(path: String): Boolean = path.contains("/weather") || path.contains("/staticmap")

    /** 道内串行节流：Mutex 跨 delay 持有，天然把逐站循环压到 QPS 限额内。 */
    private suspend fun throttle(isImageLane: Boolean) {
        if (isImageLane) {
            gateImage.withLock {
                val wait = lastImageAt + imageIntervalMs - System.currentTimeMillis()
                if (wait > 0) kotlinx.coroutines.delay(wait)
                lastImageAt = System.currentTimeMillis()
            }
        } else {
            gateQuota.withLock {
                val wait = lastQuotaAt + minIntervalMs - System.currentTimeMillis()
                if (wait > 0) kotlinx.coroutines.delay(wait)
                lastQuotaAt = System.currentTimeMillis()
            }
        }
    }

    private suspend fun rawGet(path: String, params: Map<String, String>): String {
        val urlBuilder = (baseUrl + path).toHttpUrl().newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        urlBuilder.addQueryParameter("key", keyProvider())
        val request = Request.Builder().url(urlBuilder.build()).get().build()
        return http.await(request)
    }

    private suspend fun rawGetBytes(path: String, params: Map<String, String>): ByteArray {
        val urlBuilder = (baseUrl + path).toHttpUrl().newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        urlBuilder.addQueryParameter("key", keyProvider())
        val request = Request.Builder().url(urlBuilder.build()).get().build()
        return http.awaitBytes(request)
    }

    private fun fmt6(v: Double): String = String.format(java.util.Locale.US, "%.6f", v)

    companion object {
        private val STATUS_REGEX = Regex("\"status\"\\s*:\\s*\"?([01])\"?")
        private val INFO_REGEX = Regex("\"info\"\\s*:\\s*\"([^\"]*)\"")
        private val INFOCODE_REGEX = Regex("\"infocode\"\\s*:\\s*\"?([0-9]+)\"?")

        /**
         * 只重试「过一会儿就好」的：10004 分钟内过频、10014/10019/10020/10021 QPS 超限。
         * 10003/10044 是当日配额用尽，重试只会白等，直接报给用户。
         */
        val RETRYABLE_CODES: Set<String> = setOf("10004", "10014", "10019", "10020", "10021")
    }
}

interface AMapClient {
    suspend fun searchPlace(keywords: String, city: String? = null, types: String? = null, limit: Int = 10): List<AmapPoi>
    suspend fun resolvePoint(name: String, city: String? = null): LatLng?

    /** 周边搜索，由近到远；只实时查，不缓存。types 用高德分类码，多个以 | 分隔。 */
    suspend fun searchNearby(center: LatLng, keywords: String? = null, types: String? = null, radiusM: Int = 3000, limit: Int = 20): List<AmapPoi> =
        throw AMapException("0", "NEARBY_UNSUPPORTED", "0")

    suspend fun routeDriving(origin: LatLng, destination: LatLng, strategy: String = "10"): RouteResult
    suspend fun routeWalking(origin: LatLng, destination: LatLng): RouteResult
    suspend fun forecast(city: String): List<WeatherDaily>

    /** 静态地图 PNG（路书地图版）。center/markers/paths 为 GCJ-02；null = 不支持或失败。 */
    suspend fun staticMapPng(centerGcj: LatLng, zoom: Int, markers: List<String>, paths: List<String>, size: String = "1024*600"): ByteArray? = null

    /** 城市级地理编码（带省份，足迹屏用）。默认 null=不支持。坐标已转 WGS-84。 */
    suspend fun geocodeCity(name: String): AmapCityGeo? = null

    /** 公交/地铁换乘实测。city1/city2 城市名或 adcode（API 硬性要求）。默认不支持=抛异常，调用方须兜底估算。 */
    suspend fun routeTransit(origin: LatLng, destination: LatLng, city1: String, city2: String): RouteResult =
        throw AMapException("0", "TRANSIT_UNSUPPORTED", "0")
}

/** 地理编码结果（省/市/坐标 WGS-84）。 */
data class AmapCityGeo(
    val province: String,
    val city: String,
    val location: LatLng,
)

private suspend fun OkHttpClient.awaitBytes(request: Request): ByteArray =
    suspendCancellableCoroutine { cont ->
        val call = newCall(request)
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isCancelled) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        try {
                            val body = resp.body?.bytes() ?: ByteArray(0)
                            if (!resp.isSuccessful) {
                                cont.resumeWithException(IOException("HTTP ${resp.code} from amap"))
                            } else {
                                cont.resume(body)
                            }
                        } catch (e: Exception) {
                            cont.resumeWithException(e)
                        }
                    }
                }
            },
        )
        cont.invokeOnCancellation { call.cancel() }
    }

private suspend fun OkHttpClient.await(request: Request): String =
    suspendCancellableCoroutine { cont ->
        val call = newCall(request)
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isCancelled) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        try {
                            val body = resp.body?.string() ?: ""
                            if (!resp.isSuccessful) {
                                cont.resumeWithException(IOException("HTTP ${resp.code} from amap"))
                            } else {
                                cont.resume(body)
                            }
                        } catch (e: Exception) {
                            cont.resumeWithException(e)
                        }
                    }
                }
            },
        )
        cont.invokeOnCancellation { call.cancel() }
    }

// ---------- DTO（仅本模块内部，对外一律转上面的干净模型）
// 高德空值返回 [] 的怪癖 → 字符串字段全部走 LenientString/LenientStringOrNull ----------

@Serializable
internal class PlaceRoot {
    @SerialName("pois") val pois: List<PlacePoiDto> = emptyList()
}

@Serializable
internal class PlacePoiDto {
    @SerialName("id") @Serializable(with = LenientString::class) val id: String = ""
    @SerialName("name") @Serializable(with = LenientString::class) val name: String = ""
    @SerialName("location") @Serializable(with = LenientString::class) val location: String = ""
    @SerialName("type") @Serializable(with = LenientStringOrNull::class) val type: String? = null
    @SerialName("cityname") @Serializable(with = LenientStringOrNull::class) val cityname: String? = null
    @SerialName("adname") @Serializable(with = LenientStringOrNull::class) val adname: String? = null
    @SerialName("address") @Serializable(with = LenientStringOrNull::class) val address: String? = null
    @SerialName("distance") @Serializable(with = LenientStringOrNull::class) val distance: String? = null
    @SerialName("tel") @Serializable(with = LenientStringOrNull::class) val tel: String? = null
    @SerialName("biz_ext") val bizExt: BizExtDto? = null
    // business 本身可能是 []（高德脏字段），用 JsonElement 手工取 open_time，避免对象解码炸
    @SerialName("business") val business: kotlinx.serialization.json.JsonElement? = null
}

@Serializable
internal class BizExtDto {
    @SerialName("rating") @Serializable(with = LenientStringOrNull::class) val rating: String? = null
    @SerialName("cost") @Serializable(with = LenientStringOrNull::class) val cost: String? = null
}

@Serializable
internal class GeoRoot {
    @SerialName("geocodes") val geocodes: List<GeoCodeDto> = emptyList()
}

@Serializable
internal class GeoCodeDto {
    @SerialName("location") @Serializable(with = LenientString::class) val location: String = ""
    @SerialName("province") @Serializable(with = LenientString::class) val province: String = ""
    @SerialName("city") @Serializable(with = LenientString::class) val city: String = ""
}

@Serializable
internal class DrivingRoot {
    @SerialName("route") val route: RouteDto? = null
}

@Serializable
internal class RouteDto {
    @SerialName("paths") val paths: List<PathDto> = emptyList()
}

@Serializable
internal class PathDto {
    @SerialName("distance") @Serializable(with = LenientString::class) val distance: String = "0"
    @SerialName("duration") @Serializable(with = LenientString::class) val duration: String = "0"
    @SerialName("strategy") @Serializable(with = LenientStringOrNull::class) val strategy: String? = null
    @SerialName("steps") val steps: List<StepDto> = emptyList()
}

@Serializable
internal class StepDto {
    @SerialName("polyline") @Serializable(with = LenientString::class) val polyline: String = ""
}

@Serializable
internal class TransitRoot {
    @SerialName("route") val route: TransitRouteDto? = null
}

@Serializable
internal class TransitRouteDto {
    @SerialName("transits") val transits: List<TransitDto> = emptyList()
}

@Serializable
internal class TransitDto {
    @SerialName("distance") @Serializable(with = LenientString::class) val distance: String = "0"
    @SerialName("duration") @Serializable(with = LenientString::class) val duration: String = ""
    @SerialName("cost") @Serializable(with = LenientStringOrNull::class) val cost: String? = null
    @SerialName("segments") val segments: List<TransitSegDto> = emptyList()
}

@Serializable
internal class TransitSegDto {
    @SerialName("walking") val walking: TransitWalkDto? = null
    @SerialName("bus") val bus: TransitBusDto? = null
    @SerialName("railway") val railway: TransitRailwayDto? = null
}

@Serializable
internal class TransitWalkDto {
    @SerialName("distance") @Serializable(with = LenientString::class) val distance: String = "0"
    @SerialName("polyline") @Serializable(with = LenientString::class) val polyline: String = ""
}

@Serializable
internal class TransitBusDto {
    @SerialName("buslines") val buslines: List<TransitBusLineDto> = emptyList()
}

@Serializable
internal class TransitBusLineDto {
    @SerialName("name") @Serializable(with = LenientString::class) val name: String = ""
    @SerialName("distance") @Serializable(with = LenientString::class) val distance: String = "0"
    @SerialName("duration") @Serializable(with = LenientString::class) val duration: String = ""
    @SerialName("polyline") @Serializable(with = LenientString::class) val polyline: String = ""
}

@Serializable
internal class TransitRailwayDto {
    @SerialName("name") @Serializable(with = LenientString::class) val name: String = ""
    @SerialName("distance") @Serializable(with = LenientString::class) val distance: String = "0"
    @SerialName("time") @Serializable(with = LenientString::class) val time: String = ""
    @SerialName("polyline") @Serializable(with = LenientString::class) val polyline: String = ""
}

@Serializable
internal class ForecastRoot {
    @SerialName("forecasts") val forecasts: List<ForecastDto> = emptyList()
}

@Serializable
internal class ForecastDto {
    @SerialName("casts") val casts: List<CastDto> = emptyList()
}

@Serializable
internal class CastDto {
    @SerialName("date") @Serializable(with = LenientString::class) val date: String = ""
    @SerialName("dayweather") @Serializable(with = LenientString::class) val dayWeather: String = ""
    @SerialName("nightweather") @Serializable(with = LenientString::class) val nightWeather: String = ""
    @SerialName("tempmin") @Serializable(with = LenientString::class) val tempMin: String = ""
    @SerialName("tempmax") @Serializable(with = LenientString::class) val tempMax: String = ""
}

// ---------- 解析函数（internal 供 fixture 单测）----------

internal fun parsePlaceResponse(json: Json, body: String): List<AmapPoi> {
    val root = json.decodeFromString(PlaceRoot.serializer(), body)
    return root.pois.mapNotNull { dto ->
        val lnglat = dto.location.split(',')
        if (lnglat.size != 2) return@mapNotNull null
        val lng = lnglat[0].toDoubleOrNull() ?: return@mapNotNull null
        val lat = lnglat[1].toDoubleOrNull() ?: return@mapNotNull null
        AmapPoi(
            id = dto.id,
            name = dto.name,
            location = CoordTransform.gcj02ToWgs84(LatLng(lat, lng)),
            type = dto.type,
            cityName = dto.cityname,
            adName = dto.adname,
            address = dto.address,
            rating = dto.bizExt?.rating?.toDoubleOrNull()?.takeIf { it > 0 },
            avgPrice = dto.bizExt?.cost?.toDoubleOrNull()?.takeIf { it > 0 },
            openTime = (dto.business as? kotlinx.serialization.json.JsonObject)
                ?.get("open_time")
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                ?.takeIf { it.isNotBlank() },
            distanceM = dto.distance?.toDoubleOrNull()?.toInt(),
            tel = dto.tel?.substringBefore(';')?.takeIf { it.isNotBlank() },
        )
    }
}

internal fun parseGeocodeResponse(json: Json, body: String): LatLng? {
    val root = json.decodeFromString(GeoRoot.serializer(), body)
    val loc = root.geocodes.firstOrNull()?.location ?: return null
    val parts = loc.split(',')
    if (parts.size != 2) return null
    val lng = parts[0].toDoubleOrNull() ?: return null
    val lat = parts[1].toDoubleOrNull() ?: return null
    return CoordTransform.gcj02ToWgs84(LatLng(lat, lng))
}

/** 地理编码带省份（足迹屏点亮省/市用）。 */
internal fun parseGeocodeCity(json: Json, body: String): AmapCityGeo? {
    val root = json.decodeFromString(GeoRoot.serializer(), body)
    val dto = root.geocodes.firstOrNull() ?: return null
    val parts = dto.location.split(',')
    if (parts.size != 2) return null
    val lng = parts[0].toDoubleOrNull() ?: return null
    val lat = parts[1].toDoubleOrNull() ?: return null
    return AmapCityGeo(
        province = dto.province,
        city = dto.city.ifBlank { dto.province },
        location = CoordTransform.gcj02ToWgs84(LatLng(lat, lng)),
    )
}

internal fun parseDrivingResponse(json: Json, body: String): RouteResult {
    val root = json.decodeFromString(DrivingRoot.serializer(), body)
    val path = root.route?.paths?.firstOrNull() ?: throw AMapException("1", "EMPTY_PATH", "0")
    return RouteResult(
        distanceKm = path.distance.toDoubleOrNull()?.div(1000) ?: 0.0,
        durationMin = path.duration.toDoubleOrNull()?.div(60) ?: 0.0,
        polyline = parsePolyline(path.steps.joinToString(";") { it.polyline }),
        strategy = path.strategy,
    )
}

internal fun parseWalkingResponse(json: Json, body: String): RouteResult {
    val root = json.decodeFromString(DrivingRoot.serializer(), body)
    val path = root.route?.paths?.firstOrNull() ?: throw AMapException("1", "EMPTY_PATH", "0")
    return RouteResult(
        distanceKm = path.distance.toDoubleOrNull()?.div(1000) ?: 0.0,
        durationMin = path.duration.toDoubleOrNull()?.div(60) ?: 0.0,
        polyline = parsePolyline(path.steps.joinToString(";") { it.polyline }),
        strategy = "walking",
    )
}

/** 公交换乘方案解析：总里程/总时长（缺失时按步行 4.8km/h + 各段公交时长折算）/分段折线串接。 */
internal fun parseTransitResponse(json: Json, body: String): RouteResult {
    val root = json.decodeFromString(TransitRoot.serializer(), body)
    val transit = root.route?.transits?.firstOrNull() ?: throw AMapException("1", "EMPTY_TRANSIT", "0")
    val declaredMin = transit.duration.toDoubleOrNull()?.div(60) ?: 0.0
    var fallbackMin = 0.0
    val polylineParts = ArrayList<String>()
    for (seg in transit.segments) {
        seg.walking?.let { w ->
            if (w.polyline.isNotBlank()) polylineParts += w.polyline
            fallbackMin += (w.distance.toDoubleOrNull() ?: 0.0) / 1000.0 / 4.8 * 60.0
        }
        seg.railway?.let { r ->
            if (r.polyline.isNotBlank()) polylineParts += r.polyline
            fallbackMin += (r.time.toDoubleOrNull() ?: 0.0) / 60.0
        }
        for (line in seg.bus?.buslines.orEmpty()) {
            if (line.polyline.isNotBlank()) polylineParts += line.polyline
            fallbackMin += (line.duration.toDoubleOrNull() ?: 0.0) / 60.0
        }
    }
    return RouteResult(
        distanceKm = transit.distance.toDoubleOrNull()?.div(1000) ?: 0.0,
        durationMin = if (declaredMin > 0.0) declaredMin else fallbackMin,
        polyline = parsePolyline(polylineParts.joinToString(";")),
        strategy = "transit",
    )
}

internal fun parseForecastResponse(json: Json, body: String): List<WeatherDaily> {    val root = json.decodeFromString(ForecastRoot.serializer(), body)
    return root.forecasts.firstOrNull()?.casts?.map { c ->
        WeatherDaily(
            date = c.date,
            dayWeather = c.dayWeather,
            nightWeather = c.nightWeather,
            tempLowC = c.tempMin.toIntOrNull(),
            tempHighC = c.tempMax.toIntOrNull(),
        )
    } ?: emptyList()
}

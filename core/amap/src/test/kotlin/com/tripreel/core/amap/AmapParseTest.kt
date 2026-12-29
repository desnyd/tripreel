package com.tripreel.core.amap

import com.tripreel.core.model.LatLng
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 高德响应 fixture 级解析测试（真机联调另做，沙箱 443 封锁）。 */
class AmapParseTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `place response parses with biz_ext and coord conversion`() {
        val body = """
        {"status":"1","pois":[
          {"id":"B001","name":"丽江古城","location":"100.233026,26.917052","type":"风景名胜","cityname":"丽江市","adname":"古城区","address":"民主路1号",
           "biz_ext":{"rating":"4.7","cost":"[]"},"business":{"open_time":"08:00-18:00"}},
          {"id":"B002","name":"某餐馆","location":"100.24,26.92","biz_ext":{"rating":"4.2","cost":"65.00"}}
        ]}
        """.trimIndent()
        val pois = parsePlaceResponse(json, body)
        assertEquals(2, pois.size)
        val lj = pois[0]
        assertEquals("丽江古城", lj.name)
        assertEquals(4.7, lj.rating!!, 1e-9)
        assertEquals("08:00-18:00", lj.openTime)
        // GCJ→WGS 偏移量级应在 0~0.01° 之间（方向随地理位置变化，云南境内经度偏移可为负）
        assertTrue(Math.abs(lj.location.lng - 100.233026) < 0.01)
        assertTrue(Math.abs(lj.location.lat - 26.917052) < 0.01)
        assertTrue(lj.location != com.tripreel.core.model.LatLng(26.917052, 100.233026))
        assertNull(lj.avgPrice) // "[]" 脏数据 → null
        assertEquals(65.0, pois[1].avgPrice!!, 1e-9)
    }

    @Test
    fun `place response survives empty-array fields amap quirk`() {
        // 真机事故（用户报）：biz_ext.cost 是真空数组 [] 不是字符串——address/cityname/type 同坑
        val body = """
        {"status":"1","pois":[
          {"id":"B0K","name":"测试店","location":"100.233026,26.917052","type":[],"cityname":[],"adname":[],"address":[],
           "biz_ext":{"rating":[],"cost":[]},"business":[]}
        ]}
        """.trimIndent()
        val pois = parsePlaceResponse(json, body)
        assertEquals(1, pois.size)
        assertNull(pois[0].rating)
        assertNull(pois[0].avgPrice)
        assertNull(pois[0].address)
        assertNull(pois[0].cityName)
        assertNull(pois[0].openTime)
        assertEquals("测试店", pois[0].name)
    }

    @Test
    fun `geocode response parses first result`() {
        val body = """{"status":"1","geocodes":[{"location":"116.397428,39.90923"},{"location":"1,1"}]}"""
        val p = parseGeocodeResponse(json, body)!!
        assertTrue(p.lat in 39.900..39.915)
    }

    @Test
    fun `nearby response carries distance and first phone`() {
        val body = """
        {"status":"1","pois":[
          {"id":"B1","name":"老街面馆","location":"100.23,26.91","type":"餐饮服务;中餐厅","distance":"180","tel":"0888-123;0888-456",
           "biz_ext":{"rating":"4.6","cost":"32.00"}},
          {"id":"B2","name":"公共厕所","location":"100.24,26.91","distance":"260","tel":[],"biz_ext":{"rating":[],"cost":[]}}
        ]}
        """.trimIndent()
        val (a, b) = parsePlaceResponse(json, body)
        assertEquals(180, a.distanceM)
        assertEquals("0888-123", a.tel)
        assertEquals(4.6, a.rating)
        assertEquals(null, b.tel)
        assertEquals(null, b.rating)
    }

    @Test
    fun `driving response aggregates distance duration and polyline`() {
        val body = """
        {"status":"1","route":{"paths":[
          {"distance":"643083.62","duration":"24120","strategy":"速度最快优先,避免收费",
           "steps":[{"polyline":"100.23,26.91;100.24,26.92"},{"polyline":"100.25,26.93"}]}
        ]}}
        """.trimIndent()
        val r = parseDrivingResponse(json, body)
        assertEquals(643.08362, r.distanceKm, 1e-6)
        assertEquals(402.0, r.durationMin, 1e-6)
        assertEquals(3, r.polyline.size)
        assertEquals("速度最快优先,避免收费", r.strategy)
    }

    @Test
    fun `transit response parses distance duration and stitched polyline`() {
        val body = """
        {"status":"1","route":{"transits":[
          {"distance":"12345","duration":"2580","cost":"6",
           "segments":[
             {"walking":{"distance":"800","polyline":"120.1,30.1;120.11,30.11"}},
             {"bus":{"buslines":[{"name":"地铁1号线","distance":"9000","duration":"1500","polyline":"120.12,30.12;120.13,30.13"}]}}
           ]},
          {"distance":"99999"}
        ]}}
        """.trimIndent()
        val r = parseTransitResponse(json, body)
        assertEquals(12.345, r.distanceKm, 1e-6)
        assertEquals(43.0, r.durationMin, 1e-6) // 2580s = 43min（取首方案，非第二条）
        assertEquals(4, r.polyline.size) // walking 2 点 + busline 2 点串接
        assertEquals("transit", r.strategy)
    }

    @Test
    fun `transit duration falls back to segment sums when missing`() {
        val body = """
        {"status":"1","route":{"transits":[
          {"distance":"9800","duration":"",
           "segments":[{"walking":{"distance":"1200","polyline":""},
                        "bus":{"buslines":[{"name":"公交7路","distance":"8600","duration":"1620","polyline":""}]}}]}
        ]}}
        """.trimIndent()
        val r = parseTransitResponse(json, body)
        // 步行 1.2km @4.8km/h = 15min + 公交 1620s = 27min → 42min
        assertEquals(42.0, r.durationMin, 1e-6)
        assertTrue(r.polyline.isEmpty())
    }

    @Test
    fun `forecast response parses casts`() {
        val body = """
        {"status":"1","forecasts":[{"casts":[
          {"date":"2026-11-23","dayweather":"晴","nightweather":"多云","tempmin":"-3","tempmax":"12"},
          {"date":"2026-11-24","dayweather":"小雨","nightweather":"小雨","tempmin":"1","tempmax":"9"}
        ]}]}
        """.trimIndent()
        val days = parseForecastResponse(json, body)
        assertEquals(2, days.size)
        assertEquals(-3, days[0].tempLowC)
        assertEquals("小雨", days[1].dayWeather)
    }

    @Test
    fun `polyline decimation keeps endpoint`() {
        val raw = (0 until 5000).joinToString(";") { "${100.0 + it * 0.0001},${26.0 + it * 0.0001}" }
        val pts = parsePolyline(raw, maxPoints = 100)
        assertTrue(pts.size in 100..101)
        val lastWgs = CoordTransform.gcj02ToWgs84(LatLng(26.0 + 4999 * 0.0001, 100.0 + 4999 * 0.0001))
        assertEquals(lastWgs.lat, pts.last().lat, 1e-12)
        assertEquals(lastWgs.lng, pts.last().lng, 1e-12)
    }

    @Test
    fun `empty polyline returns empty`() {
        assertTrue(parsePolyline("").isEmpty())
        assertTrue(parsePolyline("bad;1,2;3").size == 1)
    }

    /** 起一个本地 HTTP 桩不值当：拦截器直接给响应，数请求次数。 */
    private fun callsWhen(infocode: String): Int {
        var calls = 0
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(okhttp3.ResponseBody.create(null, """{"status":"0","info":"X","infocode":"$infocode"}""")).build()
        }.build()
        kotlinx.coroutines.test.runTest {
            runCatching { OkHttpAMapClient(keyProvider = { "k" }, http = http).searchPlace("西湖") }
        }
        return calls
    }

    @Test
    fun `日配额用尽立刻报错，瞬时限流才重试`() {
        assertEquals(1, callsWhen("10003"))
        assertEquals(1, callsWhen("10044"))
        assertEquals(3, callsWhen("10021"))
        assertEquals(3, callsWhen("10004"))
    }
}

package com.tripreel.core.web

import com.tripreel.core.model.Trip
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 真的起一个服务、走真的 HTTP：配对和拦截是这个功能的门锁，不用假引擎测。 */
class WebServerTest {
    private class FakeBackend : WebBackend {
        var version = "v1"
        val ops = ArrayList<EditOp>()
        override suspend fun trips() = listOf(Trip(id = "t1", name = "云南<b>", origin = "上海", destination = "大理", days = 3, revision = 7))
        override suspend fun trip(id: String) = if (id != "t1") null else
            TripView(version, "云南", "", null, null, emptyList(), emptyList(), emptyList(), emptyMap(), false)
        override suspend fun edit(id: String, version: String, op: EditOp): EditResult {
            if (version != this.version) return EditResult.Stale
            ops += op
            this.version = "v${ops.size + 1}"
            return EditResult.Done
        }
        override suspend fun searchPlaces(query: String, city: String?): List<Place> = throw WebProblem("手机上还没填 Key")
        override fun mapKey() = MapKey("js-key", "js-code")
    }

    private val backend = FakeBackend()
    private val store = MemoryStore()
    private var clock = 1_000L
    private val auth = WebAuth(store) { clock }
    private val server = WebServer(
        backend,
        auth,
    ) { clock }
    private val http = HttpClient.newHttpClient()
    private var port = 0

    @Before fun up() { port = runBlocking { server.start("127.0.0.1", 0) } }
    @After fun down() = server.stop()

    private fun get(path: String, cookie: String? = null) = http.send(
        HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).apply { cookie?.let { header("Cookie", it) } }.build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    private fun post(path: String, body: String, cookie: String? = null) = http.send(
        HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).apply { cookie?.let { header("Cookie", it) } }.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    private fun pair(body: String) = post("/api/v1/pair", body)

    private fun login() = pair("""{"code":"${auth.code.value}"}""").headers().firstValue("Set-Cookie").get().substringBefore(';')

    @Test
    fun `没配对的电脑什么都拿不到 也改不了 地图 Key 更不能漏`() {
        listOf("/api/v1/trips/t1", "/api/v1/places?q=a", "/api/v1/map-key").forEach { assertEquals(it, 401, get(it).statusCode()) }
        assertFalse(get("/api/v1/map-key").body().contains("js-key"))
        assertEquals(401, post("/api/v1/trips/t1/edits", """{"version":"v1","op":{"type":"addDay"}}""").statusCode())
        assertTrue(backend.ops.isEmpty())
    }

    @Test
    fun `只读授权能看不能改 以后的分享链接靠它`() {
        val cookie = login()
        store.saved = store.saved.map { it.copy(scope = WebScope.Read) }
        server.stop()
        val readOnly = WebServer(backend, WebAuth(store)) { clock }
        port = runBlocking { readOnly.start("127.0.0.1", 0) }
        try {
            assertEquals(200, get("/api/v1/trips/t1", cookie).statusCode())
            assertEquals(403, post("/api/v1/trips/t1/edits", """{"version":"v1","op":{"type":"addDay"}}""", cookie).statusCode())
            assertTrue(backend.ops.isEmpty())
        } finally {
            readOnly.stop()
        }
    }

    @Test
    fun `拿旧版本来改会被拒绝 不会盖掉手机上刚做的修改`() {
        val cookie = login()
        val edit = """{"version":"v1","op":{"type":"saveStop","stopId":"s","dayId":"d","name":"洱海","stayType":"Attraction","startMinutes":540,"endMinutes":null,"ticketYuan":null,"notes":null}}"""
        val ok = post("/api/v1/trips/t1/edits", edit, cookie)
        assertEquals(200, ok.statusCode())
        assertTrue("成功后要带回新版本，下一次修改才接得上", ok.body().contains("\"version\":\"v2\""))
        assertEquals(409, post("/api/v1/trips/t1/edits", edit, cookie).statusCode())
        assertEquals(1, backend.ops.size)
    }

    @Test
    fun `没变化时只回 204 网页自己定时来问不算在用 否则开着标签页就永远不会自动关`() {
        val cookie = login()
        val tag = get("/api/v1/trips/t1", cookie).headers().firstValue("ETag").get()
        val before = server.lastActive
        clock += 5_000
        assertEquals(204, get("/api/v1/trips/t1?auto=1&have=$tag", cookie).statusCode())
        assertEquals(before, server.lastActive)
        backend.version = "v9"
        assertEquals(200, get("/api/v1/trips/t1?auto=1&have=$tag", cookie).statusCode())
        get("/api/v1/trips/t1", cookie)
        assertEquals(clock, server.lastActive)
    }

    @Test
    fun `失败原因要能直接给用户看`() {
        val cookie = login()
        val r = get("/api/v1/places?q=a", cookie)
        assertEquals(422, r.statusCode())
        assertTrue(r.body().contains("手机上还没填 Key"))
        assertEquals(404, get("/api/v1/trips/gone", cookie).statusCode())
        assertEquals(400, post("/api/v1/trips/t1/edits", """{"version":"v1","op":{"type":"nope"}}""", cookie).statusCode())
    }

    @Test
    fun `没配对的电脑看不到行程 也不能让服务一直开着`() {
        clock += 5_000
        val r = get("/api/v1/trips", "${WebServer.COOKIE}=guess")
        assertEquals(401, r.statusCode())
        assertFalse(r.body().contains("云南"))
        assertEquals(1_000L, server.lastActive)
    }

    @Test
    fun `配对后能看到行程 并刷新闲置计时`() {
        val paired = pair("""{"code":"${auth.code.value}"}""")
        assertEquals(200, paired.statusCode())
        val setCookie = paired.headers().firstValue("Set-Cookie").get()
        assertTrue(setCookie, setCookie.contains("HttpOnly") && setCookie.contains("SameSite=Strict"))
        clock += 5_000
        val r = get("/api/v1/trips", setCookie.substringBefore(';'))
        assertEquals(200, r.statusCode())
        assertEquals(
            listOf(TripSummary("t1", "云南<b>", "上海 → 大理", null, 3, 7)),
            WebServer.JSON.decodeFromString<List<TripSummary>>(r.body()),
        )
        assertEquals(6_000L, server.lastActive)
    }

    @Test
    fun `乱发的配对请求不会消耗次数或报服务器错误`() {
        assertEquals(400, pair("not json").statusCode())
        assertEquals(400, pair("x".repeat(5000)).statusCode())
        assertTrue(pair("""{"code":"${auth.code.value}"}""").statusCode() == 200)
    }

    @Test
    fun `网页三个文件都能打开 中文不乱码`() {
        assertTrue(get("/").body().contains("id=\"root\""))
        assertTrue(get("/app.js").body().contains("配对码"))
        assertEquals(200, get("/app.js").statusCode())
        assertEquals(200, get("/app.css").statusCode())
        assertEquals(404, get("/../WebServer.kt").statusCode())
    }

    @Test(timeout = 10_000)
    fun `端口被占用要马上报错 否则手机上会一直显示正在打开`() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { busy ->
            val other = WebServer(FakeBackend(), auth)
            assertTrue(runCatching { runBlocking { other.start("127.0.0.1", busy.localPort) } }.isFailure)
        }
    }

    @Test
    fun `停掉再开还能用同一个端口 收藏的网址才一直有效`() {
        server.stop()
        assertEquals(port, runBlocking { server.start("127.0.0.1", port) })
        assertEquals(200, get("/").statusCode())
    }
}

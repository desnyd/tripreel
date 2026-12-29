package com.tripreel.core.web

import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.core.readText
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 浏览器版的 HTTP 服务。接口都在 /api/v1 下，除配对外都要先配对。 */
class WebServer(
    private val backend: WebBackend,
    private val auth: WebAuth,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var engine: ApplicationEngine? = null

    /** 最近一次已授权的请求。没配对的访问不算，免得别人一直敲门让服务关不掉。 */
    @Volatile var lastActive: Long = now()
        private set

    /** 阻塞到端口绑定成功；端口被占用会抛异常。返回实际端口。 */
    suspend fun start(host: String, port: Int): Int {
        val e = embeddedServer(CIO, port = port, host = host, configure = { reuseAddress = true }) {
            intercept(ApplicationCallPipeline.Plugins) {
                call.response.header("Content-Security-Policy", CSP)
                call.response.header("X-Content-Type-Options", "nosniff")
                call.response.header("Referrer-Policy", "strict-origin")
                call.response.header("Cache-Control", "no-store")
            }
            routing {
                get("/") { call.asset("index.html", ContentType.Text.Html) }
                get("/app.js") { call.asset("app.js", ContentType.Text.JavaScript) }
                get("/app.css") { call.asset("app.css", ContentType.Text.CSS) }

                post("/api/v1/pair") {
                    val req = call.body<PairRequest>(1024) ?: return@post
                    when (val r = auth.pair(req.code)) {
                        is WebAuth.PairResult.Ok -> {
                            // 局域网是明文 HTTP，不能加 Secure，否则浏览器不收
                            call.response.cookies.append(
                                Cookie(COOKIE, r.token, maxAge = 180 * 24 * 3600, path = "/", httpOnly = true, extensions = mapOf("SameSite" to "Strict")),
                            )
                            lastActive = now()
                            call.respondText("{}", ContentType.Application.Json)
                        }
                        is WebAuth.PairResult.Wrong -> call.json(ApiError("配对码不对，还能试 ${r.triesLeft} 次"), HttpStatusCode.Forbidden)
                        is WebAuth.PairResult.Locked -> call.json(ApiError("错太多次了，${r.seconds} 秒后用手机上的新配对码再试"), HttpStatusCode.TooManyRequests)
                    }
                }

                get("/api/v1/trips") {
                    if (!call.authorized()) return@get
                    call.json(
                        backend.trips().map {
                            TripSummary(it.id, it.name, it.meta.routeLabel(it.origin, it.destination), it.startDate, it.days, it.revision)
                        },
                    )
                }

                // have = 网页手里那份的标签，没变就只回 204；auto = 网页自己定时来问的，不算「在用」
                get("/api/v1/trips/{id}") {
                    if (!call.authorized(inUse = call.request.queryParameters["auto"] == null)) return@get
                    call.trip(call.request.queryParameters["have"])
                }

                post("/api/v1/trips/{id}/edits") {
                    if (!call.authorized(WebScope.Edit)) return@post
                    val req = call.body<EditRequest>(256 * 1024) ?: return@post
                    call.explain {
                        when (backend.edit(call.parameters["id"]!!, req.version, req.op)) {
                            EditResult.Done -> call.trip()
                            EditResult.Stale -> call.json(ApiError("行程刚在别处改过，已换成最新的，请再改一次"), HttpStatusCode.Conflict)
                            EditResult.NotFound -> call.json(ApiError("这个行程已经删掉了"), HttpStatusCode.NotFound)
                        }
                    }
                }

                // 生成攻略要花 AI 额度，和改行程一样要求可编辑
                get("/api/v1/trips/{id}/stops/{stop}/guide") {
                    if (!call.authorized()) return@get
                    call.explain { call.json(backend.guide(call.parameters["id"]!!, call.parameters["stop"]!!, false)) }
                }
                post("/api/v1/trips/{id}/stops/{stop}/guide") {
                    if (!call.authorized(WebScope.Edit)) return@post
                    call.explain { call.json(backend.guide(call.parameters["id"]!!, call.parameters["stop"]!!, true)) }
                }

                get("/api/v1/places") {
                    if (!call.authorized()) return@get
                    val q = call.request.queryParameters["q"]?.trim().orEmpty()
                    if (q.isEmpty()) { call.json(ApiError("先填要搜的地点"), HttpStatusCode.BadRequest); return@get }
                    call.explain { call.json(backend.searchPlaces(q, call.request.queryParameters["city"]?.trim()?.ifEmpty { null })) }
                }

                get("/api/v1/map-key") {
                    if (!call.authorized()) return@get
                    call.json(backend.mapKey())
                }
            }
        }
        e.start(wait = false)
        engine = e
        return e.resolvedConnectors().first().port
    }

    /** 阻塞，请在 IO 线程调。 */
    fun stop() {
        engine?.stop(200, 1000)
        engine = null
    }

    private suspend fun ApplicationCall.authorized(need: WebScope = WebScope.Read, inUse: Boolean = true): Boolean {
        val scope = auth.scopeOf(request.cookies[COOKIE])
        if (scope == null) {
            json(ApiError("请先配对"), HttpStatusCode.Unauthorized)
            return false
        }
        if (need == WebScope.Edit && scope != WebScope.Edit) {
            json(ApiError("这台电脑只能看，不能改"), HttpStatusCode.Forbidden)
            return false
        }
        if (inUse) lastActive = now()
        return true
    }

    private suspend fun ApplicationCall.trip(have: String? = null) {
        val view = backend.trip(parameters["id"]!!)
        if (view == null) { json(ApiError("这个行程已经删掉了"), HttpStatusCode.NotFound); return }
        val text = JSON.encodeToString(view)
        val tag = "%08x-%x".format(text.hashCode(), text.length)
        if (tag == have) { respond(HttpStatusCode.NoContent); return }
        response.header("ETag", tag)
        respondText(text, ContentType.Application.Json)
    }

    /** 读不懂就回 400 并返回 null。 */
    private suspend inline fun <reified T> ApplicationCall.body(limit: Long): T? {
        val text = receiveChannel().readRemaining(limit).readText()
        return runCatching { JSON.decodeFromString<T>(text) }.getOrElse { json(ApiError("请求格式不对"), HttpStatusCode.BadRequest); null }
    }

    private suspend fun ApplicationCall.explain(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: WebProblem) {
            json(ApiError(e.message!!), HttpStatusCode.UnprocessableEntity)
        } catch (e: Exception) {
            json(ApiError("手机上出错了：${e.javaClass.simpleName}"), HttpStatusCode.InternalServerError)
        }
    }

    private suspend inline fun <reified T> ApplicationCall.json(body: T, status: HttpStatusCode = HttpStatusCode.OK) =
        respondText(JSON.encodeToString(body), ContentType.Application.Json, status)

    private suspend fun ApplicationCall.asset(name: String, type: ContentType) {
        val bytes = WebServer::class.java.getResourceAsStream("/web/$name")!!.use { it.readBytes() }
        respondBytes(bytes, type.withCharset(Charsets.UTF_8))
    }

    companion object {
        const val COOKIE = "tripreel_web"

        // 高德地图要从自己的域名加载脚本、瓦片和 worker，并往页面里写样式；其余一律只认本机
        private const val AMAP = "https://*.amap.com https://*.autonavi.com"
        private const val CSP = "default-src 'self'; script-src 'self' 'unsafe-eval' blob: $AMAP; worker-src blob:; " +
            "style-src 'self' 'unsafe-inline' $AMAP; img-src 'self' data: blob: $AMAP; connect-src 'self' $AMAP; frame-ancestors 'none'"
        internal val JSON = Json { ignoreUnknownKeys = true }
    }
}

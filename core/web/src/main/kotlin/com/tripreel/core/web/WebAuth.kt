package com.tripreel.core.web

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 授权能做什么。目前只发 Edit；Read 留给以后「分享给同行的人看」（ADR-0010）。 */
@Serializable
enum class WebScope { Read, Edit }

/** 一台已配对的浏览器。只存令牌的哈希：这份记录泄露了也登录不了。 */
@Serializable
data class WebDevice(val tokenHash: String, val scope: WebScope, val pairedAt: Long)

interface WebDeviceStore {
    fun load(): List<WebDevice>
    fun save(devices: List<WebDevice>)
}

/** 读坏了当作没配对过：重新配对一次就好，不能让 App 打不开。 */
class FileWebDeviceStore(private val file: File) : WebDeviceStore {
    override fun load(): List<WebDevice> = runCatching { Json.decodeFromString<List<WebDevice>>(file.readText()) }.getOrDefault(emptyList())
    override fun save(devices: List<WebDevice>) = file.writeText(Json.encodeToString(devices))
}

/**
 * 配对码换长期令牌。配对码只显示在手机上，用一次就换。
 * 连错 [MAX_TRIES] 次除了换码还要停 [LOCK_MS]：只换码挡不住脚本，每次猜中的概率一样，刷得够快总会撞上。
 */
class WebAuth(private val store: WebDeviceStore, private val now: () -> Long = System::currentTimeMillis) {

    sealed interface PairResult {
        class Ok(val token: String) : PairResult
        data class Wrong(val triesLeft: Int) : PairResult
        data class Locked(val seconds: Long) : PairResult
    }

    private val random = SecureRandom()
    private var devices = store.load()
    private var fails = 0
    private var lockedUntil = 0L

    private val _code = MutableStateFlow(newCode())
    val code: StateFlow<String> = _code.asStateFlow()
    private val _paired = MutableStateFlow(devices.size)
    val paired: StateFlow<Int> = _paired.asStateFlow()

    @Synchronized
    fun pair(input: String): PairResult {
        val wait = lockedUntil - now()
        if (wait > 0) return PairResult.Locked((wait + 999) / 1000)
        if (input.trim() != _code.value) {
            fails++
            if (fails < MAX_TRIES) return PairResult.Wrong(MAX_TRIES - fails)
            fails = 0
            lockedUntil = now() + LOCK_MS
            _code.value = newCode()
            return PairResult.Locked(LOCK_MS / 1000)
        }
        fails = 0
        _code.value = newCode()
        val token = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        update(devices + WebDevice(hash(token), WebScope.Edit, now()))
        return PairResult.Ok(token)
    }

    /** 令牌对应的权限；没配对过或已取消授权返回 null。 */
    @Synchronized
    fun scopeOf(token: String?): WebScope? {
        if (token.isNullOrEmpty()) return null
        val h = hash(token)
        return devices.firstOrNull { it.tokenHash == h }?.scope
    }

    @Synchronized
    fun revokeAll() = update(emptyList())

    private fun update(next: List<WebDevice>) {
        devices = next
        store.save(next)
        _paired.value = next.size
    }

    private fun newCode() = "%06d".format(random.nextInt(1_000_000))

    private fun hash(token: String) = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_TRIES = 5
        const val LOCK_MS = 60_000L
    }
}

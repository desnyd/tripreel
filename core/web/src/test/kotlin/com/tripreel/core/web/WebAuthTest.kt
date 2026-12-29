package com.tripreel.core.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class MemoryStore : WebDeviceStore {
    var saved = emptyList<WebDevice>()
    override fun load() = saved
    override fun save(devices: List<WebDevice>) { saved = devices }
}

class WebAuthTest {
    private var clock = 1_000L
    private val store = MemoryStore()
    private val auth = WebAuth(store) { clock }

    private fun wrong() = if (auth.code.value == "000000") "000001" else "000000"

    @Test
    fun `连错五次换码并锁一分钟 锁定期内连正确的码也不收 脚本才刷不动`() {
        val first = auth.code.value
        repeat(4) { assertEquals(WebAuth.PairResult.Wrong(4 - it), auth.pair(wrong())) }
        assertEquals(WebAuth.PairResult.Locked(60), auth.pair(wrong()))
        assertTrue(auth.pair(auth.code.value) is WebAuth.PairResult.Locked)
        clock += WebAuth.LOCK_MS
        if (first != auth.code.value) assertTrue(auth.pair(first) is WebAuth.PairResult.Wrong)
        assertTrue(auth.pair(auth.code.value) is WebAuth.PairResult.Ok)
    }

    @Test
    fun `配对码只能用一次 旁边的人看到也没用`() {
        val code = auth.code.value
        auth.pair(code)
        assertNotEquals(code, auth.code.value)
    }

    @Test
    fun `App 重启后电脑不用重新配对 存下来的记录里没有令牌原文`() {
        val token = (auth.pair(auth.code.value) as WebAuth.PairResult.Ok).token
        assertEquals(WebScope.Edit, WebAuth(store).scopeOf(token))
        assertTrue(store.saved.none { it.tokenHash == token })
    }

    @Test
    fun `配对记录能存盘再读 文件写坏了当作没配对 不能崩`() {
        val f = java.io.File("build/web-auth-test.json") // 本机沙箱里系统临时目录不可写
        try {
            val token = (WebAuth(FileWebDeviceStore(f)).let { it.pair(it.code.value) } as WebAuth.PairResult.Ok).token
            assertEquals(WebScope.Edit, WebAuth(FileWebDeviceStore(f)).scopeOf(token))
            f.writeText("[{")
            assertNull(WebAuth(FileWebDeviceStore(f)).scopeOf(token))
        } finally {
            f.delete()
        }
    }

    @Test
    fun `取消授权立刻生效 没令牌一律不放行`() {
        val token = (auth.pair(auth.code.value) as WebAuth.PairResult.Ok).token
        auth.revokeAll()
        assertNull(auth.scopeOf(token))
        assertNull(auth.scopeOf(null))
        assertNull(auth.scopeOf(""))
    }
}

package com.tripreel.core.data.secret

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CachingApiKeyStoreTest {

    private class CountingStore : ApiKeyStore {
        var getCalls = 0
        private val map = mutableMapOf<String, String>()
        override fun get(providerId: String): String? { getCalls++; return map[providerId] }
        override fun set(providerId: String, key: String) { map[providerId] = key }
        override fun delete(providerId: String) { map.remove(providerId) }
        override fun configuredProviders(): Set<String> = map.keys.toSet()
    }

    @Test
    fun `写穿后重复读零穿透`() {
        val delegate = CountingStore()
        val store = CachingApiKeyStore(delegate)
        store.set("deepseek", "sk-1")
        assertEquals(0, delegate.getCalls)
        repeat(5) { assertEquals("sk-1", store.get("deepseek")) }
        assertEquals(0, delegate.getCalls)
    }

    @Test
    fun `冷读回填只穿透一次`() {
        val delegate = CountingStore()
        delegate.set("openai", "sk-o")
        val store = CachingApiKeyStore(delegate)
        assertEquals("sk-o", store.get("openai"))
        repeat(3) { assertEquals("sk-o", store.get("openai")) }
        assertEquals(1, delegate.getCalls)
    }

    @Test
    fun `set与delete即时失效`() {
        val delegate = CountingStore()
        val store = CachingApiKeyStore(delegate)
        store.set("claude", "a")
        assertEquals("a", store.get("claude"))
        store.set("claude", "b")
        assertEquals("b", store.get("claude"))
        store.delete("claude")
        assertNull(store.get("claude"))
    }

    @Test
    fun `configuredProviders 直透委托`() {
        val delegate = InMemoryApiKeyStore()
        delegate.set("other", "x")
        assertEquals(setOf("other"), CachingApiKeyStore(delegate).configuredProviders())
    }
}

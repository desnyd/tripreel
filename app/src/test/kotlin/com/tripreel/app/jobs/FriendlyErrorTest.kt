package com.tripreel.app.jobs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 错误文案决定用户下一步点哪里：Key 问题引去设置，网络问题让重试，别把 HTTP 状态码甩给人。 */
class FriendlyErrorTest {

    @Test
    fun `auth errors point to settings`() {
        val e = FriendlyError.from("LLM", "[deepseek] Unauthorized (http=401)")
        assertTrue(e.title.contains("Key"))
        assertTrue(e.offerSettings)
    }

    @Test
    fun `rate limit is told apart from network trouble`() {
        assertTrue(FriendlyError.from("LLM", "(http=429) rate limit").title.contains("额度"))
        assertTrue(FriendlyError.from("LLM", "配额用尽").title.contains("额度"))
    }

    @Test
    fun `network trouble does not push the user to manual mode`() {
        val e = FriendlyError.from("LLM", "Unable to resolve host api.example.com")
        assertTrue(e.title.contains("网络"))
        assertFalse("网络问题重试就好，别劝人放弃 AI", e.offerManual)
    }

    @Test
    fun `parse failure is blamed on the model and is retryable`() {
        val e = FriendlyError.from("PARSE", "输出不是约定 JSON")
        assertTrue(e.title.contains("格式"))
        assertTrue(e.offerSettings) // 反复失败时可去换模型
    }

    @Test
    fun `unknown stage is a save problem and never mentions settings`() {
        val e = FriendlyError.from("STORE", "SQLiteFullException")
        assertTrue(e.title.contains("保存"))
        assertFalse(e.offerSettings)
        assertFalse(e.offerManual)
    }

    @Test
    fun `other llm failures keep a short server message in the hint`() {
        val e = FriendlyError.from("LLM", "model overloaded")
        assertTrue(e.title.contains("AI 调用失败"))
        assertTrue(e.hint.contains("overloaded"))
    }
}

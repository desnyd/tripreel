package com.tripreel.core.domain.bgm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BgmSynthTest {

    @Test
    fun `wav 头与长度正确`() {
        val rate = 22050
        val bytes = BgmSynth.wav(BgmSynth.Mood.Upbeat, seconds = 2, sampleRate = rate)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(44 + 2 * rate * 2, bytes.size)
        // RIFF size = 36 + dataLen（小端）
        val riff = bytes[4].toInt() and 255 or (bytes[5].toInt() and 255 shl 8) or
            (bytes[6].toInt() and 255 shl 16) or (bytes[7].toInt() and 255 shl 24)
        assertEquals(36 + 2 * rate * 2, riff)
    }

    @Test
    fun `三种情绪都出声且不爆音`() {
        // Warm 一小节 3.3s，取 4s 保证每种至少铺满一小节
        for (mood in BgmSynth.Mood.entries) {
            val pcm = BgmSynth.pcm(mood, seconds = 4, sampleRate = 22050)
            assertEquals(4 * 22050, pcm.size)
            var sum = 0.0
            var peak = 0
            for (s in pcm) {
                sum += s.toDouble() * s
                if (kotlin.math.abs(s.toInt()) > peak) peak = kotlin.math.abs(s.toInt())
            }
            val rms = kotlin.math.sqrt(sum / pcm.size)
            assertTrue("$mood 太安静 rms=$rms", rms > 500)
            assertTrue("$mood 峰值越界 peak=$peak", peak <= 32767)
        }
    }

    @Test
    fun `确定性输出 同参数同字节`() {
        val a = BgmSynth.pcm(BgmSynth.Mood.Upbeat, 1, 22050)
        val b = BgmSynth.pcm(BgmSynth.Mood.Upbeat, 1, 22050)
        assertTrue(a.contentEquals(b))
    }

    @Test
    fun `开头淡入 首帧接近静音`() {
        val pcm = BgmSynth.pcm(BgmSynth.Mood.Warm, 4, 22050)
        var first10ms = 0.0
        for (i in 0 until 220) first10ms += abs(pcm[i].toInt())
        assertTrue(first10ms / 220 < 3000)
    }

    private fun abs(v: Int) = if (v < 0) -v else v
}

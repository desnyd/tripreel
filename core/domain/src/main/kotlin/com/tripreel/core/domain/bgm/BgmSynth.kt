package com.tripreel.core.domain.bgm

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * 内置 BGM：纯代码加法合成，零外部音频文件——无版权风险、无网络依赖，APK 不增字节。
 * 三种情绪：Upbeat 轻快（I-V-vi-IV 琶音+贝斯+踩镲）/ Warm 温情（和弦垫+五声音阶旋律）/
 * Epic 大气（小调进行 pad+低音+底鼓+五度渐强）。
 * 输出 WAV（PCM16 单声道），app 层缓存 filesDir/bgm/ 后交给 BgmMixer 混流。
 */
object BgmSynth {

    enum class Mood { Upbeat, Warm, Epic }

    private const val MASTER = 0.82

    fun wav(mood: Mood, seconds: Int = 75, sampleRate: Int = 44100): ByteArray =
        wavWrap(pcm(mood, seconds, sampleRate), sampleRate)

    /** 暴露裸 PCM 供测试与复用（16bit 小端有符号） */
    fun pcm(mood: Mood, seconds: Int, sampleRate: Int): ShortArray {
        val acc = DoubleArray(seconds * sampleRate)
        when (mood) {
            Mood.Upbeat -> composeUpbeat(acc, sampleRate)
            Mood.Warm -> composeWarm(acc, sampleRate)
            Mood.Epic -> composeEpic(acc, sampleRate)
        }
        var peak = 0.0
        for (v in acc) if (abs(v) > peak) peak = abs(v)
        val g = if (peak > 1e-6) MASTER / peak else 0.0
        return ShortArray(acc.size) { i ->
            val v = (acc[i] * g).coerceIn(-1.0, 1.0)
            (v * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    // ---------- 三种编曲 ----------

    /** 大/小三和弦音（MIDI），根音在 4 组 */
    private fun chordTones(root: Int, minor: Boolean) =
        intArrayOf(root, root + if (minor) 3 else 4, root + 7)

    private fun composeUpbeat(acc: DoubleArray, rate: Int) {
        val beat = 60.0 / 104.0
        val bar = beat * 4
        // C - G - Am - F
        val prog = listOf(60 to false, 55 to false, 57 to true, 53 to false)
        val rnd = Random(42)
        val bars = (acc.size / rate / bar).toInt()
        for (b in 0 until bars) {
            val t0 = b * bar
            val (root, minor) = prog[b % prog.size]
            val arp = intArrayOf(root + 12, root + (if (minor) 15 else 16), root + 19, root + 24)
            for (e in 0 until 8) { // 八分音符琶音
                addTone(acc, rate, t0 + e * beat / 2, beat * 0.45, midiFreq(arp[e % 4]), 0.16, decayRate = 6.0)
                addHat(acc, rate, t0 + e * beat / 2, amp = if (e % 2 == 0) 0.055 else 0.03, rnd = rnd)
            }
            addTone(acc, rate, t0, beat * 0.9, midiFreq(root - 12), 0.22, decayRate = 2.0)
            addTone(acc, rate, t0 + beat * 2, beat * 0.9, midiFreq(root - 5), 0.18, decayRate = 2.0)
        }
    }

    private fun composeWarm(acc: DoubleArray, rate: Int) {
        val beat = 60.0 / 72.0
        val bar = beat * 4
        // C - Am - F - G
        val prog = listOf(60 to false, 57 to true, 53 to false, 55 to false)
        val penta = intArrayOf(64, 67, 69, 72, 74, 76)
        val rnd = Random(7)
        val bars = (acc.size / rate / bar).toInt()
        for (b in 0 until bars) {
            val t0 = b * bar
            val (root, minor) = prog[b % prog.size]
            for (tn in chordTones(root, minor)) {
                addTone(acc, rate, t0, bar * 1.05, midiFreq(tn), 0.10, attack = 0.6, release = 1.2, decayRate = 0.15)
                addTone(acc, rate, t0, bar * 1.05, midiFreq(tn + 12), 0.045, attack = 0.8, release = 1.2, decayRate = 0.15)
            }
            for (m in 0 until 2) { // 每两拍一个五声音阶音，50% 休止
                if (rnd.nextDouble() < 0.5) continue
                val note = penta[rnd.nextInt(penta.size)]
                addTone(acc, rate, t0 + m * beat * 2, beat * 1.6, midiFreq(note), 0.13, attack = 0.05, decayRate = 1.2)
            }
        }
    }

    private fun composeEpic(acc: DoubleArray, rate: Int) {
        val beat = 60.0 / 90.0
        val bar = beat * 4
        // Am - F - C - G
        val prog = listOf(57 to true, 53 to false, 60 to false, 55 to false)
        val bars = (acc.size / rate / bar).toInt()
        for (b in 0 until bars) {
            val t0 = b * bar
            val (root, minor) = prog[b % prog.size]
            for (tn in chordTones(root + 12, minor)) {
                addTone(acc, rate, t0, bar * 1.1, midiFreq(tn), 0.10, attack = 0.9, release = 1.5, decayRate = 0.1)
            }
            addTone(acc, rate, t0, bar * 1.05, midiFreq(root - 12), 0.24, attack = 0.05, release = 0.8, decayRate = 0.5)
            addTone(acc, rate, t0, bar * 1.05, midiFreq(root - 24), 0.16, attack = 0.05, release = 0.8, decayRate = 0.5)
            // 五度渐强垫（后半小节涌起）
            addTone(acc, rate, t0 + bar * 0.5, bar * 0.55, midiFreq(root + 19), 0.06, attack = bar * 0.4, release = 0.4)
            addKick(acc, rate, t0, amp = 0.42)
            addKick(acc, rate, t0 + beat * 2, amp = 0.26)
        }
    }

    // ---------- 合成原语 ----------

    private fun midiFreq(midi: Int): Double = 440.0 * 2.0.pow((midi - 69) / 12.0)

    /** 加法合成单音：基频+2/3 次谐波，线性起音+指数衰减+尾部释放 */
    private fun addTone(
        acc: DoubleArray, rate: Int, t0: Double, dur: Double, freq: Double, amp: Double,
        attack: Double = 0.012, release: Double = 0.08, decayRate: Double = 0.0,
    ) {
        if (freq <= 0 || dur <= 0) return
        val i0 = (t0 * rate).toInt()
        val n = (dur * rate).toInt()
        val twoPi = 2 * PI
        for (k in 0 until n) {
            val i = i0 + k
            if (i >= acc.size) break
            if (i < 0) continue
            val t = k / rate.toDouble()
            var env = 1.0
            if (t < attack) env = t / attack
            val tail = dur - t
            if (tail < release) env *= (tail / release).coerceAtLeast(0.0)
            if (decayRate > 0) env *= exp(-decayRate * t)
            val ph = twoPi * freq * t
            acc[i] += (sin(ph) + 0.35 * sin(2 * ph) + 0.15 * sin(3 * ph)) * env * amp
        }
    }

    private fun addHat(acc: DoubleArray, rate: Int, t0: Double, dur: Double = 0.045, amp: Double = 0.05, rnd: Random) {
        val i0 = (t0 * rate).toInt()
        val n = (dur * rate).toInt()
        for (k in 0 until n) {
            val i = i0 + k
            if (i >= acc.size) break
            if (i < 0) continue
            val env = 1.0 - k.toDouble() / n
            acc[i] += (rnd.nextDouble() * 2 - 1) * env * env * amp
        }
    }

    /** 底鼓：120→45Hz 快速下滑正弦 */
    private fun addKick(acc: DoubleArray, rate: Int, t0: Double, dur: Double = 0.18, amp: Double = 0.4) {
        val i0 = (t0 * rate).toInt()
        val n = (dur * rate).toInt()
        var ph = 0.0
        for (k in 0 until n) {
            val i = i0 + k
            if (i >= acc.size) break
            if (i < 0) continue
            val t = k / rate.toDouble()
            val freq = 45.0 + 90.0 * exp(-t * 30.0)
            ph += 2 * PI * freq / rate
            val env = exp(-t * 18.0)
            acc[i] += sin(ph) * env * amp
        }
    }

    // ---------- WAV 封装 ----------

    private fun wavWrap(pcm: ShortArray, rate: Int): ByteArray {
        val dataLen = pcm.size * 2
        val out = java.io.ByteArrayOutputStream(44 + dataLen)
        fun u32(v: Int) { out.write(v and 255); out.write(v ushr 8 and 255); out.write(v ushr 16 and 255); out.write(v ushr 24 and 255) }
        fun u16(v: Int) { out.write(v and 255); out.write(v ushr 8 and 255) }
        out.write("RIFF".toByteArray())
        u32(36 + dataLen)
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray())
        u32(16); u16(1); u16(1)
        u32(rate); u32(rate * 2); u16(2); u16(16)
        out.write("data".toByteArray())
        u32(dataLen)
        for (s in pcm) {
            out.write(s.toInt() and 255)
            out.write(s.toInt() ushr 8 and 255)
        }
        return out.toByteArray()
    }
}

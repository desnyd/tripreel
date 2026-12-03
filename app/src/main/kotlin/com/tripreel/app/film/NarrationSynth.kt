package com.tripreel.app.film

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.tripreel.core.film.encode.BgmMixer
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 旁白合成：系统离线 TTS（不联网、不上传文案）逐条字幕 synthesizeToFile → WAV 字节，
 * 交给 BgmMixer 按 startMs 叠进音轨。没有中文语音引擎时返回空列表（导出照常，只是没旁白）。
 */
object NarrationSynth {

    /** cues: (成片毫秒, 文案) → 旁白片段（引擎缺失/全部失败=空列表） */
    suspend fun synthesize(context: Context, cues: List<Pair<Long, String>>, tag: String): List<BgmMixer.NarrationClip> {
        if (cues.isEmpty()) return emptyList()
        val tts = initTts(context) ?: return emptyList()
        return try {
            val out = ArrayList<BgmMixer.NarrationClip>()
            cues.forEachIndexed { i, (startMs, text) ->
                val f = File(context.cacheDir, "narr-$tag-$i.wav")
                val ok = withTimeoutOrNull(25_000) { speakToFile(tts, text, f, "narr-$tag-$i") } == true
                if (ok && f.length() > 200) out += BgmMixer.NarrationClip(startMs, f.readBytes())
                f.delete()
            }
            out
        } finally {
            runCatching { tts.shutdown() }
        }
    }

    private suspend fun initTts(context: Context): TextToSpeech? = suspendCancellableCoroutine { cont ->
        val holder = arrayOfNulls<TextToSpeech>(1)
        holder[0] = TextToSpeech(context) { status ->
            val tts = holder[0]
            if (tts == null) {
                if (cont.isActive) cont.resume(null)
                return@TextToSpeech
            }
            if (status != TextToSpeech.SUCCESS) {
                runCatching { tts.shutdown() }
                if (cont.isActive) cont.resume(null)
                return@TextToSpeech
            }
            val lang = runCatching { tts.setLanguage(Locale.SIMPLIFIED_CHINESE) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                runCatching { tts.shutdown() }
                if (cont.isActive) cont.resume(null)
            } else {
                runCatching { tts.setSpeechRate(0.95f) }
                if (cont.isActive) cont.resume(tts)
            }
        }
        cont.invokeOnCancellation { runCatching { holder[0]?.shutdown() } }
    }

    private suspend fun speakToFile(tts: TextToSpeech, text: String, out: File, utterId: String): Boolean =
        suspendCancellableCoroutine { cont ->
            val listener = object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == utterId && cont.isActive) cont.resume(true)
                }
                @Deprecated("接口要求覆写")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == utterId && cont.isActive) cont.resume(false)
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == utterId && cont.isActive) cont.resume(false)
                }
            }
            runCatching { tts.setOnUtteranceProgressListener(listener) }
            // compileSdk34 桩里 synthesizeToFile 只暴露 HashMap 参数版（API21 起可用）
            val params = hashMapOf(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID to utterId)
            runCatching { tts.synthesizeToFile(text, params, out.absolutePath) }
                .onFailure { if (cont.isActive) cont.resume(false) }
        }
}

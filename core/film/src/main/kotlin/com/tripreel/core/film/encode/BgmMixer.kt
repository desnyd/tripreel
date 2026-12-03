package com.tripreel.core.film.encode

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * BGM 混流：无声成片 + 用户本地音乐 → 带 AAC 音轨成片。
 * 解码 BGM 到 PCM（循环/截断到片长，尾部 2s 淡出）→ AAC 编码（样本驻内存，90s ≈ 1.5MB）
 * → 与成片视频轨按 pts 交错写入新 MP4。任何一步失败返回 false，调用方保留无声成片。
 */
object BgmMixer {

    private const val FADE_SEC = 2.0
    private const val MIME_AAC = "audio/mp4a-latm"

    /** 旁白片段：wav 字节（TTS synthesizeToFile 产物）叠在成片 startMs 处 */
    data class NarrationClip(val startMs: Long, val wav: ByteArray)

    /**
     * 混流：BGM（可空）+ 旁白（可空）→ 单条 AAC 音轨。两者都空返回 false。
     * 旁白按 startMs 叠加进全长 PCM（加性混音+削顶保护），采样率/声道就近转换。
     */
    fun mix(
        context: Context,
        silentVideo: File,
        bgmUri: Uri?,
        out: File,
        volume: Float = 1f,
        narration: List<NarrationClip> = emptyList(),
    ): Boolean = runCatching {
        val videoDurUs = videoDurationUs(silentVideo)
        if (videoDurUs <= 0) return false
        if (bgmUri == null && narration.isEmpty()) return false
        val base = if (bgmUri != null) {
            val pcm = decodePcm(context, bgmUri) ?: return false
            loopTrimFade(pcm, videoDurUs, volume.coerceIn(0f, 1f))
        } else {
            // 只有旁白：铺一条全长静音底
            Pcm().apply { bytes.write(ByteArray((videoDurUs / 1_000_000.0 * 44100 * 2 * 2).toInt().coerceAtLeast(4096))) }
        }
        val mixed = if (narration.isEmpty()) base else overlayNarration(base, narration)
        val enc = encodeAac(mixed) ?: return false
        remux(silentVideo, enc, out)
    }.getOrDefault(false)

    private class Pcm(var rate: Int = 44100, var channels: Int = 2) {
        val bytes = ByteArrayOutputStream(16 shl 20)
    }

    data class AacTrack(val format: MediaFormat, val samples: List<Pair<ByteArray, Long>>)

    // ---------- 1) BGM → PCM ----------

    private fun decodePcm(context: Context, uri: Uri): Pcm? {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: run { extractor.release(); return null }
        val srcFormat = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val decoder = MediaCodec.createDecoderByType(srcFormat.getString(MediaFormat.KEY_MIME)!!)
        decoder.configure(srcFormat, null, null, 0)
        decoder.start()

        val pcm = Pcm()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var rateRead = false
        var spins = 0
        while (!outputDone) {
            if (!inputDone) {
                val inIdx = decoder.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = decoder.getInputBuffer(inIdx)!!
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            when (val outIdx = decoder.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> if (inputDone && ++spins > 3000) outputDone = true
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = decoder.outputFormat
                    pcm.rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    pcm.channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rateRead = true
                }
                else -> if (outIdx >= 0) {
                    if (!rateRead) {
                        val f = decoder.outputFormat
                        pcm.rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        pcm.channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        rateRead = true
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        decoder.releaseOutputBuffer(outIdx, false)
                        outputDone = true
                    } else if (info.size > 0) {
                        val buf = decoder.getOutputBuffer(outIdx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val chunk = ByteArray(info.size)
                        buf.get(chunk)
                        pcm.bytes.write(chunk)
                    }
                    decoder.releaseOutputBuffer(outIdx, false)
                }
            }
        }
        runCatching { decoder.stop(); decoder.release() }
        extractor.release()
        return if (pcm.bytes.size() == 0) null else pcm
    }

    // ---------- 2) 循环/截断 + 淡出 ----------

    private fun loopTrimFade(pcm: Pcm, durationUs: Long, volume: Float = 1f): Pcm {
        val src = pcm.bytes.toByteArray()
        val frameBytes = pcm.channels * 2
        if (src.size < frameBytes || durationUs <= 0) return pcm
        val targetFrames = (durationUs / 1_000_000.0 * pcm.rate).toInt().coerceAtLeast(1)
        val srcFrames = src.size / frameBytes
        val fadeFrames = (FADE_SEC * pcm.rate).toInt().coerceAtLeast(1)
        val fadeInFrames = (1.5 * pcm.rate).toInt().coerceAtLeast(1) // 片头 1.5s 淡入
        val out = ByteArray(targetFrames * frameBytes)
        val srcBuf = ByteBuffer.wrap(src)
        val outBuf = ByteBuffer.wrap(out)
        for (w in 0 until targetFrames) {
            srcBuf.position((w % srcFrames) * frameBytes)
            var gain = 1.0
            if (w < fadeInFrames) gain *= w.toDouble() / fadeInFrames
            if (w >= targetFrames - fadeFrames) gain *= (targetFrames - w).toDouble() / fadeFrames
            gain *= volume
            for (c in 0 until pcm.channels) {
                val v = srcBuf.short
                outBuf.putShort((v * gain).toInt().coerceIn(-32768, 32767).toShort())
            }
        }
        val result = Pcm(pcm.rate, pcm.channels)
        result.bytes.write(out)
        return result
    }

    // ---------- 2.5) 旁白叠加 ----------

    private class WavAudio(val rate: Int, val channels: Int, val samples: ShortArray)

    private fun overlayNarration(base: Pcm, clips: List<NarrationClip>): Pcm {
        val src = base.bytes.toByteArray()
        val shorts = ShortArray(src.size / 2)
        ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        for (clip in clips) {
            val w = parseWav(clip.wav) ?: continue
            val startFrame = (clip.startMs * base.rate / 1000.0).toInt()
            val framesOut = w.samples.size / w.channels
            val ratio = w.rate.toDouble() / base.rate
            for (f in 0 until framesOut) {
                val dst = startFrame + f
                if (dst * base.channels >= shorts.size) break
                if (dst < 0) continue
                val srcFrame = (f * ratio).toInt().coerceIn(0, framesOut - 1)
                for (c in 0 until base.channels) {
                    val srcCh = minOf(c, w.channels - 1)
                    val v = w.samples[srcFrame * w.channels + srcCh].toInt()
                    val idx = dst * base.channels + c
                    shorts[idx] = (shorts[idx].toInt() + v).coerceIn(-32768, 32767).toShort()
                }
            }
        }
        val out = Pcm(base.rate, base.channels)
        val bb = ByteBuffer.allocate(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in shorts) bb.putShort(s)
        out.bytes.write(bb.array())
        return out
    }

    /** 标准 canonical WAV：fmt 定长头取声道/采样率，扫描找 data 块 */
    private fun parseWav(bytes: ByteArray): WavAudio? = runCatching {
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var rate = bb.getInt(24)
        var ch = bb.getInt(22)
        var pos = 12
        var dataOff = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val len = bb.getInt(pos + 4)
            if (id == "data") { dataOff = pos + 8; dataLen = len; break }
            if (id == "fmt ") { ch = bb.getInt(pos + 10); rate = bb.getInt(pos + 12) }
            if (len < 0) break
            pos += 8 + len + (len and 1)
        }
        if (dataOff < 0 || ch <= 0 || rate <= 0) return null
        val n = minOf(dataLen, bytes.size - dataOff) / 2
        if (n <= 0) return null
        val samples = ShortArray(n)
        ByteBuffer.wrap(bytes, dataOff, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        WavAudio(rate, ch, samples)
    }.getOrNull()

    // ---------- 3) PCM → AAC ----------

    private fun encodeAac(pcm: Pcm): AacTrack? {
        val format = MediaFormat.createAudioFormat(MIME_AAC, pcm.rate, pcm.channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val encoder = MediaCodec.createEncoderByType(MIME_AAC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val data = pcm.bytes.toByteArray()
        val bytesPerIn = 16 * 1024
        var offset = 0
        var ptsUs = 0L
        var inputDone = false
        var outputDone = false
        var outFormat: MediaFormat? = null
        val samples = ArrayList<Pair<ByteArray, Long>>()
        val info = MediaCodec.BufferInfo()
        var spins = 0
        while (!outputDone) {
            if (!inputDone) {
                val inIdx = encoder.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    if (offset >= data.size) {
                        encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val size = minOf(bytesPerIn, data.size - offset)
                        encoder.getInputBuffer(inIdx)!!.apply {
                            clear()
                            put(data, offset, size)
                        }
                        encoder.queueInputBuffer(inIdx, 0, size, ptsUs, 0)
                        offset += size
                        ptsUs += 1_000_000L * (size / (pcm.channels * 2)) / pcm.rate
                    }
                }
            }
            when (val outIdx = encoder.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> if (inputDone && ++spins > 5000) outputDone = true
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outFormat = encoder.outputFormat
                else -> if (outIdx >= 0) {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0 && !config) {
                        val buf = encoder.getOutputBuffer(outIdx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val s = ByteArray(info.size)
                        buf.get(s)
                        samples += s to info.presentationTimeUs
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if (eos) outputDone = true
                }
            }
        }
        runCatching { encoder.stop(); encoder.release() }
        val f = outFormat ?: return null
        return if (samples.isEmpty()) null else AacTrack(f, samples)
    }

    // ---------- 4) remux ----------

    private fun remux(video: File, audio: AacTrack, out: File): Boolean {
        val extractor = MediaExtractor()
        extractor.setDataSource(video.absolutePath)
        val videoTrack = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: run { extractor.release(); return false }
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val muxVideo = muxer.addTrack(extractor.getTrackFormat(videoTrack))
        val muxAudio = muxer.addTrack(audio.format) // 编码器输出格式自带 csd-0
        muxer.start()
        extractor.selectTrack(videoTrack)

        val buf = ByteBuffer.allocate(1 shl 20)
        val info = MediaCodec.BufferInfo()
        var ai = 0
        var failed = false
        try {
            while (true) {
                info.presentationTimeUs = extractor.sampleTime
                if (info.presentationTimeUs < 0) break
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.flags = extractor.sampleFlags
                while (ai < audio.samples.size && audio.samples[ai].second <= info.presentationTimeUs) {
                    val (bytes, pts) = audio.samples[ai]
                    muxer.writeSampleData(muxAudio, ByteBuffer.wrap(bytes), MediaCodec.BufferInfo().apply {
                        this.size = bytes.size
                        this.presentationTimeUs = pts
                    })
                    ai++
                }
                muxer.writeSampleData(muxVideo, buf, info)
                extractor.advance()
            }
            while (ai < audio.samples.size) {
                val (bytes, pts) = audio.samples[ai]
                muxer.writeSampleData(muxAudio, ByteBuffer.wrap(bytes), MediaCodec.BufferInfo().apply {
                    this.size = bytes.size
                    this.presentationTimeUs = pts
                })
                ai++
            }
        } catch (e: IllegalStateException) {
            failed = true
        }
        runCatching { muxer.stop() }
        muxer.release()
        extractor.release()
        return !failed
    }

    private fun videoDurationUs(video: File): Long {
        val ex = MediaExtractor()
        return runCatching {
            ex.setDataSource(video.absolutePath)
            val track = (0 until ex.trackCount).first {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            ex.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION)
        }.getOrDefault(-1L).also { ex.release() }
    }
}

package com.tripreel.core.film.encode

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File

/**
 * H.264/H.265 编码器（Surface 输入）+ MP4 muxer。
 * 参数对齐 Travel-Story WebCodecs 路：约 16Mbps @1080p 级按面积缩放、2s 关键帧、faststart。
 *
 * 时间戳（P0-1 合成 pts）：Surface 通道的输入戳由系统按送帧墙钟打、公开 API 拿不到
 * 控制权，这里在 **输出侧重写**——每个输出样本 pts 改写为 writtenSamples × 1e6/fps。
 * 前提成立：本编码器无 B 帧（输出顺序=输入顺序、一帧一一对应），调用方保证
 * **每帧必送不跳帧**（输入戳恒增不会被丢），于是成片时长恒 = 帧数/fps，
 * 与抓帧快慢无关：抓帧慢=导出慢（自然背压），不再跳帧、不再慢放、不再需要墙钟节拍。
 * 真机验收不过就回滚本文件 + FilmEngine 帧循环（两文件）。
 */
class FilmEncoder(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitrateBps: Int? = null,
    private val outFile: File,
    private val mime: String = MIME,
) {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(mime)
    private val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

    lateinit var inputSurface: Surface
        private set

    private var trackIndex = -1
    private var muxerStarted = false
    private val bufferInfo = MediaCodec.BufferInfo()
    /** P0-1：已写样本计数，输出 pts 重写为 writtenSamples × frameUs（合成戳，不取墙钟）。 */
    private var writtenSamples = 0L
    private val frameUs = 1_000_000L / fps

    init {
        check(width % 2 == 0 && height % 2 == 0) { "编码尺寸必须为偶数" }
    }

    /** 按面积缩放码率：16Mbps @ 1920*1080；H.265 同画质省约四成，给 60% 码率即可。 */
    fun defaultBitrate(): Int = bitrateBps ?: run {
        val base = 16_000_000.0 * width * height / (1920.0 * 1080.0)
        val scaled = if (mime == MIME_HEVC) base * 0.6 else base
        scaled.toInt().coerceIn(2_000_000, 24_000_000)
    }

    fun start() {
        val format = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, defaultBitrate())
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        codec.start()
    }

    /**
     * 画一帧。lockCanvas 在编码器积压时阻塞——天然背压，不丢帧。
     */
    fun encodeFrame(draw: (android.graphics.Canvas) -> Unit) {
        val canvas = inputSurface.lockCanvas(null)
        try {
            draw(canvas)
        } finally {
            inputSurface.unlockCanvasAndPost(canvas)
        }
        drainEncoder(endOfStream = false)
    }

    fun finish() {
        codec.signalEndOfInputStream()
        drainEncoder(endOfStream = true)
        release()
    }

    private fun drainEncoder(endOfStream: Boolean) {
        var spins = 0
        while (true) {
            val idx = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000 else 0)
            when {
                idx >= 0 -> {
                    if (muxerStarted) {
                        if (bufferInfo.size > 0) {
                            // P0-1 合成 pts：无 B 帧一一对应，按输出序号重写时间戳
                            bufferInfo.presentationTimeUs = writtenSamples * frameUs
                            writtenSamples++
                            muxer.writeSampleData(trackIndex, codec.getOutputBuffer(idx)!!, bufferInfo)
                        }
                        codec.releaseOutputBuffer(idx, false)
                    }
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (muxerStarted) error("编码器格式只会变化一次")
                    trackIndex = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return
                    if (++spins > 2000) return // 20s 保险丝，绝不无限自旋
                    Thread.sleep(10)
                }
            }
        }
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        if (muxerStarted) runCatching { muxer.stop() }
        runCatching { muxer.release() }
    }

    companion object {
        const val MIME = "video/avc"
        const val MIME_HEVC = "video/hevc"

        /** 设备是否有 H.265 硬件编码器（决定「省空间模式」是否可选）。直接试建编码器，最稳。 */
        fun hevcEncoderAvailable(): Boolean = runCatching {
            val c = MediaCodec.createEncoderByType(MIME_HEVC)
            c.release()
            true
        }.getOrDefault(false)
    }
}

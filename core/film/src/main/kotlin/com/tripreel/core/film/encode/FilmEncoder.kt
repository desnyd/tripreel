package com.tripreel.core.film.encode

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File

/**
 * H.264 编码器（Surface 输入）+ MP4 muxer。
 * 参数对齐 Travel-Story WebCodecs 路：约 16Mbps @1080p 级按面积缩放、2s 关键帧、faststart。
 *
 * 时间戳说明：Android Surface 输入通道的 pts 由系统按送帧墙钟打戳，
 * 因此导出按 **实时节奏** 推进（每 1/fps 秒送一帧，调用方负责节拍）——
 * 与 MediaRecorder 路线同理；虚拟时钟保证的是逻辑确定性（镜头内容），
 * 节拍抖动 ±1 帧内可接受。若日后要逐帧 pts 控制，切 ByteBuffer + I420 手工喂。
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

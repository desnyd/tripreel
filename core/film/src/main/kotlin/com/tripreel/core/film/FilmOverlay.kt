package com.tripreel.core.film

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface

/**
 * 影片叠加层共享渲染器（预览 = 导出同一份代码，Travel-Story 字幕共享渲染器教训：
 * 描边防压缩糊字，纸感主题 Q22）。
 *
 * 纯 Canvas 函数：Compose 预览用 drawIntoCanvas 调它，导出把帧 Bitmap 交给它，
 * 保证用户所见即所导。
 */
object FilmOverlay {

    val PAPER: Int = Color.parseColor("#F6F1E4")
    val INK: Int = Color.parseColor("#26211A")
    private const val MAP_CREDIT = "地图数据 © 高德地图"
    val ACCENT: Int = Color.parseColor("#E4572E")

    /** 每帧由上层（导出器/预览）从 Timeline + 地图投影解析出来的绘制指令。 */
    data class Frame(
        /** "DAY 2 · 大理"；null 不画。 */
        val dayPill: String? = null,
        /** 底部字幕（媒体文案/站名/段信息）。 */
        val caption: String? = null,
        val captionSub: String? = null,
        /** 居中大字（Intro 行程名 / DayCard / Outro）。 */
        val title: String? = null,
        val subtitle: String? = null,
        /** 媒体画面（照片帧/视频抽帧），cover 绘制进安全区。 */
        val media: Bitmap? = null,
        /** 载具屏幕坐标（地图投影后）；null 不画。 */
        val vehicleScreenX: Float? = null,
        val vehicleScreenY: Float? = null,
        val vehicleHeadingDeg: Float? = null,
        val vehicleMode: com.tripreel.core.model.TransportMode? = null,
        /** 行进律动 [-1,1]（sin(虚拟时钟)），载具微浮微缩放显"活"。 */
        val vehicleBob: Float = 0f,
        /** Ken Burns 进度 0..1（照片场景内缓推近）；负值=静止。 */
        val kenBurns: Float = -1f,
        /** 媒体窗不透明度 0..1（场景首尾淡入淡出，转场不生硬）。 */
        val mediaAlpha: Float = 1f,
    )

    private val serif: Typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
    private val bold: Typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(160, 0, 0, 0)
    }
    private val mediaPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** 在 [canvas]（宽 w 高 h，像素）上绘制一帧叠加层。 */
    fun draw(canvas: Canvas, w: Int, h: Int, frame: Frame) {
        val unit = minOf(w, h) / 1080f // 以短边 1080 为设计基准
        frame.media?.let { drawMediaCover(canvas, it, w, h, unit, frame.kenBurns, frame.mediaAlpha) }

        frame.title?.let {
            drawCenteredText(canvas, it, w, h, 72f * unit, PAPER, INK, serif, frame.subtitle, unit)
        }

        frame.dayPill?.let {
            textPaint.typeface = bold
            textPaint.textSize = 30f * unit
            val tw = textPaint.measureText(it)
            val pad = 22f * unit
            val pillH = 56f * unit
            val left = 40f * unit
            val top = 40f * unit + statusBarInset(unit)
            bgPaint.color = PAPER
            canvas.drawRoundRect(RectF(left, top, left + tw + pad * 2, top + pillH), pillH / 2, pillH / 2, bgPaint)
            textPaint.color = INK
            canvas.drawText(it, left + pad, top + pillH * 0.72f, textPaint)
        }

        frame.vehicleMode?.let { m ->
            val x = frame.vehicleScreenX ?: return@let
            val y = frame.vehicleScreenY ?: return@let
            val r = minOf(w, h) * 0.055f // 徽标直径约短边 11%（参考片比例；旧 emoji 占 26% 过大）
            VehicleSprites.draw(canvas, m, x, y, r, frame.vehicleHeadingDeg ?: 0f, frame.vehicleBob)
        }

        if (frame.caption != null || frame.captionSub != null) {
            drawBottomCaption(canvas, w, h, frame.caption, frame.captionSub, unit)
        }
        drawMapCredit(canvas, w, h, unit)
    }

    /** 底图来源署名：每帧都有地图，预览和导出同一处画，不能只在某些场景出现。 */
    private fun drawMapCredit(canvas: Canvas, w: Int, h: Int, unit: Float) {
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = 20f * unit
        textPaint.textAlign = Paint.Align.RIGHT
        strokePaint.strokeWidth = 3f * unit
        matchStroke()
        val x = w - 24f * unit
        val y = h - 24f * unit
        canvas.drawText(MAP_CREDIT, x, y, strokePaint)
        textPaint.color = PAPER
        canvas.drawText(MAP_CREDIT, x, y, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun statusBarInset(unit: Float): Float = 24f * unit

    private fun drawMediaCover(canvas: Canvas, bmp: Bitmap, w: Int, h: Int, unit: Float, kenBurns: Float, alpha: Float) {
        // 媒体占画面中部竖窗（9:16 下 4:3 照片 cover 进 86% 宽、52% 高的圆角框）
        val margin = w * 0.07f
        val boxW = w - margin * 2
        val boxH = h * 0.52f
        val top = h * 0.16f
        val dst = RectF(margin, top, margin + boxW, top + boxH)
        val radius = 28f * unit
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.01f) return

        bgPaint.color = PAPER
        bgPaint.alpha = (255 * a).toInt()
        canvas.drawRoundRect(RectF(dst.left - 8f * unit, dst.top - 8f * unit, dst.right + 8f * unit, dst.bottom + 8f * unit), radius, radius, bgPaint)
        bgPaint.alpha = 255

        canvas.save()
        val clip = RectF(dst)
        canvas.clipRect(clip)
        // cover 缩放居中；Ken Burns：随进度缓推近 8% 并向右上微移（纪录片呼吸感）
        val kb = kenBurns.coerceIn(0f, 1f)
        val zoom = if (kenBurns >= 0f) 1f + 0.08f * kb else 1f
        val scale = maxOf(boxW / bmp.width, boxH / bmp.height) * zoom
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val panX = if (kenBurns >= 0f) (kb - 0.5f) * boxW * 0.04f else 0f
        val panY = if (kenBurns >= 0f) (0.5f - kb) * boxH * 0.04f else 0f
        val src = Rect(0, 0, bmp.width, bmp.height)
        val dstR = RectF(dst.centerX() - dw / 2 + panX, dst.centerY() - dh / 2 + panY, dst.centerX() + dw / 2 + panX, dst.centerY() + dh / 2 + panY)
        if (a >= 0.99f) {
            canvas.drawBitmap(bmp, src, dstR, null)
        } else {
            mediaPaint.alpha = (255 * a).toInt()
            canvas.drawBitmap(bmp, src, dstR, mediaPaint)
            mediaPaint.alpha = 255
        }
        canvas.restore()
    }

    private fun drawCenteredText(canvas: Canvas, text: String, w: Int, h: Int, size: Float, bg: Int, fg: Int, tf: Typeface, sub: String?, unit: Float) {
        textPaint.typeface = tf
        textPaint.textSize = size
        textPaint.textAlign = Paint.Align.CENTER
        val tw = textPaint.measureText(text)
        val boxW = minOf(tw + 90f * unit, w * 0.92f)
        val boxH = size * 1.5f + if (sub != null) size * 0.9f else 0f
        val top = h * 0.38f
        bgPaint.color = bg
        canvas.drawRoundRect(RectF(w / 2f - boxW / 2, top, w / 2f + boxW / 2, top + boxH), 20f * unit, 20f * unit, bgPaint)
        textPaint.color = fg
        val baseline = top + size * 1.05f
        drawTextFitted(canvas, text, w / 2f, baseline, boxW - 60f * unit)
        if (sub != null) {
            textPaint.textSize = size * 0.42f
            drawTextFitted(canvas, sub, w / 2f, baseline + size * 0.85f, boxW - 60f * unit)
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawBottomCaption(canvas: Canvas, w: Int, h: Int, caption: String?, sub: String?, unit: Float) {
        val baseY = h - 120f * unit
        caption?.let {
            textPaint.typeface = bold
            textPaint.textSize = 44f * unit
            textPaint.textAlign = Paint.Align.CENTER
            strokePaint.strokeWidth = 8f * unit
            val line = fitLine(it, textPaint, w * 0.88f)
            drawTextFitted(canvas, line, w / 2f, baseY, w * 0.88f)
            // 描边防压缩：先粗描边再填色（描边画笔的字号/字体/对齐必须和填色一致，否则描的是另一行小字）
            matchStroke()
            canvas.drawText(line, w / 2f, baseY, strokePaint)
            textPaint.color = PAPER
            canvas.drawText(line, w / 2f, baseY, textPaint)
        }
        sub?.let {
            textPaint.typeface = serif
            textPaint.textSize = 30f * unit
            textPaint.textAlign = Paint.Align.CENTER
            strokePaint.strokeWidth = 6f * unit
            val line = fitLine(it, textPaint, w * 0.88f)
            matchStroke()
            canvas.drawText(line, w / 2f, baseY + 52f * unit, strokePaint)
            textPaint.color = PAPER
            canvas.drawText(line, w / 2f, baseY + 52f * unit, textPaint)
            textPaint.textAlign = Paint.Align.LEFT
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun matchStroke() {
        strokePaint.typeface = textPaint.typeface
        strokePaint.textSize = textPaint.textSize
        strokePaint.textAlign = textPaint.textAlign
    }

    /** 过长截断加省略号。 */
    private fun fitLine(s: String, paint: Paint, maxW: Float): String {
        if (paint.measureText(s) <= maxW) return s
        var end = s.length
        while (end > 1 && paint.measureText(s.substring(0, end) + "…") > maxW) end--
        return s.substring(0, end) + "…"
    }

    private fun drawTextFitted(canvas: Canvas, s: String, cx: Float, baseline: Float, maxW: Float) {
        val line = fitLine(s, textPaint, maxW)
        textPaint.color = textPaint.color // keep
        canvas.drawText(line, cx, baseline, textPaint)
    }

    /** 载具 emoji（按 TransportKind）。 */
    fun glyphFor(kind: com.tripreel.core.model.TransportKind, mode: com.tripreel.core.model.TransportMode): String = VehicleGlyphs.glyphFor(kind, mode)

    /** emoji 字形默认车头朝向补偿，见 [VehicleGlyphs.headingOffset]。 */
    fun glyphHeadingOffset(glyph: String): Float = VehicleGlyphs.headingOffset(glyph)
}

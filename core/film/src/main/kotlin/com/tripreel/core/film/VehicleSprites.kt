package com.tripreel.core.film

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.tripreel.core.model.TransportMode

/**
 * 矢量载具徽标（参考 Travel-Story 成片：深色圆片 + 白色图形 + 投影，
 * 取代大号 emoji——emoji 依赖设备字体且过大显卡通，真机对比参考片后的裁决）。
 *
 * 图形一律车头朝上（北）绘制，由调用方按 heading 旋转；圆片本身不转。
 */
object VehicleSprites {

    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 38, 33, 26) }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 0, 0, 0) }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(210, 246, 241, 228)
    }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 38, 33, 26) }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }

    /**
     * 在 (cx, cy) 画直径约 2r 的载具徽标。
     * [bob] ∈ [-1,1]：行进律动（上下微浮+微缩放），让载具"活"起来。
     */
    fun draw(canvas: Canvas, mode: TransportMode, cx: Float, cy: Float, r: Float, headingDeg: Float, bob: Float) {
        canvas.drawCircle(cx, cy + r * 0.12f, r * 1.04f, shadowPaint)
        canvas.drawCircle(cx, cy, r, chipPaint)
        ringPaint.strokeWidth = r * 0.07f
        canvas.drawCircle(cx, cy, r * 0.965f, ringPaint)

        canvas.save()
        canvas.translate(cx, cy + bob * r * 0.05f)
        val s = 1f + 0.03f * bob
        canvas.scale(s, s)
        canvas.rotate(headingDeg)
        when (mode) {
            TransportMode.Car, TransportMode.Taxi -> drawCar(canvas, r)
            TransportMode.Bus -> drawBus(canvas, r)
            TransportMode.Rv -> drawRv(canvas, r)
            TransportMode.HighspeedRail -> drawBullet(canvas, r)
            TransportMode.Train, TransportMode.Subway -> drawTrain(canvas, r)
            TransportMode.Flight -> drawPlane(canvas, r)
            TransportMode.Ferry, TransportMode.Cruise -> drawBoat(canvas, r)
            TransportMode.Walk -> drawWalker(canvas, r)
            TransportMode.Bicycle -> drawBicycle(canvas, r)
            TransportMode.Other -> drawCar(canvas, r)
        }
        canvas.restore()
    }

    /** 小汽车（俯视）：车身+前挡风+四角车轮。 */
    private fun drawCar(canvas: Canvas, r: Float) {
        val w = r * 0.52f
        val h = r * 0.82f
        strokePaint.strokeWidth = r * 0.14f
        // 四轮
        canvas.drawLine(-w, -h * 0.55f, -w, -h * 0.15f, strokePaint)
        canvas.drawLine(w, -h * 0.55f, w, -h * 0.15f, strokePaint)
        canvas.drawLine(-w, h * 0.2f, -w, h * 0.6f, strokePaint)
        canvas.drawLine(w, h * 0.2f, w, h * 0.6f, strokePaint)
        inkPaint.pathEffect = null
        canvas.drawRoundRect(RectF(-w * 0.8f, -h, w * 0.8f, h), r * 0.22f, r * 0.28f, inkPaint)
        // 前挡风（挖空成芯片色）
        canvas.drawRoundRect(RectF(-w * 0.55f, -h * 0.62f, w * 0.55f, -h * 0.2f), r * 0.1f, r * 0.1f, cutPaint)
        // 后窗
        canvas.drawRoundRect(RectF(-w * 0.5f, h * 0.35f, w * 0.5f, h * 0.66f), r * 0.08f, r * 0.08f, cutPaint)
    }

    /** 大巴：更长车身两排窗。 */
    private fun drawBus(canvas: Canvas, r: Float) {
        val w = r * 0.5f
        val h = r * 0.95f
        canvas.drawRoundRect(RectF(-w, -h, w, h), r * 0.16f, r * 0.2f, inkPaint)
        canvas.drawRoundRect(RectF(-w * 0.66f, -h * 0.8f, w * 0.66f, -h * 0.5f), r * 0.08f, r * 0.08f, cutPaint)
        canvas.drawRect(RectF(-w * 0.66f, -h * 0.25f, w * 0.66f, -h * 0.05f), cutPaint)
        canvas.drawRect(RectF(-w * 0.66f, h * 0.1f, w * 0.66f, h * 0.3f), cutPaint)
        canvas.drawRect(RectF(-w * 0.66f, h * 0.45f, w * 0.66f, h * 0.65f), cutPaint)
    }

    /** 房车：车头+生活舱双色块。 */
    private fun drawRv(canvas: Canvas, r: Float) {
        val w = r * 0.52f
        val h = r * 0.92f
        canvas.drawRoundRect(RectF(-w, -h, w, h), r * 0.18f, r * 0.18f, inkPaint)
        canvas.drawRoundRect(RectF(-w * 0.7f, -h * 0.82f, w * 0.7f, -h * 0.42f), r * 0.1f, r * 0.1f, cutPaint)
        canvas.drawRect(RectF(-w * 0.7f, -h * 0.1f, w * 0.7f, h * 0.7f), cutPaint)
        inkPaint.pathEffect = null
        canvas.drawRect(RectF(-w * 0.5f, h * 0.05f, w * 0.5f, h * 0.55f), inkPaint)
    }

    /** 高铁：尖头流线（俯视）。 */
    private fun drawBullet(canvas: Canvas, r: Float) {
        val w = r * 0.42f
        val h = r * 0.98f
        val p = Path()
        p.moveTo(0f, -h)
        p.cubicTo(w * 0.9f, -h * 0.55f, w, -h * 0.2f, w, h * 0.72f)
        p.lineTo(w, h * 0.86f)
        p.quadTo(w, h, w * 0.7f, h)
        p.lineTo(-w * 0.7f, h)
        p.quadTo(-w, h, -w, h * 0.86f)
        p.lineTo(-w, h * 0.72f)
        p.cubicTo(-w, -h * 0.2f, -w * 0.9f, -h * 0.55f, 0f, -h)
        p.close()
        canvas.drawPath(p, inkPaint)
        // 驾驶窗 + 车厢窗带
        canvas.drawRoundRect(RectF(-w * 0.5f, -h * 0.52f, w * 0.5f, -h * 0.3f), r * 0.08f, r * 0.08f, cutPaint)
        canvas.drawRect(RectF(-w * 0.55f, -h * 0.05f, w * 0.55f, h * 0.12f), cutPaint)
        canvas.drawRect(RectF(-w * 0.55f, h * 0.3f, w * 0.55f, h * 0.47f), cutPaint)
    }

    /** 普通火车/地铁：圆角长车体。 */
    private fun drawTrain(canvas: Canvas, r: Float) {
        val w = r * 0.44f
        val h = r * 0.95f
        canvas.drawRoundRect(RectF(-w, -h, w, h), r * 0.24f, r * 0.2f, inkPaint)
        canvas.drawRoundRect(RectF(-w * 0.6f, -h * 0.8f, w * 0.6f, -h * 0.55f), r * 0.08f, r * 0.08f, cutPaint)
        canvas.drawRect(RectF(-w * 0.6f, -h * 0.25f, w * 0.6f, -h * 0.05f), cutPaint)
        canvas.drawRect(RectF(-w * 0.6f, h * 0.1f, w * 0.6f, h * 0.3f), cutPaint)
        canvas.drawRect(RectF(-w * 0.6f, h * 0.45f, w * 0.6f, h * 0.65f), cutPaint)
    }

    /** 飞机（俯视）：机身+后掠主翼+平尾。 */
    private fun drawPlane(canvas: Canvas, r: Float) {
        val s = r * 0.95f
        val p = Path()
        // 机身
        p.moveTo(0f, -s)
        p.quadTo(s * 0.16f, -s * 0.6f, s * 0.13f, -s * 0.1f)
        p.lineTo(s * 0.13f, s * 0.55f)
        p.lineTo(-s * 0.13f, s * 0.55f)
        p.lineTo(-s * 0.13f, -s * 0.1f)
        p.quadTo(-s * 0.16f, -s * 0.6f, 0f, -s)
        p.close()
        // 主翼（后掠）
        p.moveTo(s * 0.1f, -s * 0.05f)
        p.lineTo(s * 0.85f, s * 0.42f)
        p.lineTo(s * 0.85f, s * 0.56f)
        p.lineTo(s * 0.1f, s * 0.3f)
        p.close()
        p.moveTo(-s * 0.1f, -s * 0.05f)
        p.lineTo(-s * 0.85f, s * 0.42f)
        p.lineTo(-s * 0.85f, s * 0.56f)
        p.lineTo(-s * 0.1f, s * 0.3f)
        p.close()
        // 平尾
        p.moveTo(s * 0.08f, s * 0.62f)
        p.lineTo(s * 0.4f, s * 0.86f)
        p.lineTo(s * 0.4f, s * 0.94f)
        p.lineTo(s * 0.06f, s * 0.82f)
        p.close()
        p.moveTo(-s * 0.08f, s * 0.62f)
        p.lineTo(-s * 0.4f, s * 0.86f)
        p.lineTo(-s * 0.4f, s * 0.94f)
        p.lineTo(-s * 0.06f, s * 0.82f)
        p.close()
        canvas.drawPath(p, inkPaint)
    }

    /** 船（俯视）：尖艏船体+甲板+驾驶舱。 */
    private fun drawBoat(canvas: Canvas, r: Float) {
        val w = r * 0.5f
        val h = r * 0.9f
        val p = Path()
        p.moveTo(0f, -h)
        p.quadTo(w, -h * 0.35f, w, h * 0.4f)
        p.quadTo(w, h, 0f, h)
        p.quadTo(-w, h, -w, h * 0.4f)
        p.quadTo(-w, -h * 0.35f, 0f, -h)
        p.close()
        canvas.drawPath(p, inkPaint)
        canvas.drawRoundRect(RectF(-w * 0.55f, -h * 0.1f, w * 0.55f, h * 0.55f), r * 0.12f, r * 0.12f, cutPaint)
        inkPaint.pathEffect = null
        canvas.drawRoundRect(RectF(-w * 0.32f, -h * 0.02f, w * 0.32f, h * 0.3f), r * 0.08f, r * 0.08f, inkPaint)
    }

    /** 步行小人：头+摆臂迈腿。 */
    private fun drawWalker(canvas: Canvas, r: Float) {
        val s = r * 0.9f
        canvas.drawCircle(0f, -s * 0.62f, s * 0.2f, inkPaint)
        strokePaint.strokeWidth = s * 0.16f
        canvas.drawLine(0f, -s * 0.36f, 0f, s * 0.12f, strokePaint)
        // 手臂
        canvas.drawLine(0f, -s * 0.28f, -s * 0.34f, -s * 0.02f, strokePaint)
        canvas.drawLine(0f, -s * 0.28f, s * 0.3f, -s * 0.12f, strokePaint)
        // 腿（迈步）
        canvas.drawLine(0f, s * 0.12f, -s * 0.28f, s * 0.72f, strokePaint)
        canvas.drawLine(0f, s * 0.12f, s * 0.24f, s * 0.7f, strokePaint)
    }

    /** 骑行：两轮+车架。 */
    private fun drawBicycle(canvas: Canvas, r: Float) {
        val s = r * 0.85f
        strokePaint.strokeWidth = s * 0.1f
        canvas.drawCircle(0f, -s * 0.55f, s * 0.3f, strokePaint)
        canvas.drawCircle(0f, s * 0.55f, s * 0.3f, strokePaint)
        canvas.drawLine(0f, -s * 0.55f, 0f, s * 0.55f, strokePaint)
        canvas.drawLine(-s * 0.22f, -s * 0.1f, s * 0.22f, -s * 0.1f, strokePaint)
    }
}

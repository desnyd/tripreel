package com.tripreel.app.ui.poster

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.tripreel.core.domain.checkup.RoadbookNumbers
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip

/**
 * 路书海报（纸感长图）：把行程渲染成一张可直接发朋友圈/小红书的竖版图。
 * 纸感只属于「作品」——影片、路书、足迹卡、海报四处，App 界面走玻璃晨光。
 * 纯 Canvas 渲染，无 Compose/网络依赖，可 JVM 外测结构（Android 单测可跑 Bitmap）。
 */
object RoadbookPoster {

    private const val W = 1080
    private const val MARGIN = 90f

    fun render(
        trip: Trip,
        days: List<Day>,
        stops: List<Stop>,
        legs: List<Leg>,
        score: Int?,
        mapPng: ByteArray?,
        generatedAt: String,
    ): Bitmap {
        val ink = Color.parseColor("#26211A")
        val soft = Color.parseColor("#6E6A64")
        val accent = Color.parseColor("#E4572E")
        val line = Color.parseColor("#D9D5CD")

        val titleP = paint(ink, 62f, bold = true)
        val metaP = paint(soft, 32f)
        val dayP = paint(ink, 40f, bold = true)
        val dayDateP = paint(accent, 30f, bold = true)
        val timeP = paint(ink, 32f, bold = true)
        val nameP = paint(ink, 34f)
        val legP = paint(soft, 27f)
        val footP = paint(soft, 28f)

        val stopsByDay = stops.groupBy { it.dayId }
        val legFrom = legs.associateBy { it.fromStopId }
        val orderedDays = days.sortedBy { it.index }

        val mapBmp = mapPng?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val mapH = if (mapBmp != null) ((W - 2 * MARGIN) * mapBmp.height / mapBmp.width.toFloat()) else 0f

        // 先量高再画：头部 + 地图 + 每天(标题+站点+腿) + 页脚
        var h = 150 + 78 + 60 // 顶部留白 + 标题 + 元信息
        if (mapBmp != null) h += mapH.toInt() + 56
        val dayHeights = orderedDays.map { d ->
            val n = stopsByDay[d.id].orEmpty().size
            76 + n * 62 + (n - 1).coerceAtLeast(0) * 40 + 34
        }
        h += dayHeights.sum()
        h += 170
        val bmp = Bitmap.createBitmap(W, h.coerceAtLeast(1200), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.parseColor("#F6F1E4"))

        var y = 150f
        c.drawText(ellipsize(trip.name, titleP, W - 2 * MARGIN), MARGIN, y, titleP)
        y += 78f
        val meta = buildString {
            append("${trip.days}天")
            trip.startDate?.let { append(" · $it 出发") }
            trip.destination?.let { append(" · $it") }
            if (trip.travelers > 1) append(" · ${trip.travelers}人")
            score?.let { append(" · 体检 $it 分") }
        }
        c.drawText(meta, MARGIN, y, metaP)
        y += 44f
        c.drawLine(MARGIN, y, W - MARGIN, y, paint(line, 0f).apply { strokeWidth = 2f })
        y += 60f

        if (mapBmp != null) {
            val dst = RectF(MARGIN, y, W - MARGIN, y + mapH)
            c.save()
            val clip = RectF(dst)
            clip.inset(-8f, -8f)
            c.clipPath(android.graphics.Path().apply { addRoundRect(clip, 28f, 28f, android.graphics.Path.Direction.CW) })
            c.drawBitmap(mapBmp, null, dst, paint(Color.WHITE, 0f))
            c.restore()
            c.drawRoundRect(RectF(MARGIN - 8, y - 8, W - MARGIN + 8, y + mapH + 8), 32f, 32f,
                paint(Color.TRANSPARENT, 0f).apply { style = android.graphics.Paint.Style.STROKE; color = line; strokeWidth = 3f })
            y += mapH + 56f
        }

        for ((i, d) in orderedDays.withIndex()) {
            if (y > h - 260) {
                c.drawText("……", MARGIN, y, nameP)
                break
            }
            val head = "DAY ${d.index}" + (d.title?.let { "  $it" } ?: "")
            c.drawText(ellipsize(head, dayP, W - 2 * MARGIN - 220), MARGIN, y, dayP)
            d.date?.let { c.drawText(it.takeLast(5).replace("-", "/"), W - MARGIN - dayDateP.measureText(it), y, dayDateP) }
            y += 76f
            val ds = stopsByDay[d.id].orEmpty().sortedBy { it.order }
            for ((j, s) in ds.withIndex()) {
                val time = s.startMinutes?.let { RoadbookNumbers.clock(it) } ?: "　"
                c.drawText(time, MARGIN, y, timeP)
                val nameX = MARGIN + 150f
                val typeTag = when (s.type.name) {
                    "Hotel" -> "🛏"
                    "Restaurant" -> "🍜"
                    "TransitHub" -> "🚉"
                    else -> ""
                }
                c.drawText(ellipsize("$typeTag ${s.name}".trim(), nameP, W - MARGIN - nameX), nameX, y, nameP)
                y += 62f
                if (j < ds.lastIndex) {
                    val leg = legFrom[s.id]
                    val label = leg?.let { l ->
                        val km = (l.planned?.distanceKm ?: l.actual?.distanceKm)?.let { " ${it.toInt()}km" } ?: ""
                        "↳ ${l.mode.label}$km"
                    } ?: "↳"
                    c.drawText(label, nameX, y + 8f, legP)
                    y += 40f
                }
            }
            y += 34f
            if (i < orderedDays.lastIndex) {
                c.drawLine(MARGIN, y - 14f, W - MARGIN, y - 14f, paint(line, 0f).apply { strokeWidth = 2f })
            }
        }

        c.drawLine(MARGIN, h - 150f, W - MARGIN, h - 150f, paint(line, 0f).apply { strokeWidth = 2f })
        c.drawText("tripreel · $generatedAt 生成 · 一句话规划行程，行后一键成片", MARGIN, h - 90f, footP)
        return bmp
    }

    private fun paint(color: Int, size: Float, bold: Boolean = false) = Paint().apply {
        isAntiAlias = true
        this.color = color
        textSize = size
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    private fun ellipsize(text: String, p: Paint, maxW: Float): String {
        if (p.measureText(text) <= maxW) return text
        var cut = text
        while (cut.isNotEmpty() && p.measureText("$cut…") > maxW) cut = cut.dropLast(1)
        return "$cut…"
    }
}

package com.tripreel.core.track

import java.time.Instant

/**
 * GPX 写出（App 内录轨迹 → 复用 GpxParser/GpxAssign 导入管线）。
 * 与 [GpxParser] 成对：写出必能被解析（有往返测试锁定）。
 */
object GpxWriter {

    fun toGpx(name: String?, points: List<TrackPoint>): String {
        require(points.size >= 2) { "轨迹点不足两个" }
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<gpx version="1.1" creator="tripreel" xmlns="http://www.topografix.com/GPX/1/1">""")
            appendLine("  <trk>")
            name?.let { appendLine("    <name>${esc(it)}</name>") }
            appendLine("    <trkseg>")
            points.forEach { p ->
                append("""      <trkpt lat="${p.coord.lat}" lon="${p.coord.lng}">""")
                p.eleM?.let { append("<ele>$it</ele>") }
                p.epochMs?.let { append("<time>${Instant.ofEpochMilli(it)}</time>") }
                appendLine("</trkpt>")
            }
            appendLine("    </trkseg>")
            appendLine("  </trk>")
            appendLine("</gpx>")
        }
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
}

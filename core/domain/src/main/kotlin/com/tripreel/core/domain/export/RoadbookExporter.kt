package com.tripreel.core.domain.export

import com.tripreel.core.domain.checkup.RoadbookNumbers.clock
import com.tripreel.core.domain.checkup.RoadbookNumbers.kmDuration
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportKind
import com.tripreel.core.model.Trip

/**
 * 单文件 HTML 路书导出（Q13）。确定性渲染：同输入必同输出（generatedAt 显式传入）。
 * 缺字段不渲染（仓库A教训）；数字带查询日期；高德按钮走 amapuri scheme（GCJ-02 坐标由调用方注入转换）。
 */
object RoadbookExporter {

    fun render(
        trip: Trip,
        days: List<Day>,
        stops: List<Stop>,
        legs: List<Leg>,
        gcj: (LatLng) -> LatLng,
        generatedAt: String,
        /** dayIndex → data:image/png;base64,… 静态地图（高德 Key 可用时由调用方抓取；缺则纯文字版）。 */
        dayImages: Map<Int, String> = emptyMap(),
    ): String {
        val stopsByDay = stops.groupBy { it.dayId }
        val legById = legs.associateBy { it.fromStopId }
        val provDates = collectProvenanceDays(days, stops, legs)
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
            .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            .append("<title>").append(escape(trip.name)).append(" · 路书</title>")
            .append("<style>")
            .append(":root{--paper:#F6F1E4;--ink:#26211A;--accent:#E4572E;}")
            .append("body{background:var(--paper);color:var(--ink);font-family:'Noto Sans SC',sans-serif;margin:0;padding:16px;max-width:720px;margin-inline:auto;line-height:1.6}")
            .append("h1{font-size:24px;margin:8px 0}h2{font-size:18px;color:var(--accent);border-bottom:2px solid var(--accent);padding-bottom:4px;margin-top:28px}")
            .append(".stop{margin:10px 0;padding:10px 12px;background:#fff;border-left:3px solid var(--accent);border-radius:4px}")
            .append(".stop .time{color:var(--accent);font-weight:700;margin-right:8px}")
            .append(".stop .meta{font-size:13px;color:#6b6156;margin-top:2px}")
            .append(".leg{font-size:13px;color:#6b6156;margin:2px 0 2px 24px}")
            .append("a{color:var(--accent);text-decoration:none;font-size:12px;margin-left:6px}")
            .append(".foot{font-size:12px;color:#6b6156;margin-top:32px;border-top:1px dashed #c9bfae;padding-top:8px}")
            .append("</style></head><body>")
        sb.append("<h1>").append(escape(trip.name))
        trip.origin?.let { if (it.isNotBlank()) sb.append(" <small>").append(escape(it)).append(" 出发</small>") }
        sb.append("</h1>")
        sb.append("<p>").append(trip.days).append("天")
        trip.startDate?.let { if (it.isNotBlank()) sb.append(" · ").append(escape(it)) }
        if (trip.travelers > 1) sb.append(" · ").append(trip.travelers).append("人同行")
        sb.append("</p>")

        for (d in days.sortedBy { it.index }) {
            sb.append("<h2>Day ").append(d.index)
            d.title?.let { if (it.isNotBlank()) sb.append(" · ").append(escape(it)) }
            d.weather?.let { w ->
                sb.append(" <small>").append(escape(w.text))
                val low = w.lowC
                val high = w.highC
                if (low != null) sb.append(" $low~")
                if (high != null) sb.append(if (low == null) " $high" else "$high")
                sb.append("℃</small>")
            }
            sb.append("</h2>")
            dayImages[d.index]?.let { uri ->
                sb.append("<img src=\"").append(uri)
                    .append("\" alt=\"Day ").append(d.index).append(" 路线图\"")
                    .append(" style=\"width:100%;border-radius:6px;margin:6px 0;border:1px solid #c9bfae\">")
            }
            val dayStops = stopsByDay[d.id].orEmpty().sortedBy { it.order }
            for (s in dayStops) {
                sb.append("<div class=\"stop\">")
                val t0 = s.startMinutes
                if (t0 != null) {
                    sb.append("<span class=\"time\">").append(clock(t0))
                    val t1 = s.endMinutes
                    if (t1 != null) sb.append("–").append(clock(t1))
                    sb.append("</span>")
                }
                sb.append(escape(s.name))
                // ADR-0004 规则2：未校验站可进路书（用户手填合法），但必须显式标待定位
                if (!s.verified) sb.append(" <small style=\"color:#b4552d\">⚠️待定位</small>")
                val pid = s.amapPoiId
                val c = s.coord
                if (pid != null && c != null) {
                    val g = gcj(c)
                    sb.append("<a href=\"amapuri://poi/detail?poiname=").append(escape(s.name))
                        .append("&lat=").append(g.lat).append("&lon=").append(g.lng)
                        .append("&poiid=").append(escape(pid)).append("\">高德</a>")
                }
                val ticket = s.ticketYuan
                if (ticket != null && ticket > 0) {
                    sb.append("<div class=\"meta\">门票 ").append(trimNum(ticket)).append("元")
                    val qd = s.ticketProvenance?.queriedAt
                    sb.append(if (qd != null) "（$qd 查询）" else "（AI预估，购票前核实）")
                    sb.append("</div>")
                }
                s.intro?.let { if (it.isNotBlank()) sb.append("<div class=\"meta\">").append(escape(it)).append("</div>") }
                s.notes?.let { if (it.isNotBlank()) sb.append("<div class=\"meta\">").append(escape(it)).append("</div>") }
                sb.append("</div>")
                legById[s.id]?.let { leg -> appendLeg(sb, leg, gcj) }
            }
        }

        if (trip.avoidList.isNotEmpty()) {
            sb.append("<p><b>不想去：</b>").append(trip.avoidList.joinToString("、") { escape(it) }).append("</p>")
        }
        sb.append("<div class=\"foot\">tripreel 生成于 ").append(escape(generatedAt))
        if (provDates.isNotEmpty()) sb.append(" · 实测数据查询日期：").append(provDates.joinToString("、"))
        sb.append(" · 标「约」为估算，其余为高德路径实测</div></body></html>")
        return sb.toString()
    }

    private fun appendLeg(sb: StringBuilder, leg: Leg, gcj: (LatLng) -> LatLng) {
        val g = leg.planned
        val dist = g?.distanceKm
        val dur = g?.durationMin
        val label = when {
            dist == null || dur == null -> leg.note ?: return
            g.source == RouteSource.Planned -> kmDuration(dist, dur)
            g.source == RouteSource.StraightLine -> "约" + kmDuration(dist, dur)
            else -> leg.note ?: return
        }
        sb.append("<div class=\"leg\">→ ").append(escape(leg.mode.name)).append(" ").append(label)
        val pts = g?.points
        if (pts != null && pts.isNotEmpty()) {
            sb.append(" <a href=\"").append(routeUri(leg, gcj)).append("\">导航</a>")
        }
        sb.append("</div>")
    }

    /** amapuri 路线规划：公路 t=1 驾车，其余 t=0 公交。坐标 GCJ-02。 */
    private fun routeUri(leg: Leg, gcj: (LatLng) -> LatLng): String {
        val from = leg.planned?.points?.firstOrNull()?.let(gcj)
        val to = leg.planned?.points?.lastOrNull()?.let(gcj)
        val t = if (leg.mode.kind == TransportKind.Road) "1" else "0"
        return "amapuri://route/plan/?slat=" + (from?.lat ?: "") + "&slon=" + (from?.lng ?: "") +
            "&dlat=" + (to?.lat ?: "") + "&dlon=" + (to?.lng ?: "") + "&t=" + t + "&dev=0&m=0"
    }

    private fun collectProvenanceDays(days: List<Day>, stops: List<Stop>, legs: List<Leg>): List<String> =
        (days.mapNotNull { it.weather?.provenance?.queriedAt } +
            stops.mapNotNull { it.ticketProvenance?.queriedAt } +
            legs.mapNotNull { it.planned?.provenance?.queriedAt } +
            legs.mapNotNull { it.actual?.provenance?.queriedAt })
            .distinct().sorted()

    private fun trimNum(v: Double): String = if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()

    internal fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

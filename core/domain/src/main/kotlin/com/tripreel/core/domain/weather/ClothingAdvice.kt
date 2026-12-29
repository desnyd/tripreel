package com.tripreel.core.domain.weather

import com.tripreel.core.model.WeatherInfo

/**
 * 天气 → 穿衣与注意事项。
 *
 * 用确定性规则而不是让模型写：同样的天气永远给同样的建议，可测、可解释、离线可用，
 * 也不会出现模型把 5℃ 说成「穿短袖」。日间看最高温，早晚看最低温，温差大单独提示。
 */
object ClothingAdvice {

    data class Advice(val outfit: String, val notes: List<String>)

    private class Band(val name: String, val outfit: String)

    private fun band(t: Int): Band = when {
        t >= 33 -> Band("酷热", "短袖短裤，选透气速干面料")
        t >= 28 -> Band("炎热", "短袖 + 短裤/薄裙")
        t >= 22 -> Band("舒适偏暖", "短袖或薄长袖，备一件薄外套")
        t >= 16 -> Band("微凉", "长袖 + 薄外套/针织衫")
        t >= 10 -> Band("偏凉", "风衣或厚外套 + 长裤，里面卫衣/毛衣")
        t >= 4 -> Band("寒冷", "棉服/薄羽绒 + 保暖内衣，围巾")
        else -> Band("严寒", "厚羽绒 + 保暖内衣 + 围巾手套帽子，鞋袜要防寒")
    }

    /** 单日建议；既无温度也无天气文字返回 null——没数据就不给建议，宁缺勿编。 */
    fun forDay(w: WeatherInfo?): Advice? {
        if (w == null) return null
        val high = w.highC
        val low = w.lowC
        val text = w.text
        if (high == null && low == null && text.isBlank()) return null

        val outfit = when {
            high != null -> band(high).outfit
            low != null -> band(low + 6).outfit // 只有最低温：白天按约高 6℃ 估
            else -> "按当天天气准备"
        }
        val notes = ArrayList<String>()
        if (high != null && low != null) {
            val spread = high - low
            if (spread >= 12) notes += "昼夜温差 ${spread}℃，洋葱式穿搭：早晚按 ${low}℃（${band(low).name}）加外套"
            else if (low <= 5 && high >= 12) notes += "早晚只有 ${low}℃，出门带外套"
        }
        if (text.contains("雨")) {
            notes += if (text.contains("暴") || text.contains("大雨")) "大到暴雨：防水外套 + 防水鞋，户外景点备好室内方案"
            else "有雨：带折叠伞/雨衣，鞋选防滑防水"
        }
        if (text.contains("雪")) notes += "有雪：防滑保暖鞋，路面结冰自驾要谨慎"
        if (text.contains("雷")) notes += "有雷暴：避开山顶和空旷水边"
        if (text.contains("雾") || text.contains("霾")) notes += "能见度低/空气差：备口罩，自驾放慢"
        if (text.contains("沙尘")) notes += "沙尘：口罩 + 护目"
        if (text.contains("风") && !text.contains("无风")) notes += "有风：带防风外套，海边和高处体感更冷"
        val hot = (high ?: Int.MIN_VALUE)
        if (hot >= 28 && (text.contains("晴") || text.isBlank())) notes += "日照强：防晒霜、遮阳帽、墨镜，多补水"
        else if (hot >= 33) notes += "高温：避开正午户外，多补水防中暑"
        return Advice(outfit, notes.distinct())
    }

    /**
     * 全程注意事项：温度区间、温差、雨雪天数，加海拔与「气候参考」口径提醒。
     * @param altitudeM 目的地海拔（米），null = 平原/未知
     */
    fun tripNotes(weathers: List<WeatherInfo?>, altitudeM: Double?): List<String> {
        val ws = weathers.filterNotNull()
        val out = ArrayList<String>()
        val lows = ws.mapNotNull { it.lowC }
        val highs = ws.mapNotNull { it.highC }
        if (lows.isNotEmpty() && highs.isNotEmpty()) {
            val lo = lows.min()
            val hi = highs.max()
            out += "全程气温约 $lo~${hi}℃"
            if (hi - lo >= 15) out += "行程内温差大，衣物以可叠穿为主"
        }
        val wet = ws.count { it.text.contains("雨") || it.text.contains("雪") }
        if (wet > 0) out += "共 $wet 天有雨雪，常备折叠伞，景点安排留室内备选"
        if (altitudeM != null && altitudeM >= 2500) {
            out += "目的地海拔约 ${altitudeM.toInt()}m：到达首日少活动、多喝水，常备高反药（遵医嘱），紫外线强"
        }
        if (ws.any { it.isClimateReference }) {
            out += "部分日期是「气候参考」（典型气温，非实时预报），出发前 3-4 天请刷新天气换成真实预报"
        }
        return out
    }
}

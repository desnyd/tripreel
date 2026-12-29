package com.tripreel.core.domain.poi

/**
 * 高德搜到的第一条是不是用户要的那个地方。
 * 搜索接口几乎总会返回点什么（同名外地景点、「XX停车场」「XX酒店」），「有结果」不等于「找对了」。
 * 只有名称和城市都对得上才算匹配；对不上的标为「疑似」交给用户确认，不自动当真。
 */
object PoiMatch {

    private val NOISE = Regex("[\\s·•・()（）\\[\\]【】「」《》\\-—_,，.。]")
    private val CITY_SUFFIX = Regex("(市|地区|盟|区|县)$")

    /** 命中名比要找的名字多出这些词，说明找到的是附属设施或商户，而不是地点本身。 */
    private val SUB_PLACE = Regex("(店|酒店|宾馆|客栈|民宿|停车场|公交站|地铁站|售票处|检票口|入口|出口|游客中心|洗手间|卫生间|小区|公寓|公司|商场|购物中心)")

    fun confident(wantedName: String, wantedCity: String?, hitName: String, hitCity: String?, hitDistrict: String? = null): Boolean =
        nameMatches(wantedName, hitName) && cityMatches(wantedCity, hitCity, hitDistrict)

    private fun nameMatches(wanted: String, hit: String): Boolean {
        val w = NOISE.replace(wanted, "").lowercase()
        val h = NOISE.replace(hit, "").lowercase()
        return when {
            w.isEmpty() || h.length < 2 -> false
            w == h -> true
            h in w -> h.length * 2 > w.length // 「丽江大研古镇」→「大研古镇」可以；「西湖断桥」→「西湖」太笼统
            w in h -> !SUB_PLACE.containsMatchIn(h.replaceFirst(w, ""))
            else -> false
        }
    }

    private fun cityMatches(wanted: String?, vararg hits: String?): Boolean {
        val w = CITY_SUFFIX.replace(wanted.orEmpty().trim(), "")
        val known = hits.mapNotNull { h -> h?.let { CITY_SUFFIX.replace(it.trim(), "") }?.takeIf { it.isNotEmpty() } }
        // 任何一边不知道城市就无从反驳
        return w.isEmpty() || known.isEmpty() || known.any { it in w || w in it }
    }
}

package com.tripreel.core.domain.export

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.TransportKind
import com.tripreel.core.model.TransportMode

/**
 * 拉起高德导航的链接。坐标必须已转成 GCJ-02（dev=0 表示「不用再偏移」）。
 * t 的取值见高德文档 https://lbs.amap.com/api/amap-mobile/guide/android/route ：0 驾车 / 1 公交 / 2 步行 / 3 骑行。
 */
object AmapLink {

    /** 起点留空 = 从用户当前位置出发。 */
    fun route(to: LatLng, toName: String?, mode: TransportMode, from: LatLng? = null): String = buildString {
        append("amapuri://route/plan/?sourceApplication=tripreel")
        if (from != null) append("&slat=").append(from.lat).append("&slon=").append(from.lng)
        append("&dlat=").append(to.lat).append("&dlon=").append(to.lng)
        if (toName != null) append("&dname=").append(uriPart(toName))
        append("&dev=0&t=").append(type(mode)).append("&m=0")
    }

    /** 没装高德时的网页版。 */
    fun web(to: LatLng, toName: String, mode: TransportMode): String {
        val m = arrayOf("car", "bus", "walk", "ride")[type(mode)]
        return "https://uri.amap.com/navigation?to=${to.lng},${to.lat},${uriPart(toName)}&mode=$m&coordinate=gaode&src=tripreel"
    }

    private fun type(mode: TransportMode): Int = when {
        mode.kind == TransportKind.Road -> 0
        mode == TransportMode.Walk -> 2
        mode == TransportMode.Bicycle -> 3
        else -> 1 // 地铁/火车/飞机/船：交给公共交通方案
    }

    /**
     * URL 查询参数里的保留字符转义（保留中文可读）。站名含 & # + 空格 = ? 会截断或串参；
     * 放进 HTML 的 href 时还要再做一次 HTML 转义。
     */
    fun uriPart(s: String): String = buildString {
        for (c in s) when (c) {
            '%' -> append("%25")
            '&' -> append("%26")
            '#' -> append("%23")
            '+' -> append("%2B")
            ' ' -> append("%20")
            '=' -> append("%3D")
            '?' -> append("%3F")
            ',' -> append("%2C")
            else -> append(c)
        }
    }
}

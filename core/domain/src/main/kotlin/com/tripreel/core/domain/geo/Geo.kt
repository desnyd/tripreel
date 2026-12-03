package com.tripreel.core.domain.geo

import com.tripreel.core.model.LatLng
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 大圆距离（km）。铁路/航班等无法路径规划的段的估算基座。 */
object Geo {
    private const val EARTH_R_KM = 6371.0088

    fun haversineKm(a: LatLng, b: LatLng): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val la1 = Math.toRadians(a.lat)
        val la2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(la1) * cos(la2) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_R_KM * atan2(sqrt(h), sqrt(1 - h))
    }
}

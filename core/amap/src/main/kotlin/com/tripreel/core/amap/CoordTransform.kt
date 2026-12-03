package com.tripreel.core.amap

import com.tripreel.core.model.LatLng
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.PI

/**
 * WGS-84 ↔ GCJ-02 国测局偏移（Travel-Story lib/coord.ts 同款经典算法）。
 * 领域模型只存 WGS-84；高德出入口在本模块边界转换（ADR-0002）。
 */
object CoordTransform {
    private const val A = 6378245.0
    private const val EE = 0.00669342162296594323

    fun outOfChina(lat: Double, lng: Double): Boolean =
        !(lng > 73.66 && lng < 135.05 && lat > 3.86 && lat < 53.55)

    fun wgs84ToGcj02(p: LatLng): LatLng {
        if (outOfChina(p.lat, p.lng)) return p
        var dLat = transformLat(p.lng - 105.0, p.lat - 35.0)
        var dLng = transformLng(p.lng - 105.0, p.lat - 35.0)
        val radLat = p.lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = dLat * 180.0 / (A * (1 - EE) / (magic * sqrtMagic) * PI)
        dLng = dLng * 180.0 / (A / sqrtMagic * cos(radLat) * PI)
        return LatLng(p.lat + dLat, p.lng + dLng)
    }

    /** GCJ-02 → WGS-84：反向偏移近似（误差 <1m，对 POI/路线精度足够）。 */
    fun gcj02ToWgs84(p: LatLng): LatLng {
        if (outOfChina(p.lat, p.lng)) return p
        val gcj = wgs84ToGcj02(p)
        return LatLng(p.lat * 2 - gcj.lat, p.lng * 2 - gcj.lng)
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}

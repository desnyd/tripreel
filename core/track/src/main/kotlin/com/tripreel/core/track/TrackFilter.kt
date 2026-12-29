package com.tripreel.core.track

import com.tripreel.core.domain.geo.Geo

/**
 * 录制时逐点取舍并累计里程（增量，不随点数变慢）。
 * 网络定位只在 GPS 断档时补位：两种来源交替写入会让轨迹在路两侧来回跳，里程虚高。
 */
class TrackFilter {
    private var last: TrackPoint? = null
    private var lastGpsMs: Long? = null

    var count = 0
        private set
    var km = 0.0
        private set

    fun accept(p: TrackPoint, fromGps: Boolean): Boolean {
        val t = p.epochMs ?: return false
        val gps = lastGpsMs
        if (!fromGps && gps != null && t - gps < GPS_FRESH_MS) return false
        val prev = last
        if (prev != null && t <= (prev.epochMs ?: 0L)) return false // 迟到的旧定位
        if (fromGps) lastGpsMs = t // 原地不动也算 GPS 在线，别让网络定位插进来
        val step = prev?.let { Geo.haversineKm(it.coord, p.coord) } ?: 0.0
        if (prev != null && step < MIN_STEP_KM) return false
        add(p, step)
        return true
    }

    /** 从落盘的点恢复累计值。 */
    fun restore(points: List<TrackPoint>) {
        points.forEach { p -> add(p, last?.let { Geo.haversineKm(it.coord, p.coord) } ?: 0.0) }
    }

    private fun add(p: TrackPoint, stepKm: Double) {
        km += stepKm
        count++
        last = p
    }

    private companion object {
        const val GPS_FRESH_MS = 30_000L
        const val MIN_STEP_KM = 0.002
    }
}

package com.tripreel.core.track

import com.tripreel.core.model.LatLng

/**
 * 录制中的轨迹落盘格式：每点一行 `lat,lng,ele,epochMs`，逐行追加。
 * 进程随时可能被杀，最后一行可能只写了一半：没有换行符结尾的行一律不认，
 * 否则 `30.1` 会被当成 `30.123456` 读出来，地图上凭空飞出一段。
 */
object TrackLog {

    fun encode(p: TrackPoint): String = "${p.coord.lat},${p.coord.lng},${p.eleM ?: ""},${p.epochMs ?: ""}\n"

    fun decode(text: String): List<TrackPoint> =
        text.substringBeforeLast('\n', "").lineSequence().mapNotNull(::parse).toList()

    private fun parse(line: String): TrackPoint? {
        val f = line.split(',')
        if (f.size != 4) return null
        val lat = f[0].toDoubleOrNull() ?: return null
        val lng = f[1].toDoubleOrNull() ?: return null
        return TrackPoint(LatLng(lat, lng), f[2].toDoubleOrNull(), f[3].toLongOrNull())
    }
}

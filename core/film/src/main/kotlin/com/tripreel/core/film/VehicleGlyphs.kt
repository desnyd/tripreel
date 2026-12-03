package com.tripreel.core.film

/**
 * 载具 emoji 与字形朝向（纯函数，无 android 依赖，JVM 可测）。
 * 从 FilmOverlay 拆出：FilmOverlay 初始化创建 Typeface/Paint，JVM 测试加载会炸。
 */
object VehicleGlyphs {

    /** 载具 emoji（按 TransportKind/Mode）。 */
    fun glyphFor(kind: com.tripreel.core.model.TransportKind, mode: com.tripreel.core.model.TransportMode): String = when {
        mode == com.tripreel.core.model.TransportMode.HighspeedRail -> "\uD83D\uDE84" // 🚄
        mode == com.tripreel.core.model.TransportMode.Train -> "\uD83D\uDE86" // 🚆
        kind == com.tripreel.core.model.TransportKind.Air -> "✈️"
        kind == com.tripreel.core.model.TransportKind.Water -> "⛴️"
        mode == com.tripreel.core.model.TransportMode.Bicycle -> "\uD83D\uDEB2" // 🚲
        mode == com.tripreel.core.model.TransportMode.Walk -> "\uD83D\uDEB6" // 🚶
        mode == com.tripreel.core.model.TransportMode.Bus -> "\uD83D\uDE8C" // 🚌
        mode == com.tripreel.core.model.TransportMode.Rv -> "\uD83D\uDE90" // 🚐
        kind == com.tripreel.core.model.TransportKind.Road -> "\uD83D\uDE97" // 🚗
        else -> "\uD83D\uDE97"
    }

    /**
     * emoji 字形默认车头朝向补偿（Noto/三星字体）：🚗🚐🚌🚆🚄🚶 车头朝左(270°)、
     * ✈️ 朝右上(45°)、⛴️🚲 朝右(90°)。旋转量 = heading − 默认车头方位，
     * 车头恒指向行进方向（此前直接 rotate(heading) 对左向字形差 90°，车"立起来走"，真机实测）。
     */
    fun headingOffset(glyph: String): Float = when (glyph) {
        "✈️" -> -45f
        "⛴️", "\uD83D\uDEB2" -> -90f // ⛴️ 🚲
        else -> 90f // 左向字形
    }
}

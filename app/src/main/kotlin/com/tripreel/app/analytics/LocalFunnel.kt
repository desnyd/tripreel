package com.tripreel.app.analytics

import android.content.SharedPreferences

/**
 * 本机使用漏斗事件。只在本机数数：不上传、不带任何行程内容（ADR-0001 本地优先）。
 * 目的是让用户自己（或试用的朋友）看到「一句话分析 → 确认生成 → 生成成功 → 打开编辑 → 导出路书」卡在哪一步。
 */
enum class FunnelEvent(val label: String) {
    SampleOpened("体验示例旅程"),
    Analyzed("一句话分析"),
    Confirmed("确认并生成"),
    DraftOk("生成成功"),
    EditorOpened("打开行程编辑"),
    RoadbookExported("导出路书"),
    PosterMade("生成海报"),
    FilmOpened("打开影片工作室"),
    ReminderTapped("点击提醒通知"),
}

class LocalFunnel(private val prefs: SharedPreferences) {

    /** 用户可在设置里关掉；关掉后 hit 直接返回，已有计数保留直到清零。 */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

    fun hit(event: FunnelEvent) {
        if (!enabled) return
        prefs.edit().putInt(event.name, prefs.getInt(event.name, 0) + 1).apply()
    }

    fun counts(): Map<FunnelEvent, Int> = FunnelEvent.entries.associateWith { prefs.getInt(it.name, 0) }

    fun reset() {
        prefs.edit().apply { FunnelEvent.entries.forEach { remove(it.name) } }.apply()
    }

    private companion object {
        // 下划线前缀：与事件名（枚举 name）不可能冲突
        const val KEY_ENABLED = "_enabled"
    }
}

/** 把计数翻译成人话漏斗（纯函数，可单测）。 */
object FunnelReport {
    /** 主链：每一步相对上一步算转化率。 */
    private val chain = listOf(
        FunnelEvent.Analyzed,
        FunnelEvent.Confirmed,
        FunnelEvent.DraftOk,
        FunnelEvent.EditorOpened,
        FunnelEvent.RoadbookExported,
    )

    /** 样本太少时的「掉点」没有统计意义，上一步至少这么多次才点名。 */
    private const val MIN_SAMPLES = 3
    private const val MIN_DROP = 0.5

    fun lines(counts: Map<FunnelEvent, Int>): List<String> {
        val out = ArrayList<String>()
        var previous: Int? = null
        for (event in chain) {
            val n = counts[event] ?: 0
            // 上一步为 0 时没有分母，不显示转化率（避免除零和「无穷大」）
            val rate = previous?.takeIf { it > 0 }?.let { "（${(n * 100 / it).coerceAtMost(100)}%）" }.orEmpty()
            out += "${event.label}　$n$rate"
            previous = n
        }
        // 非主链事件只在发生过时才列，避免一屏全是 0
        FunnelEvent.entries.filter { it !in chain }.forEach { event ->
            val n = counts[event] ?: 0
            if (n > 0) out += "${event.label}　$n"
        }
        return out
    }

    /**
     * 掉得最狠的一步；样本不足或没有真实掉幅返回 null。
     * 只看「必经环节」（分析→确认→生成成功→打开编辑）：导出路书是可选的收尾动作，
     * 没导出不是流失，把它报成「掉了 100%」只会制造噪音，所以链尾不参与判断。
     */
    fun biggestDrop(counts: Map<FunnelEvent, Int>): String? {
        var worst: Triple<FunnelEvent, FunnelEvent, Double>? = null
        for ((from, to) in chain.dropLast(1).zipWithNext()) {
            val base = counts[from] ?: 0
            if (base < MIN_SAMPLES) continue
            val drop = 1.0 - (counts[to] ?: 0).toDouble() / base
            if (drop >= MIN_DROP && (worst == null || drop > worst.third)) worst = Triple(from, to, drop)
        }
        return worst?.let { (from, to, drop) -> "「${from.label}」之后掉了 ${(drop * 100).toInt()}%，没走到「${to.label}」" }
    }
}

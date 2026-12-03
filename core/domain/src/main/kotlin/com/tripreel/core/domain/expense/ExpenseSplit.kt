package com.tripreel.core.domain.expense

/** 支出类别（存稳定英文枚举名，UI 映射中文；旧值不认识时归 OTHER）。 */
enum class ExpenseCategory(val label: String) {
    TRANSPORT("交通"),
    LODGING("住宿"),
    FOOD("餐饮"),
    TICKET("门票"),
    SHOPPING("购物"),
    OTHER("其他"),
    ;

    companion object {
        fun from(s: String): ExpenseCategory = entries.firstOrNull { it.name == s } ?: OTHER
    }
}

/** 分账方式（Splitwise 四模式）：均摊 / 每人精确金额 / 按权重（如按天数）/ 垫付人自付不摊。 */
enum class SplitMode(val label: String) {
    EQUAL("AA均摊"),
    EXACT("自定义金额"),
    SHARE("按权重"),
    SELF("仅垫付人"),
    ;

    companion object {
        fun from(s: String): SplitMode = entries.firstOrNull { it.name == s } ?: EQUAL
    }
}

/**
 * AA 结算的一笔：payer 垫付，participants 分摊（含 payer 本人）。
 * mode=EXACT 时 shares 与 participants 对齐=每人精确分（分）；SHARE 时=权重（缺省视为 1）。
 */
data class SplitItem(
    val payer: String,
    val amountCents: Long,
    val participants: List<String>,
    val mode: SplitMode = SplitMode.EQUAL,
    val shares: List<Long> = emptyList(),
)

/** 一笔最小转账：from 给 to 转 amountCents。 */
data class Transfer(val from: String, val to: String, val amountCents: Long)

/** 一条结算记录（已发生的转账）：from 已给 to 转了 amountCents。 */
data class PayItem(val from: String, val to: String, val amountCents: Long)

/**
 * AA 最小转账方案（纯函数，可单测）：
 * 净额 = 垫付额 − 应摊额；贪心把最大债权人与最大债务人配对，转账数 ≤ 人数−1。
 * 除不尽的余数分给 participants 列表靠前者（确定性，可复算）。
 * payments 冲净额：from 已付 → 债减少（net += ），to 已收 → 债权减少（net −= ）。
 */
object ExpenseSplit {

    /** 一笔开销按模式拆成「每人应摊多少」。SELF=垫付人独担（payer 缺省取名单首位）；解析不出=空。 */
    fun sharesOf(mode: SplitMode, amountCents: Long, participants: List<String>, shares: List<Long> = emptyList(), payer: String = ""): Map<String, Long> {
        if (amountCents <= 0L) return emptyMap()
        if (mode == SplitMode.SELF) {
            val solo = payer.ifBlank { participants.firstOrNull().orEmpty() }
            return if (solo.isEmpty()) emptyMap() else mapOf(solo to amountCents)
        }
        if (participants.isEmpty()) return emptyMap()
        return when (mode) {
            SplitMode.EXACT -> participants.withIndex().associate { (i, p) -> p to shares.getOrElse(i) { 0L }.coerceAtLeast(0L) }
            SplitMode.SHARE -> {
                val weights = participants.mapIndexed { i, _ -> shares.getOrElse(i) { 1L }.coerceAtLeast(0L) }
                val totalW = weights.sum()
                if (totalW <= 0L) {
                    sharesOf(SplitMode.EQUAL, amountCents, participants)
                } else {
                    val base = participants.mapIndexed { i, p -> p to amountCents * weights[i] / totalW }
                    var rem = (amountCents - base.sumOf { it.second }).toInt()
                    base.associate { (p, v) ->
                        val extra = if (rem > 0) { rem--; 1L } else 0L
                        p to v + extra
                    }
                }
            }
            else -> {
                val share = amountCents / participants.size
                var rem = (amountCents - share * participants.size).toInt()
                participants.associate { p ->
                    val extra = if (rem > 0) { rem--; 1L } else 0L
                    p to share + extra
                }
            }
        }
    }

    fun netByPerson(items: List<SplitItem>, payments: List<PayItem> = emptyList()): Map<String, Long> {
        val net = LinkedHashMap<String, Long>()
        for (it in items) {
            if (it.participants.isEmpty() || it.amountCents <= 0L) continue
            net[it.payer] = (net[it.payer] ?: 0L) + it.amountCents
            val owed = sharesOf(it.mode, it.amountCents, it.participants, it.shares, it.payer)
            for ((p, v) in owed) net[p] = (net[p] ?: 0L) - v
        }
        for (pm in payments) {
            if (pm.amountCents <= 0L) continue
            net[pm.from] = (net[pm.from] ?: 0L) + pm.amountCents
            net[pm.to] = (net[pm.to] ?: 0L) - pm.amountCents
        }
        return net.filterValues { it != 0L }
    }

    fun settle(items: List<SplitItem>, payments: List<PayItem> = emptyList()): List<Transfer> {
        val net = netByPerson(items, payments)
        val credit = net.filterValues { it > 0 }.toMutableMap()
        val debit = net.filterValues { it < 0 }
            .mapValues { -it.value }.toMutableMap()
        val out = ArrayList<Transfer>()
        while (credit.isNotEmpty() && debit.isNotEmpty()) {
            val to = credit.maxByOrNull { it.value }!!
            val from = debit.maxByOrNull { it.value }!!
            val amt = minOf(to.value, from.value)
            if (amt > 0L) out += Transfer(from.key, to.key, amt)
            val cv = to.value - amt
            val dv = from.value - amt
            if (cv > 0) credit[to.key] = cv else credit.remove(to.key)
            if (dv > 0) debit[from.key] = dv else debit.remove(from.key)
        }
        return out
    }
}

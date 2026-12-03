package com.tripreel.core.domain.expense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpenseSplitTest {

    @Test
    fun `两人 AA 债务人给债权人转一半`() {
        val t = ExpenseSplit.settle(listOf(SplitItem("A", 10_000L, listOf("A", "B"))))
        assertEquals(listOf(Transfer("B", "A", 5_000L)), t)
    }

    @Test
    fun `三人除不尽 余数给列表靠前者`() {
        // 1000/3=333 余 1 归 A：A 净 +666，B -333，C -333
        val net = ExpenseSplit.netByPerson(listOf(SplitItem("A", 1_000L, listOf("A", "B", "C"))))
        assertEquals(666L, net["A"])
        assertEquals(-333L, net["B"])
        assertEquals(-333L, net["C"])
        val t = ExpenseSplit.settle(listOf(SplitItem("A", 1_000L, listOf("A", "B", "C"))))
        assertEquals(666L, t.sumOf { it.amountCents }) // B、C 各转 333 给 A
        assertTrue(t.all { it.to == "A" })
    }

    @Test
    fun `多笔多垫付人净额抵消`() {
        val items = listOf(
            SplitItem("A", 6_000L, listOf("A", "B")),
            SplitItem("B", 2_000L, listOf("A", "B")),
        )
        // A: +6000-3000-1000=+2000；B: +2000-3000-1000=-2000
        val t = ExpenseSplit.settle(items)
        assertEquals(listOf(Transfer("B", "A", 2_000L)), t)
    }

    @Test
    fun `净额为零不出现转账`() {
        val t = ExpenseSplit.settle(listOf(SplitItem("A", 4_000L, listOf("A", "B")), SplitItem("B", 4_000L, listOf("A", "B"))))
        assertTrue(t.isEmpty())
    }

    @Test
    fun `四人乱账 转账数不超过三人且总额守恒`() {
        val items = listOf(
            SplitItem("A", 9_900L, listOf("A", "B", "C", "D")),
            SplitItem("C", 5_100L, listOf("A", "B", "C", "D")),
            SplitItem("D", 2_400L, listOf("B", "D")),
        )
        val t = ExpenseSplit.settle(items)
        assertTrue("转账数 ${t.size} 应 ≤ 3", t.size <= 3)
        // 守恒：每人收-付 = 净额
        val net = ExpenseSplit.netByPerson(items)
        val flow = HashMap<String, Long>()
        for (tr in t) {
            flow[tr.to] = (flow[tr.to] ?: 0L) + tr.amountCents
            flow[tr.from] = (flow[tr.from] ?: 0L) - tr.amountCents
        }
        for ((p, v) in net) assertEquals("净额 $p", v, flow[p] ?: 0L)
    }

    @Test
    fun `空参与者与零金额被忽略`() {
        assertTrue(ExpenseSplit.settle(listOf(SplitItem("A", 0L, listOf("A")), SplitItem("A", 100L, emptyList()))).isEmpty())
    }

    // ---------- v2：分账模式 + 结算记录 ----------

    @Test
    fun `EXACT 每人精确金额`() {
        val owed = ExpenseSplit.sharesOf(SplitMode.EXACT, 10_000L, listOf("A", "B", "C"), listOf(5_000L, 3_000L, 2_000L))
        assertEquals(mapOf("A" to 5_000L, "B" to 3_000L, "C" to 2_000L), owed)
    }

    @Test
    fun `EXACT 缺份额按零算`() {
        val owed = ExpenseSplit.sharesOf(SplitMode.EXACT, 8_000L, listOf("A", "B", "C"), listOf(6_000L))
        assertEquals(mapOf("A" to 6_000L, "B" to 0L, "C" to 0L), owed)
    }

    @Test
    fun `SHARE 按权重分 余数给靠前`() {
        // 1000 按 2:1 分：A 666 余1归A=667，B 333
        val owed = ExpenseSplit.sharesOf(SplitMode.SHARE, 1_000L, listOf("A", "B"), listOf(2L, 1L))
        assertEquals(667L, owed["A"])
        assertEquals(333L, owed["B"])
    }

    @Test
    fun `SHARE 全零权重回落均摊`() {
        val owed = ExpenseSplit.sharesOf(SplitMode.SHARE, 1_000L, listOf("A", "B"), listOf(0L, 0L))
        assertEquals(mapOf("A" to 500L, "B" to 500L), owed)
    }

    @Test
    fun `SELF 垫付人独担不产生转账`() {
        val items = listOf(SplitItem("A", 5_000L, listOf("A", "B"), SplitMode.SELF))
        val net = ExpenseSplit.netByPerson(items)
        assertTrue(net.isEmpty() || net["A"] == 0L)
        assertTrue(ExpenseSplit.settle(items).isEmpty())
    }

    @Test
    fun `结算记录冲净额`() {
        val items = listOf(SplitItem("A", 10_000L, listOf("A", "B")))
        // B 已转 5000 给 A → 净额清零
        val net = ExpenseSplit.netByPerson(items, listOf(PayItem("B", "A", 5_000L)))
        assertTrue(net.isEmpty())
        // 只转了 3000 → B 还欠 2000
        val t = ExpenseSplit.settle(items, listOf(PayItem("B", "A", 3_000L)))
        assertEquals(listOf(Transfer("B", "A", 2_000L)), t)
    }

    @Test
    fun `EXACT 净额=垫付减精确份额`() {
        // A 垫 10000，A 应 5000、B 应 3000、C 应 2000 → A +5000、B -3000、C -2000
        val items = listOf(SplitItem("A", 10_000L, listOf("A", "B", "C"), SplitMode.EXACT, listOf(5_000L, 3_000L, 2_000L)))
        val net = ExpenseSplit.netByPerson(items)
        assertEquals(5_000L, net["A"])
        assertEquals(-3_000L, net["B"])
        assertEquals(-2_000L, net["C"])
    }
}

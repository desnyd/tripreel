package com.tripreel.app.ui.expense

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class ExpenseInputTest {

    @Test
    fun `金额转成分不能丢一分钱`() {
        assertEquals(1999L, parseYuan("19.99")) // 浮点乘 100 是 1998.99…，截断就错
        assertEquals(123_456L, parseYuan(" 1,234.56 "))
        assertNull(parseYuan("-5"))
        assertNull(parseYuan("abc"))
    }

    @Test
    fun `同行人名字用中文习惯的分隔符也能拆开 否则分摊人数会算错`() {
        assertEquals(listOf("我", "小王", "小李", "小张"), splitNames("我、小王，小李, 小张,"))
    }
}

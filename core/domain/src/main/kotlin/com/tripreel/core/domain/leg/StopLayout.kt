package com.tripreel.core.domain.leg

import com.tripreel.core.model.Stop

/**
 * 编辑器拖拽结果 → 站点归属与序号。
 *
 * 编辑器把「天头 + 站」拍平成一列，拖拽可以跨天；松手后站在列表里的位置就是真相：
 * 落在哪个天头之下就归哪天，序号按出现顺序每天从 1 连续编号。
 */
object StopLayout {

    sealed interface Item {
        data class DayHeader(val dayId: String) : Item
        data class StopRef(val stopId: String) : Item
    }

    /**
     * @return 只含「天或序号真的变了」的站，调用方据此最小化写库（没动的不重写）。
     * 排在第一个天头之前的站无处可归，原样不动。
     */
    fun assign(layout: List<Item>, stops: List<Stop>): List<Stop> {
        val byId = stops.associateBy { it.id }
        val changed = ArrayList<Stop>()
        var currentDay: String? = null
        var order = 0
        for (item in layout) {
            when (item) {
                is Item.DayHeader -> { currentDay = item.dayId; order = 0 }
                is Item.StopRef -> {
                    val day = currentDay ?: continue
                    val cur = byId[item.stopId] ?: continue
                    order++
                    if (cur.dayId != day || cur.order != order) changed += cur.copy(dayId = day, order = order)
                }
            }
        }
        return changed
    }
}

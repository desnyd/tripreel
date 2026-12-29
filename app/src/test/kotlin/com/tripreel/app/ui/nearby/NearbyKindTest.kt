package com.tripreel.app.ui.nearby

import com.tripreel.core.model.StayType
import org.junit.Assert.assertEquals
import org.junit.Test

class NearbyKindTest {
    @Test
    fun `高德分类对应到行程里的地点类型`() {
        assertEquals(StayType.Restaurant, stayTypeOf("餐饮服务;中餐厅;云贵菜"))
        assertEquals(StayType.Rest, stayTypeOf("汽车服务;加油站;中国石化"))
        assertEquals(StayType.Other, stayTypeOf(null))
    }

    @Test
    fun `距离不到一公里用米`() {
        assertEquals("950 米", distanceText(950))
        assertEquals("1.3 公里", distanceText(1260))
    }
}

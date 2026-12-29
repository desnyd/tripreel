package com.tripreel.core.domain.poi

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PoiMatchTest {

    @Test
    fun `简称与全称算同一个地方`() {
        assertTrue(PoiMatch.confident("故宫", "北京", "故宫博物院", "北京市"))
        assertTrue(PoiMatch.confident("大理古城", "大理", "大理古城", "大理白族自治州"))
        assertTrue(PoiMatch.confident("丽江大研古镇", null, "大研古镇", "丽江市"))
    }

    @Test
    fun `附属设施和商户不是景点本身`() {
        assertFalse(PoiMatch.confident("西湖", "杭州", "西湖国宾馆停车场", "杭州市"))
        assertFalse(PoiMatch.confident("拙政园", "苏州", "全季酒店(苏州拙政园店)", "苏州市"))
        // 用户要找的就是酒店时不能误伤
        assertTrue(PoiMatch.confident("西湖国宾馆", "杭州", "西湖国宾馆", "杭州市"))
    }

    @Test
    fun `同名但在外地的不自动当真`() {
        assertFalse(PoiMatch.confident("中山公园", "上海", "中山公园", "青岛市"))
        // 县级市出现在区县字段里
        assertTrue(PoiMatch.confident("周庄古镇", "昆山", "周庄古镇", "苏州市", "昆山市"))
    }

    @Test
    fun `只命中上级大景区的不算找到`() {
        assertFalse(PoiMatch.confident("西湖断桥", "杭州", "西湖", "杭州市"))
    }

    @Test
    fun `名字毫不相干时不因城市对上就放行`() {
        assertFalse(PoiMatch.confident("玉龙雪山", "丽江", "黑龙潭公园", "丽江市"))
    }
}

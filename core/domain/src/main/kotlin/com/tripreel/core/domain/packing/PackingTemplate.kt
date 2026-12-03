package com.tripreel.core.domain.packing

/**
 * 无大模型打包模板（Q19 兜底）：按天气/海拔/自驾/天数规则生成基础清单。
 * 纯函数可测；配了 AI Key 仍走 generatePacking 智能版，模板保证零配置也能打卡。
 */
object PackingTemplate {

    data class Pick(val name: String, val reason: String, val category: String, val essential: Boolean)

    /**
     * @param dayWeather 每天的 (天气文本, 最低℃, 最高℃)，缺天气的天跳过气候规则
     * @param altitudeM 目的地海拔（米），null=未知/平原
     * @param selfDriving 是否自驾
     * @param days 行程天数
     */
    fun build(
        dayWeather: List<Triple<String?, Int?, Int?>>,
        altitudeM: Double?,
        selfDriving: Boolean,
        days: Int,
    ): List<Pick> {
        val out = mutableListOf<Pick>()
        fun add(name: String, reason: String, category: String, essential: Boolean = false) {
            if (out.none { it.name == name }) out += Pick(name, reason, category, essential)
        }

        // 证件与票据：永远必带
        add("身份证/护照", "证件类永远必带，儿童带户口本", "证件", true)
        add("订单与二维码截图", "离线也能出示（酒店/门票/车票）", "证件", true)

        // 电子设备
        add("手机充电器+线", "按设备数清点，别漏手表线", "电子", true)
        add("充电宝", "飞机≤100Wh 随身不托运", "电子", true)
        add("耳机", "路上降噪救星", "电子")

        // 洗漱与常备
        add("牙刷牙膏/毛巾", "不少酒店不再主动提供", "洗漱")
        add("常用药（感冒/肠胃/创可贴）", "异地买药不方便", "药品", true)

        // 气候规则
        val rainy = dayWeather.any { it.first?.contains("雨") == true }
        val hot = dayWeather.any { (it.third ?: -99) >= 30 }
        val cold = dayWeather.any { (it.second ?: 99) <= 5 }
        if (rainy) {
            add("折叠伞/雨衣", "预报有雨天", "衣物")
            add("防水鞋或备用鞋", "雨天湿鞋毁半天心情", "衣物")
        }
        if (hot) {
            add("防晒霜 SPF50", "晴天高温，晒伤不可逆", "洗漱", true)
            add("遮阳帽/墨镜", "防晒物理优先", "衣物")
        }
        if (cold) {
            add("羽绒/厚外套", "早晚低温 ≤5℃", "衣物", true)
            add("保暖内衣/围巾", "体感差距比温度更骗人", "衣物")
        }
        if (!hot && !cold) add("按温差备一件外套", "早晚温差常见", "衣物")

        // 海拔规则（与体检 ALTITUDE 同一张表）
        if (altitudeM != null && altitudeM >= 3000) {
            add("常备高反药（遵医嘱）", "海拔 ${altitudeM.toInt()}m，提前 1-2 天开始服用", "药品", true)
            add("防晒霜+润唇膏", "高原紫外线与干燥双杀", "洗漱", true)
            add("保温杯", "高原喝热水缓解高反", "衣物")
        }

        // 自驾规则
        if (selfDriving) {
            add("车载充电器", "导航耗电快", "电子", true)
            add("三角警示牌/反光背心检查", "出发前确认在车上且完好", "装备", true)
            add("行驶证/驾照", "缺一不可", "证件", true)
            add("颈枕", "长途副驾也需要", "装备")
        }

        // 天数规则
        if (days >= 5) {
            add("衣物按天数+1 套", "长途洗衣不便", "衣物")
            add("脏衣袋/密封袋", "干湿分离", "装备")
        }
        if (days >= 7) add("少量现金+零钱", "长线偏远地区信号与扫码不稳", "证件")

        return out
    }
}

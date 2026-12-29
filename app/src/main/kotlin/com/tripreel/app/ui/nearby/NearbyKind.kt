package com.tripreel.app.ui.nearby

import com.tripreel.core.model.StayType

/** 附近的分类。types 是高德 POI 分类码；加油/充电本来就稀，搜远一点。 */
enum class NearbyKind(val label: String, val types: String, val radiusM: Int = 3000) {
    Food("吃的", "050000"),
    Drink("咖啡茶饮", "050500|050600|050700"),
    Toilet("厕所", "200300"),
    Parking("停车场", "150900"),
    Fuel("加油站", "010100", 15_000),
    Charge("充电桩", "011100", 15_000),
    Shop("超市便利店", "060200|060400"),
    Sight("景点", "110000", 10_000),
    Pharmacy("药店", "090600"),
    Hospital("医院", "090100", 15_000),
    Hotel("住宿", "100000", 5000),
}

/** 高德分类原文（「餐饮服务;中餐厅;…」）→ 加进行程时的地点类型。 */
fun stayTypeOf(amapType: String?): StayType = when (amapType?.substringBefore(';')) {
    "餐饮服务" -> StayType.Restaurant
    "住宿服务" -> StayType.Hotel
    "购物服务" -> StayType.Shopping
    "风景名胜", "科教文化服务", "体育休闲服务" -> StayType.Attraction
    "汽车服务", "交通设施服务", "公共设施" -> StayType.Rest
    else -> StayType.Other
}

fun distanceText(m: Int): String = if (m < 1000) "$m 米" else "${"%.1f".format(m / 1000.0)} 公里"

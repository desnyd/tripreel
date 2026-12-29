package com.tripreel.core.ai.brief

/**
 * AI 这一轮到底改了哪些字段（中文名）。
 * 用户在卡片上看到的是整张表，没有这个提示就得重新通读才能发现模型动了什么——
 * 点名被改的字段是对话式修改里最重要的信任信号。
 */
object BriefDiff {
    fun changedFields(old: TripBrief, new: TripBrief): List<String> = buildList {
        if (old.origin != new.origin) add("起点")
        if (old.destination != new.destination) add("终点")
        if (old.via != new.via) add("途经城市")
        if (old.originHasStops != new.originHasStops) add("起点是否安排景点")
        if (old.destinationHasStops != new.destinationHasStops) add("终点是否安排景点")
        if (old.alongRoute != new.alongRoute) add("沿途景点")
        if (old.days != new.days) add("天数")
        if (old.startDate != new.startDate) add("出发日期")
        if (old.travelers != new.travelers) add("人数")
        if (old.pace != new.pace) add("节奏")
        if (old.foodie != new.foodie) add("美食")
        if (old.selfDriving != new.selfDriving || old.mixedTransport != new.mixedTransport || old.transportNote != new.transportNote) add("交通方式")
        if (old.departTime != new.departTime) add("出发时间")
        if (old.arriveBy != new.arriveBy) add("最晚到达")
        if (old.preferences != new.preferences) add("偏好")
        if (old.avoid != new.avoid) add("不想去")
    }
}

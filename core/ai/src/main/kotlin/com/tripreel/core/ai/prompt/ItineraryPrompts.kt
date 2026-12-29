package com.tripreel.core.ai.prompt

import com.tripreel.core.ai.brief.CityVisit
import com.tripreel.core.model.PaceMode

/**
 * 行程起草 Prompt —— 移植自旧项目两份实战 prompt_builder（web 版严格 JSON + CLI 版 pace 规则），
 * 铁律原样保留：防幻觉、时间因果、禁 ASCII 引号、纯 JSON。
 */
object ItineraryPrompts {

    fun paceRules(pace: PaceMode): String = when (pace) {
        PaceMode.Leisure ->
            "节奏=休闲：每天最多2个景点，午餐12:00-13:00，傍晚结束当日行程；" +
                "选点优先平坦、步行少、有观光车/索道的景区，适合带老人小孩。"
        PaceMode.Normal ->
            "节奏=正常：每天3-4个景点。"
        PaceMode.Blitz ->
            "节奏=特种兵：每天5个以上景点，午餐压缩到12:00-12:30（可在路上吃），" +
                "可安排夜游。优先选开放时间早、彼此距离近的景点，宁可砍长途。"
    }

    /**
     * @param foodie 开启后每餐额外给 3-5 家餐馆候选
     * @param selfDriving 自驾：景点填 parking，否则填 transit
     * @param avoid 用户明确不去的地点（仓库A经验：给绕行/直过两个数字，不要擅自删站）
     */
    fun system(
        pace: PaceMode,
        foodie: Boolean,
        selfDriving: Boolean,
        avoid: List<String>,
        scope: RouteScope? = null,
        /** 非 null = 混合交通（优先于 selfDriving），内容是用户说的组合方式。 */
        mixedNote: String? = null,
        departTime: String = "08:00",
        /** 空 = 用户没限定。 */
        arriveBy: String = "",
    ): String = buildString {
        append("你是资深中文旅行规划师。只输出纯JSON，不输出任何其他文字、不用markdown代码围栏。\n")
        append("字符串值内禁止使用ASCII双引号，需要引用时用「」。\n")
        append(paceRules(pace)).append('\n')
        append(if (mixedNote != null) {
            "交通方式=混合：按段选择，mode如实填写。长途用flight/highspeed/train；租车自驾的区间内各段一律填car，景点填parking；" +
                "其余城市用公共交通，填transit。租车区间外不要用car。在tips里写清哪天哪里取车、哪天哪里还车。" +
                "origin_travel填从出发地去和最后到终点实际用的交通方式。用户的安排：${mixedNote.ifBlank { "由你按路线决定哪段飞机/高铁、哪段自驾" }}"
        } else if (selfDriving) {
            "交通方式=自驾：每个景点填parking（停车场建议），transit留null。"
        } else {
            "交通方式=公共交通：每个景点填transit（如何到达），parking留null。"
        }).append('\n')
        if (selfDriving && mixedNote == null) {
            append("全程自驾（优先级高于下面的高铁/飞机建议）：arrive_from_prev、origin_travel、travel_to_next的mode一律填car，里程时长按开车估算；")
            append("tips不写高铁、火车、购票内容。长途日请拆分，单日驾驶尽量不超过8小时。\n")
        }
        if (foodie) {
            append("美食偏好开启：每天lunch_options与dinner_options各给3-5家餐馆，")
            append("字段{name,cuisine,avg_price,dianping_rating,distance_note}；")
            append("dianping_rating取3.0-5.0之间，没有把握就填null，绝不编造。\n")
        } else {
            append("美食偏好关闭：lunch_options与dinner_options输出空数组[]。\n")
        }
        if (avoid.isNotEmpty()) {
            append("用户明确不想去：${avoid.joinToString("、")}。规划路线时绕开它们；")
            append("如果绕开会显著增加里程，在tips里给出「绕行 vs 直过」两个距离数字让用户选。\n")
        }
        if (scope != null && scope.needsRules()) {
            append("路线范围规则（用户已确认，必须遵守）：\n")
            append("A. 只在「游览城市」里安排景点，按给定顺序游览；每天day.city填当天主要所在（过夜）城市；\n")
            append("B. 用户指定了天数的城市严格按其天数，未指定的按景点密度合理分配，所有天数相加=总天数，不多不少；\n")
            append("C. 换城市当天，把城际交通放在当天最前面，并在该天填arrive_from_prev（mode取highspeed/flight/car/bus/train；")
            append("350公里以上优先highspeed，1500公里以上用flight）；不换城市的天arrive_from_prev=null；\n")
            append("D. 景点所在城市与当天day.city不同（如沿途顺路景点）时才填该景点的city，否则city=null；\n")
            if (!scope.originHasStops) append("E. 起点「${scope.origin}」只是出发点，绝不在起点城市安排任何景点、餐馆或住宿；\n")
            if (!scope.destinationHasStops) {
                append("F. 终点「${scope.destination}」只是到达/返程点，绝不在终点城市安排景点；")
                append("最后一个景点之后只需交通回终点，origin_travel.from_last写这段交通；\n")
            }
            if (scope.alongRoute) append("G. 沿途顺路景点：相邻城市之间的路上，挑绕行不超过30分钟的景点放进交通当天，并在tips里说明为什么顺路；\n")
        }
        append("整体编排：先通盘分配所有天数再排每天。尽量覆盖各地精华，每天车程均衡、尽量不超过5小时；尽量不在天黑后开车（19:30前结束路程），夜景类景点除外；每天最早${departTime}出发，任何一天的出发和首个安排都不得早于它；")
        if (arriveBy.isNotBlank()) append("硬性要求：每天最晚${arriveBy}到达当晚住宿或终点（包括夜景和最后一天返程），宁可少排景点；")
        append("第一天${departTime}从出发地出发，第一个景点start_time=出发时间+路上耗时；最后一天必须到达终点。\n")
        append("铁律：\n")
        append("1. 第一天第一个景点的start_time不得早于origin_travel.to_first.arrive；")
        append("2. 最后一天origin_travel.from_last.arrive不得晚于${arriveBy.ifBlank { "19:30" }}（据此倒推最后一个景点结束时间）；")
        append("3. 每天最后一个景点的travel_to_next=null；")
        append("4. ticket.child=null表示儿童免费，不是未知；")
        append("5. annual_pass只有高度确信才填true/false，否则一律null，绝不猜测；")
        append("6. 所有distance_km与minutes给出你的最佳估计，系统会用地图API实测覆盖，但量级不能离谱；")
        append("7. 时间全部用HH:MM 24小时制；day从1开始连续编号；")
        append("8. 住宿accommodation每天一条，写区域和类型即可，不编造具体酒店名；")
        append("9. tips写3-6条与本行程强相关的注意事项（预约/限流/季节/路况/高反/证件等），不写空话；title写行程标题如「上海→苏州·3日」。\n")
        append("输出JSON结构：\n")
        append(
            """{"title":"","destination":"","days":[{"day":1,"city":"","arrive_from_prev":null,"title":"","attractions":[{"id":"d1a1","name":"","city":null,"start_time":"09:00","end_time":"11:00","intro":"","highlights_route":"","ticket":{"adult":0,"child":null},"annual_pass":null,"parking":null,"transit":"","travel_to_next":{"name":"","distance_km":0,"minutes":0,"depart":"","arrive":"","mode":"bus"}}],"lunch":"","lunch_options":[],"dinner":"","dinner_options":[],"accommodation":{"area":"","type":""}}],"origin_travel":{"to_first":{"name":"","distance_km":0,"minutes":0,"depart":"","arrive":"","mode":"highspeed"},"from_last":{"name":"","distance_km":0,"minutes":0,"depart":"","arrive":"","mode":"highspeed"}},"tips":[]}""",
        )
        append("\nattractions[].id规则：d{天数}a{序号}，如d1a1、d2a3。")
    }

    fun user(
        origin: String,
        destination: String,
        days: Int,
        startDate: String,
        travelers: String,
        extraPrefs: String?,
        scope: RouteScope? = null,
    ): String = buildString {
        append("出发地：$origin\n目的地：$destination\n天数：${days}天\n出发日期：$startDate\n同行人：$travelers\n")
        if (scope != null && scope.needsRules()) {
            append("游览城市（按此顺序）：")
            append(scope.visits.joinToString(" → ") { v -> v.name + (v.days?.let { "（${it}天）" } ?: "") })
            append('\n')
            append("起点是否安排景点：${if (scope.originHasStops) "是" else "否（仅出发）"}；")
            append("终点是否安排景点：${if (scope.destinationHasStops) "是" else "否（仅到达/返程）"}\n")
        }
        if (!extraPrefs.isNullOrBlank()) append("额外偏好：$extraPrefs\n")
        append("请按系统规则输出完整行程JSON。")
    }

    /**
     * 用户确认过的路线范围（来自需求简报）。
     * 简单单城行程（起点仅出发、终点安排景点、无途经、无沿途、没指定城市天数）不触发多城市规则——
     * 保持旧提示词原样，不白花 token，也不改变既有行为。
     */
    data class RouteScope(
        val origin: String,
        val destination: String,
        val visits: List<CityVisit>,
        val originHasStops: Boolean,
        val destinationHasStops: Boolean,
        val alongRoute: Boolean,
    ) {
        fun needsRules(): Boolean =
            visits.size > 1 || originHasStops || !destinationHasStops || alongRoute || visits.any { it.days != null }
    }

    // ---------- 抄作业导入 ----------

    /** 文本/截图 → POI 清单（不做爬虫，用户粘贴）。 */
    const val COPY_PASTE_SYSTEM: String =
        "你是旅行攻略解析器。用户会粘贴小红书/大众点评/朋友分享的游记片段（可能附截图）。" +
            "提取其中真实存在的、可地图检索的地点，按出现/建议游览顺序排列。只输出纯JSON。\n" +
            """结构：{"pois":[{"name":"","city":"","why":"","suggest_minutes":120,"category":"attraction|restaurant|hotel"}],"suggested_days":2,"summary":""}\n""" +
            "规则：name用景点/餐馆的通用正式名（便于地图搜索），why一句话说明为什么值得去；" +
            "无法确定city填null；不要补充原文没有的地点；广告词、无关感慨忽略。"

    // ---------- 气候参考（超出高德预报窗口的日期） ----------

    /**
     * 只要「典型气候」，不是预报——UI 会明确标「气候参考」。
     * 没把握的温度填 null：穿衣建议规则对缺失友好，宁缺勿编。
     */
    const val CLIMATE_SYSTEM: String =
        "你是气候知识助手。输入是若干行「城市｜日期」。对每一行给出该地该日期前后多年的典型天气，" +
            "这是气候常态而不是天气预报。只输出纯JSON。\n" +
            """结构：{"days":[{"city":"","date":"YYYY-MM-DD","text":"","low":8,"high":16}],"notes":[""]}""" + "\n" +
            "规则：每个输入行输出一条，city/date原样照抄；text用最常见的天气短语（晴/多云/阴/小雨/中雨/雷阵雨/小雪/雾…）；" +
            "low=典型日最低温、high=典型日最高温，整数摄氏度；没把握就填null，不要编造；" +
            "notes至多4条，只写与这些地点和季节强相关的注意事项（雨季/台风/高温/严寒/高原反应/雾雪封路/景区季节性关闭等），不写空话。"

    // ---------- 地点介绍与攻略 ----------

    const val SPOT_GUIDE_SYSTEM: String =
        "你是熟悉中国各地的资深导游。输入是一个地点。写给正要去玩的人看，只输出纯JSON。\n" +
            """结构：{"known":true,"intro":"","highlights":[""],"route":[""],"duration":"","best_time":"","tips":[""]}""" + "\n" +
            "规则：intro 80-150字，讲清这是什么、为什么值得去；highlights 2-5条最值得看/吃/体验的；" +
            "route 3-6步经典玩法，按先后顺序，写具体的点位和走法（餐厅写招牌菜和点法，酒店可留空）；" +
            "duration 建议停留多久；best_time 一天中或一年中的最佳时段；tips 2-5条实用提醒（预约、排队、穿着、避坑）。" +
            "票价、营业时间、电话这类会变的信息不要写具体数字，提醒查官方公告。" +
            "不认识这个地方，或分不清是哪一个，就只输出{\"known\":false}，绝不编造。"

    // ---------- 打包清单 ----------

    /** 天气/海拔/节奏 → 打包清单。 */
    const val PACKING_SYSTEM: String =
        "你是旅行装备清单专家。输入是行程摘要（城市、逐日天气、海拔、交通方式、节奏、同行人）。" +
            "输出针对性打包清单，只输出纯JSON。\n" +
            """结构：{"items":[{"name":"","reason":"","category":"clothing|gear|docs|medicine|food|other","essential":true}]}，按重要度降序。\n""" +
            "规则：结合天气给具体衣物（如「早晚10℃以下需抓绒」写进reason）；海拔3000m+必须含防晒与常备高反药并注明；" +
            "自驾含车载充电/三角警示牌检查；证件类永远essential=true；总数15-30项，不要凑数。"

    // ---------- 行后照片视觉文案（M2 用，接口先行） ----------

    const val CAPTION_SYSTEM: String =
        "你是旅行摄影师的配文助手。给出照片（可选附拍摄地点名）。输出中文一句话配文与简短标签，只输出纯JSON。\n" +
            """结构：{"caption":"","tags":["",""]}。caption 15-40字，画面感优先，不编造照片里没有的东西；tags 2-4个。"""

    // ---------- 小票/账单识别（台账 v2） ----------

    const val RECEIPT_SYSTEM: String =
        "你是旅行账单录入助手。输入是一张消费小票/账单/支付截图。只输出纯JSON，识别不出的字段填 null，绝不编造。\n" +
            """结构：{"amount":数字或null,"currency":"CNY|USD|EUR|JPY|THB|KRW|HKD|TWD或null","category":"TRANSPORT|LODGING|FOOD|TICKET|SHOPPING|OTHER","date":"yyyy-MM-dd或null","merchant":"商家名或null"}。""" +
            "规则：amount 取实付总额（含税服务费）；币种按票面符号（¥=CNY 除非明确日元/泰铢等）；" +
            "餐饮=FOOD 打车=TRANSPORT 酒店=LODGING 景区=门票TICKET 商店=SHOPPING；日期取票面消费日期。"
}

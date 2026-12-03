package com.tripreel.core.ai.prompt

import com.tripreel.core.model.PaceMode

/**
 * 行程起草 Prompt —— 移植自旧项目两份实战 prompt_builder（web 版严格 JSON + CLI 版 pace 规则），
 * 铁律原样保留：防幻觉、时间因果、禁 ASCII 引号、纯 JSON。
 */
object ItineraryPrompts {

    fun paceRules(pace: PaceMode): String = when (pace) {
        PaceMode.Leisure ->
            "节奏=休闲：每天最多2个景点，08:30出发，午餐12:00-13:00，18:00前结束当日行程；" +
                "选点优先平坦、步行少、有观光车/索道的景区，适合带老人小孩。"
        PaceMode.Normal ->
            "节奏=正常：每天3-4个景点，08:00出发，21:00前结束。"
        PaceMode.Blitz ->
            "节奏=特种兵：每天5个以上景点，07:00出发，午餐压缩到12:00-12:30（可在路上吃），" +
                "可安排夜游，22:00前结束。优先选开放时间早、彼此距离近的景点，宁可砍长途。"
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
    ): String = buildString {
        append("你是资深中文旅行规划师。只输出纯JSON，不输出任何其他文字、不用markdown代码围栏。\n")
        append("字符串值内禁止使用ASCII双引号，需要引用时用「」。\n")
        append(paceRules(pace)).append('\n')
        append(if (selfDriving) {
            "交通方式=自驾：每个景点填parking（停车场建议），transit留null。"
        } else {
            "交通方式=公共交通：每个景点填transit（如何到达），parking留null。"
        }).append('\n')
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
        append("铁律：\n")
        append("1. 第一天第一个景点的start_time不得早于origin_travel.to_first.arrive；")
        append("2. 最后一天origin_travel.from_last.arrive不得晚于19:30（据此倒推最后一个景点结束时间）；")
        append("3. 每天最后一个景点的travel_to_next=null；")
        append("4. ticket.child=null表示儿童免费，不是未知；")
        append("5. annual_pass只有高度确信才填true/false，否则一律null，绝不猜测；")
        append("6. 所有distance_km与minutes给出你的最佳估计，系统会用地图API实测覆盖，但量级不能离谱；")
        append("7. 时间全部用HH:MM 24小时制；day从1开始连续编号；")
        append("8. 住宿accommodation每天一条，写区域和类型即可，不编造具体酒店名。\n")
        append("输出JSON结构：\n")
        append(
            """{"destination":"","days":[{"day":1,"title":"","attractions":[{"id":"d1a1","name":"","start_time":"09:00","end_time":"11:00","intro":"","highlights_route":"","ticket":{"adult":0,"child":null},"annual_pass":null,"parking":null,"transit":"","travel_to_next":{"name":"","distance_km":0,"minutes":0,"depart":"","arrive":"","mode":"bus"}}],"lunch":"","lunch_options":[],"dinner":"","dinner_options":[],"accommodation":{"area":"","type":""}}],"origin_travel":{"to_first":{"name":"","distance_km":0,"minutes":0,"depart":"","arrive":"","mode":"highspeed"},"from_last":{"name":"","distance_km":0,"minutes":0,"depart":"","arrive":"","mode":"highspeed"}},"tips":[]}""",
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
    ): String = buildString {
        append("出发地：$origin\n目的地：$destination\n天数：${days}天\n出发日期：$startDate\n同行人：$travelers\n")
        if (!extraPrefs.isNullOrBlank()) append("额外偏好：$extraPrefs\n")
        append("请按系统规则输出完整行程JSON。")
    }

    // ---------- 抄作业导入 ----------

    /** 文本/截图 → POI 清单（不做爬虫，用户粘贴）。 */
    const val COPY_PASTE_SYSTEM: String =
        "你是旅行攻略解析器。用户会粘贴小红书/大众点评/朋友分享的游记片段（可能附截图）。" +
            "提取其中真实存在的、可地图检索的地点，按出现/建议游览顺序排列。只输出纯JSON。\n" +
            """结构：{"pois":[{"name":"","city":"","why":"","suggest_minutes":120,"category":"attraction|restaurant|hotel"}],"suggested_days":2,"summary":""}\n""" +
            "规则：name用景点/餐馆的通用正式名（便于地图搜索），why一句话说明为什么值得去；" +
            "无法确定city填null；不要补充原文没有的地点；广告词、无关感慨忽略。"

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

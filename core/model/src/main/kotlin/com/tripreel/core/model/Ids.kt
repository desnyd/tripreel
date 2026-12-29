package com.tripreel.core.model

import java.util.UUID

/** 全局唯一 ID。主键是全库唯一的，序号或时间戳取模拼出来的 ID 会跨行程撞车、丢数据。 */
fun newId(prefix: String): String = "$prefix-${UUID.randomUUID()}"

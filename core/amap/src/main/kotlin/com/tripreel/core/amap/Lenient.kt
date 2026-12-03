package com.tripreel.core.amap

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 高德著名怪癖：字符串字段无值时返回 **空数组 `[]`** 而非 "" 或 null
 * （biz_ext.cost/rating、address、cityname、adname、type 都实测翻过车）。
 * 一律宽容：[]、null、空白 → null；数组里塞了单值则取该值。
 */
internal object LenientStringOrNull : KSerializer<String?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("LenientStringOrNull", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String? {
        val el = decoder.decodeSerializableValue(JsonElement.serializer())
        val raw = when (el) {
            is JsonNull -> null
            is JsonPrimitive -> el.contentOrNull
            is JsonArray -> (el.firstOrNull() as? JsonPrimitive)?.contentOrNull
            else -> null
        }
        return raw?.takeIf { it.isNotBlank() && it != "[]" }
    }

    override fun serialize(encoder: Encoder, value: String?) {
        encoder.encodeSerializableValue(JsonElement.serializer(), value?.let { JsonPrimitive(it) } ?: JsonNull)
    }
}

/** [LenientStringOrNull] 的非空版：一切坏值 → ""。 */
internal object LenientString : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("LenientString", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String = LenientStringOrNull.deserialize(decoder) ?: ""

    override fun serialize(encoder: Encoder, value: String) = LenientStringOrNull.serialize(encoder, value)
}

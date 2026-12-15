package com.xiaoqiu.mangatranslator.translate

import com.xiaoqiu.mangatranslator.util.TranslationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object TranslationResponseParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(content: String): Map<String, String> {
        val candidate = extractJson(content) ?: throw TranslationException("翻译结果格式异常，请重试")
        val element: JsonElement = try {
            json.parseToJsonElement(candidate)
        } catch (t: Throwable) {
            throw TranslationException("翻译结果格式异常，请重试")
        }
        val out = LinkedHashMap<String, String>()
        when (element) {
            is JsonArray -> parseArray(element, out)
            is JsonObject -> {
                val translations = element["translations"]
                when (translations) {
                    is JsonArray -> parseArray(translations, out)
                    is JsonObject -> parseMap(translations, out)
                    else -> parseMap(element, out)
                }
            }
            else -> throw TranslationException("翻译结果格式异常，请重试")
        }
        if (out.isEmpty()) throw TranslationException("翻译结果格式异常，请重试")
        return out
    }

    private fun parseArray(array: JsonArray, out: MutableMap<String, String>) {
        for (item in array) {
            if (item !is JsonObject) continue
            val id = (item["id"] as? JsonPrimitive)?.contentOrNull ?: continue
            val zh = ((item["zh"] ?: item["translation"] ?: item["text"]) as? JsonPrimitive)?.contentOrNull ?: continue
            if (zh.isNotBlank()) out[id] = zh.trim()
        }
    }

    private fun parseMap(obj: JsonObject, out: MutableMap<String, String>) {
        for ((key, value) in obj) {
            val text: String? = when (value) {
                is JsonPrimitive -> value.contentOrNull
                is JsonObject -> ((value["zh"] ?: value["translation"] ?: value["text"]) as? JsonPrimitive)?.contentOrNull
                else -> null
            }
            if (!text.isNullOrBlank()) out[key] = text.trim()
        }
    }

    private fun extractJson(content: String): String? {
        var s = content.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        }
        val starts = listOf(s.indexOf('{'), s.indexOf('[')).filter { it >= 0 }
        if (starts.isEmpty()) return null
        val start = starts.minOrNull() ?: return null
        val end = maxOf(s.lastIndexOf('}'), s.lastIndexOf(']'))
        if (end <= start) return null
        return s.substring(start, end + 1)
    }
}

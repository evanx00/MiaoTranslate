package com.xiaoqiu.mangatranslator.translate

import android.graphics.RectF
import com.xiaoqiu.mangatranslator.data.SettingsStore
import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.ocr.TextBlock
import com.xiaoqiu.mangatranslator.util.MissingApiKeyException
import com.xiaoqiu.mangatranslator.util.TranslationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * DeepSeek（OpenAI 兼容）翻译客户端：
 * - 一屏的文本块打成一个 JSON 一次请求（太多/太长自动分批）
 * - response_format=json_object 要求结构化输出；解析失败或字段不全自动重试一次
 * - 遇到不支持 response_format 的兼容服务，400 时自动去掉该参数再试一次
 */
class DeepSeekTranslator(private val settings: SettingsStore) : Translator {

    override suspend fun translate(
        blocks: List<TextBlock>,
        source: SourceLanguage,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Map<String, String> =
        withContext(Dispatchers.IO) {
            val key = settings.apiKey
            if (key.isBlank()) throw MissingApiKeyException()
            val baseUrl = settings.baseUrl
            val model = settings.model
            val promptBlocks = blocks.map { PromptBlock(it.id, it.text) }
            val chunks = ApiHelpers.chunkPromptBlocks(promptBlocks)
            onProgress(0, chunks.size)
            val out = LinkedHashMap<String, String>()
            for ((index, chunk) in chunks.withIndex()) {
                out.putAll(translateChunk(chunk, key, baseUrl, model, source))
                onProgress(index + 1, chunks.size)
            }
            out
        }

    suspend fun testConnection(): String {
        val result = translate(
            listOf(TextBlock(id = "b1", rect = RectF(), text = "こんにちは")),
            SourceLanguage.JA,
        )
        return result["b1"] ?: ""
    }

    private fun translateChunk(
        chunk: List<PromptBlock>,
        key: String,
        baseUrl: String,
        model: String,
        source: SourceLanguage,
    ): Map<String, String> {
        val url = ApiHelpers.endpointFor(baseUrl)
        val validIds = chunk.map { it.id }.toSet()
        var attempt = 0
        var jsonMode = true
        var best: Map<String, String>? = null
        var lastError: Throwable? = null
        while (attempt < 2) {
            attempt++
            try {
                val content = callChat(url, key, model, chunk, source, jsonMode)
                val parsed = TranslationResponseParser.parse(content)
                val filtered = parsed.filterKeys { it in validIds }
                if (filtered.isNotEmpty()) best = filtered
                if (filtered.size == chunk.size) return filtered
                lastError = TranslationException("翻译结果不完整，请重试")
            } catch (e: HttpStatusException) {
                if (e.code == 400 && jsonMode && attempt == 1) {
                    jsonMode = false
                    attempt = 0
                    continue
                }
                throw mapHttpError(e)
            } catch (e: IOException) {
                lastError = e
            } catch (e: TranslationException) {
                lastError = e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        best?.let { if (it.isNotEmpty()) return it }
        throw when (lastError) {
            is IOException -> TranslationException("网络连接失败，请检查网络后重试")
            is TranslationException -> lastError as TranslationException
            else -> TranslationException("翻译服务暂时不可用，请稍后重试")
        }
    }

    private fun callChat(
        url: String,
        key: String,
        model: String,
        blocks: List<PromptBlock>,
        source: SourceLanguage,
        jsonMode: Boolean,
    ): String {
        val payload = buildJsonObject {
            put("model", model)
            put("temperature", 0.3)
            if (jsonMode) {
                putJsonObject("response_format") { put("type", "json_object") }
            }
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", TranslationPrompt.systemPrompt)
                }
                addJsonObject {
                    put("role", "user")
                    put("content", TranslationPrompt.buildUserContent(blocks, source))
                }
            }
        }
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw HttpStatusException(response.code, body)
            val root: JsonObject = try {
                json.parseToJsonElement(body).jsonObject
            } catch (t: Throwable) {
                throw TranslationException("DeepSeek 返回了无法解析的内容，请重试")
            }
            val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject?.get("content")?.let { it as? JsonPrimitive }?.contentOrNull
                ?: throw TranslationException("DeepSeek 返回内容为空，请重试")
            return content
        }
    }

    private fun mapHttpError(e: HttpStatusException): TranslationException {
        val detail = e.body.take(160).replace(Regex("\\s+"), " ").trim()
        return when (e.code) {
            401 -> TranslationException("DeepSeek API Key 无效或已过期，请到「设置」里检查")
            402 -> TranslationException("DeepSeek 账户余额不足，请充值后再试")
            403 -> TranslationException("DeepSeek 拒绝了请求（HTTP 403）")
            404 -> TranslationException("接口地址不正确，请检查「设置」里的 Base URL")
            429 -> TranslationException("请求太频繁了，请等几秒再试")
            in 500..599 -> TranslationException("DeepSeek 服务暂时不可用（HTTP ${e.code}），请稍后重试")
            else -> TranslationException("翻译请求失败（HTTP ${e.code}）${if (detail.isNotEmpty()) "：$detail" else ""}")
        }
    }

    private class HttpStatusException(val code: Int, val body: String) : Exception("HTTP $code")

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}

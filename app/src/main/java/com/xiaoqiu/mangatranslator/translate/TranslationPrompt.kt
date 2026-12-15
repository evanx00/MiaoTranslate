package com.xiaoqiu.mangatranslator.translate

import com.xiaoqiu.mangatranslator.data.SourceLanguage
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class PromptBlock(val id: String, val text: String)

object TranslationPrompt {

    val systemPrompt: String = """
        你是一名专业的漫画翻译。用户会给你一页漫画中按阅读顺序排列的文本块（JSON 数组，每项含 id 和原文，原文可能是日文或英文），请把它们翻译成自然、口语化的简体中文，并严格按 json 格式输出。

        规则：
        1. 只输出一个 json 对象，格式为 {"translations":[{"id":"b1","zh":"译文"}]}，不要输出解释、注释或 Markdown 代码块。
        2. 输入的每个 id 必须且只能出现一次；不得合并、拆分或遗漏文本块。纯数字、标点、URL 或已经是中文的内容，原样返回。
        3. 译文要贴合漫画语境：口语化，保留语气词和角色说话风格；人名、地名、招式名在同一页内保持一致；不要添加原文没有的解释或旁白。
        4. 拟声词（如「ドキドキ」「ざわ…」「THUMP」）：译成简洁的中文拟声词（如「扑通扑通」「窸窣…」「咚」）；没有合适对应时保留原文或音译，不加括号注释。
        5. 疑似乱码或无法辨认的内容：保留原文，不要猜测编造。
        6. 若提供了术语表 glossary，优先使用其中的译名。
        7. 输出只包含中文译文（规则 2/4/5 允许保留原文的情况除外），不要出现原文（日文/英文）。
    """.trimIndent()

    fun buildUserContent(blocks: List<PromptBlock>, source: SourceLanguage): String {
        val root = buildJsonObject {
            put("sourceLanguage", source.code)
            put("targetLanguage", "zh-Hans")
            putJsonObject("glossary") {}
            putJsonArray("blocks") {
                blocks.forEach { block ->
                    addJsonObject {
                        put("id", block.id)
                        put("text", block.text)
                    }
                }
            }
        }
        return root.toString()
    }
}

package com.xiaoqiu.mangatranslator.translate

import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.util.TranslationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationLogicTest {

    @Test
    fun endpoint_default() {
        assertEquals(
            "https://api.deepseek.com/chat/completions",
            ApiHelpers.endpointFor("https://api.deepseek.com"),
        )
    }

    @Test
    fun endpoint_v1_with_slash() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            ApiHelpers.endpointFor("https://api.deepseek.com/v1/"),
        )
    }

    @Test
    fun endpoint_full_unchanged() {
        assertEquals(
            "https://example.com/chat/completions",
            ApiHelpers.endpointFor("https://example.com/chat/completions"),
        )
    }

    @Test
    fun parser_plain_object() {
        val map = TranslationResponseParser.parse(
            """{"translations":[{"id":"b1","zh":"你好"},{"id":"b2","zh":"再见"}]}""",
        )
        assertEquals("你好", map["b1"])
        assertEquals("再见", map["b2"])
    }

    @Test
    fun parser_code_fence_and_noise() {
        val content = "好的，以下是翻译：\n```json\n{\"translations\":[{\"id\":\"b1\",\"zh\":\"早上好\"}]}\n```"
        assertEquals("早上好", TranslationResponseParser.parse(content)["b1"])
    }

    @Test
    fun parser_top_level_array_and_translation_field() {
        val map = TranslationResponseParser.parse("""[{"id":"b1","translation":"好"}]""")
        assertEquals("好", map["b1"])
    }

    @Test
    fun parser_plain_map_fallback() {
        assertEquals("嗯", TranslationResponseParser.parse("""{"b1":"嗯"}""")["b1"])
    }

    @Test
    fun parser_translations_as_map() {
        val map = TranslationResponseParser.parse("""{"translations":{"b1":"早上好","b2":"晚安"}}""")
        assertEquals("早上好", map["b1"])
        assertEquals("晚安", map["b2"])
    }

    @Test
    fun parser_invalid_throws_translation_exception() {
        try {
            TranslationResponseParser.parse("not json at all")
            throw AssertionError("expected TranslationException")
        } catch (expected: TranslationException) {
            assertTrue(expected.message!!.isNotBlank())
        }
    }

    @Test
    fun chunking_by_count() {
        val blocks = (1..95).map { PromptBlock("b$it", "text$it") }
        val chunks = ApiHelpers.chunkPromptBlocks(blocks)
        assertEquals(2, chunks.size)
        assertEquals(60, chunks[0].size)
        assertEquals(35, chunks[1].size)
        assertEquals(95, chunks.sumOf { it.size })
    }

    @Test
    fun chunking_by_chars() {
        val blocks = listOf(
            PromptBlock("b1", "a".repeat(3000)),
            PromptBlock("b2", "b".repeat(3000)),
            PromptBlock("b3", "c".repeat(500)),
        )
        val chunks = ApiHelpers.chunkPromptBlocks(blocks)
        assertEquals(2, chunks.size)
        assertEquals(listOf("b1"), chunks[0].map { it.id })
        assertEquals(listOf("b2", "b3"), chunks[1].map { it.id })
    }

    @Test
    fun prompt_contains_blocks_and_json_mode_keyword() {
        val content = TranslationPrompt.buildUserContent(
            listOf(PromptBlock("b1", "こんにちは")),
            SourceLanguage.JA,
        )
        assertTrue(content.contains("\"b1\""))
        assertTrue(content.contains("こんにちは"))
        assertTrue(content.contains("\"targetLanguage\":\"zh-Hans\""))
        assertTrue(TranslationPrompt.systemPrompt.contains("json", ignoreCase = true))
    }
}

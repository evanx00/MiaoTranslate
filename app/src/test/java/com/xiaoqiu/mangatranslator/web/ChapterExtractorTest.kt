package com.xiaoqiu.mangatranslator.web

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterExtractorTest {

    @Test
    fun extract_lazyPictureAnchorSrcset_andFilterNoise() {
        val html = """
            <html><head><title> 第1话 - 测试 </title></head><body>
              <img src="data:image/gif;base64,AAAA" data-src="/images/page1.jpg">
              <img src="loading.gif" data-original="/images/page2.jpg?x=1&amp;y=2">
              <a href="/full/page3.png"><img src="/thumbs/page3.png"></a>
              <picture>
                <source srcset="/images/page4-small.webp 480w, /images/page4-large.webp 1200w">
                <img src="/images/page4-small.webp">
              </picture>
              <img src="https://example.com/images/page1.jpg">
              <img src="/images/page5.jpg" srcset="/images/page5-480.jpg 480w, /images/page5-large.jpg 960w">
              <img src="/static/logo.png">
              <img src="/static/icon-search.svg">
              <img src="/images/spacer.gif">
            </body></html>
        """.trimIndent()
        val result = ChapterExtractor.extract(html, "https://example.com/manga/ch1/")
        assertEquals("第1话 - 测试", result.title)
        assertEquals(
            listOf(
                "https://example.com/images/page1.jpg",
                "https://example.com/images/page2.jpg?x=1&y=2",
                "https://example.com/full/page3.png",
                "https://example.com/images/page4-large.webp",
                "https://example.com/images/page5-large.jpg",
            ),
            result.images,
        )
    }

    @Test
    fun extract_scriptImageArrayFallback() {
        val html = """
            <html><head><title>Reader</title><script>
            window.__DATA__ = {"images":["https:\/\/cdn.example.com\/p\/1.jpg","\/p\/2.jpg","\/icons\/logo.png","https:\/\/cdn.example.com\/p\/3.webp?token=abc\u0026x=1"]};
            </script></head><body><div id="app"></div></body></html>
        """.trimIndent()
        val result = ChapterExtractor.extract(html, "https://site.test/reader/ch1")
        assertEquals(
            listOf(
                "https://cdn.example.com/p/1.jpg",
                "https://site.test/p/2.jpg",
                "https://cdn.example.com/p/3.webp?token=abc&x=1",
            ),
            result.images,
        )
    }

    @Test
    fun extract_doesNotFilterByKeywordsInHostname() {
        val html = """
            <html><body>
              <img src="https://banner.example.com/img/page1.jpg">
              <img src="https://lazy-cdn.example.com/p/page2.jpg">
            </body></html>
        """.trimIndent()
        val result = ChapterExtractor.extract(html, "https://example.com/ch1/")
        assertEquals(
            listOf(
                "https://banner.example.com/img/page1.jpg",
                "https://lazy-cdn.example.com/p/page2.jpg",
            ),
            result.images,
        )
    }

    @Test
    fun normalizeUrl_handlesRelativeProtocolRelativeAndData() {
        assertEquals(
            "https://example.com/images/1.jpg",
            ChapterExtractor.normalizeUrl("/images/1.jpg", "https://example.com/manga/ch1/"),
        )
        assertEquals(
            "https://example.com/manga/ch1/2.jpg",
            ChapterExtractor.normalizeUrl("2.jpg", "https://example.com/manga/ch1/"),
        )
        assertEquals(
            "https://cdn.example.com/3.png",
            ChapterExtractor.normalizeUrl("//cdn.example.com/3.png", "https://example.com/manga/ch1/"),
        )
        assertNull(ChapterExtractor.normalizeUrl("data:image/png;base64,AAAA", "https://example.com/"))
        assertNull(ChapterExtractor.normalizeUrl("javascript:void(0)", "https://example.com/"))
    }

    @Test
    fun normalizeUserInput_extractsFromSharedText() {
        assertEquals(
            "https://example.com/manga/ch-12?from=share",
            ChapterExtractor.normalizeUserInput("看看这个：https://example.com/manga/ch-12?from=share。"),
        )
        assertEquals(
            "https://example.com/ch/1",
            ChapterExtractor.normalizeUserInput("example.com/ch/1"),
        )
        assertNull(ChapterExtractor.normalizeUserInput("今天天气不错"))
        assertNull(ChapterExtractor.normalizeUserInput("ftp://example.com/a"))
        assertNull(ChapterExtractor.normalizeUserInput("javascript:alert(1)"))
    }

    @Test
    fun canonicalUrl_normalizesForResumeMatching() {
        assertEquals(
            "https://example.com/manga/ch1",
            ChapterExtractor.canonicalUrl("HTTPS://Example.COM/manga/ch1/#top"),
        )
        assertEquals(
            "https://example.com/manga/ch1?a=1",
            ChapterExtractor.canonicalUrl("https://example.com/manga/ch1/?a=1#frag"),
        )
        assertEquals(
            "https://example.com/x",
            ChapterExtractor.canonicalUrl("https://example.com:443/x"),
        )
        assertEquals(
            "http://example.com:8080/a/b",
            ChapterExtractor.canonicalUrl("http://example.com:8080/a/b/"),
        )
    }

    @Test
    fun pickLargestFromSrcset_byWidthAndDensity() {
        assertEquals(
            "/a-1200.jpg",
            ChapterExtractor.pickLargestFromSrcset("/a-480.jpg 480w, /a-1200.jpg 1200w, /a-800.jpg 800w"),
        )
        assertEquals(
            "/a@3x.jpg",
            ChapterExtractor.pickLargestFromSrcset("/a.jpg 1x, /a@2x.jpg 2x, /a@3x.jpg 3x"),
        )
        assertNull(ChapterExtractor.pickLargestFromSrcset("  "))
    }

    @Test
    fun isLikelyMangaPage_filtersBannersIconsAndExtremeStrips() {
        assertTrue(ChapterExtractor.isLikelyMangaPage(800, 1200))
        assertTrue(ChapterExtractor.isLikelyMangaPage(800, 4000))
        assertTrue(ChapterExtractor.isLikelyMangaPage(1200, 300))
        org.junit.Assert.assertFalse(ChapterExtractor.isLikelyMangaPage(1200, 200))
        org.junit.Assert.assertFalse(ChapterExtractor.isLikelyMangaPage(200, 1200))
        org.junit.Assert.assertFalse(ChapterExtractor.isLikelyMangaPage(800, 30000))
    }

    @Test
    fun webExtractParser_unwrapsJsonStringLiteralAndDeduplicates() {
        val inner = """{"url":"https://site.test/ch/1","title":"第一话","images":["https://cdn.test/1.jpg","https://cdn.test/2.png","javascript:bad","https://cdn.test/1.jpg"]}"""
        val wrapped = JsonPrimitive(inner).toString()
        val parsed = WebExtractParser.parse(wrapped)
        assertEquals("https://site.test/ch/1", parsed?.url)
        assertEquals("第一话", parsed?.title)
        assertEquals(listOf("https://cdn.test/1.jpg", "https://cdn.test/2.png"), parsed?.images)
        // 直接传 JSON 对象字符串也兼容
        assertEquals(2, WebExtractParser.parse(inner)?.images?.size)
        assertNull(WebExtractParser.parse("null"))
        assertNull(WebExtractParser.parse("not json"))
    }
}

package com.xiaoqiu.mangatranslator.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WnacgSupportTest {

    @Test
    fun readerDataUrl_detectsNewWnacgSlideReader_andKeepsCurrentMirrorOrigin() {
        val slide = """
            <html><head><script src="/photos-item-aid-405496.html"></script>
            <script>window.mReader = {}; window.mReader.cfg = {aid:405496, act:'slide'};</script></head>
            <body><div id="content"></div></body></html>
        """.trimIndent()
        assertEquals(
            "https://www.cloudwn.shop/photos-item-aid-405496.html",
            ChapterExtractor.readerDataUrl(slide, "https://www.cloudwn.shop/photos-slide-aid-405496.html"),
        )
        // 即使页面里没有显式写出 item 地址，也能从 slide URL 推出同域的图片列表地址
        assertEquals(
            "https://www.wnacg.com/photos-item-aid-405496.html",
            ChapterExtractor.readerDataUrl(
                "<html><script>window.mReader = {}</script></html>",
                "https://www.wnacg.com/photos-slide-aid-405496.html",
            ),
        )
        assertNull(ChapterExtractor.readerDataUrl("<html><body>普通文章</body></html>", "https://example.com/post/1"))
    }

    @Test
    fun extract_wnacgReaderItemData_readsPageUrlListDespiteTrailingComma() {
        val item = """
            <html><head><script>
            $(document).ready(function(){
                mReader.initData({"page_url":["http://img5.qy0.ru/data/4054/96/0001.webp?verify=1797595200-abc","http://img5.qy0.ru/data/4054/96/0002.webp?verify=1797595200-def",],"page_size":[[2560,3604],[2560,3610]],"chapter_type":0});
            });
            </script></head><body></body></html>
        """.trimIndent()
        val result = ChapterExtractor.extractReaderDataImages(item, "https://www.cloudwn.shop/photos-item-aid-405496.html")
        assertEquals(
            listOf(
                "http://img5.qy0.ru/data/4054/96/0001.webp?verify=1797595200-abc",
                "http://img5.qy0.ru/data/4054/96/0002.webp?verify=1797595200-def",
            ),
            result,
        )
        assertTrue(ChapterExtractor.isLikelyMangaPage(2560, 3604))
    }

    @Test
    fun candidatesFor_wnacgHost_triesOriginalThenOfficialMirrorsWithSamePathAndQuery() {
        val original = "https://www.wnacg.com/photos-slide-aid-405496.html?from=share#top"
        val candidates = WnacgMirrors.candidatesFor(original)
        assertEquals("https://www.wnacg.com/photos-slide-aid-405496.html?from=share", candidates.first())
        assertTrue(candidates.size >= 2)
        assertTrue(candidates.all { it.endsWith("/photos-slide-aid-405496.html?from=share") })
        assertTrue("https://www.cloudwn.shop/photos-slide-aid-405496.html?from=share" in candidates)
        assertEquals(candidates.size, candidates.toSet().size)
        // 从镜像链接进来也能换到其他官方线路
        val fromMirror = WnacgMirrors.candidatesFor("https://www.wnacg.buzz/photos-slide-aid-405496.html")
        assertEquals("https://www.wnacg.buzz/photos-slide-aid-405496.html", fromMirror.first())
        assertTrue("https://www.cloudwn.shop/photos-slide-aid-405496.html" in fromMirror)
        assertTrue("https://www.wnacg.com/photos-slide-aid-405496.html" !in fromMirror)
    }

    @Test
    fun candidatesFor_nonWnacgHost_neverRewritesToMirrors() {
        val other = "https://example.com/manga/chapter-1.html?p=2"
        assertEquals(listOf(other), WnacgMirrors.candidatesFor(other))
        assertEquals(false, WnacgMirrors.isWnacgUrl(other))
        assertTrue(WnacgMirrors.isWnacgUrl("https://wnacg.com/photos-slide-aid-1.html"))
        assertTrue(WnacgMirrors.isWnacgUrl("https://www.wnacg.com/photos-gallery-aid-1-page-1.html"))
    }
}

package com.xiaoqiu.mangatranslator.export

import com.xiaoqiu.mangatranslator.data.ChapterPage
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_FAILED
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_PENDING
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_OK
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_TRANSLATION_FAILED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportNamingTest {

    private fun page(index: Int, status: String) = ChapterPage(
        index = index,
        imageFile = "pages/page_$index.jpg",
        width = 800,
        height = 1200,
        status = status,
    )

    @Test
    fun readyForExport_keepsOnlyFinishedPagesInPageOrder() {
        val pages = listOf(
            page(5, PAGE_STATUS_PENDING),
            page(3, RUN_STATUS_OK),
            page(1, RUN_STATUS_NO_TEXT),
            page(4, RUN_STATUS_TRANSLATION_FAILED),
            page(2, PAGE_STATUS_FAILED),
            page(6, RUN_STATUS_OK),
        )
        assertEquals(listOf(1, 3, 6), ExportNaming.readyForExport(pages).map { it.index })
    }

    @Test
    fun safeTitle_removesPathCharactersAndFallsBack() {
        assertEquals("第1话_开始", ExportNaming.safeTitle("  第1话/开始  "))
        assertFalse(ExportNaming.safeTitle("a\\b:c*d?e\"f<g>h|i").contains('/'))
        assertEquals("漫画", ExportNaming.safeTitle("   "))
        assertEquals("漫画", ExportNaming.safeTitle(".."))
        assertTrue(ExportNaming.safeTitle("长".repeat(200)).length <= 48)
    }

    @Test
    fun imageNames_doNotOverwriteExistingFiles() {
        assertEquals("Pictures/译阅喵/第1话/", ExportNaming.imageRelativePath("第1话"))
        assertEquals("page_001.jpg", ExportNaming.imageDisplayName(1, emptySet()))
        val existing = mutableSetOf("page_001.jpg", "page_001_2.jpg")
        val next = ExportNaming.imageDisplayName(1, existing)
        assertEquals("page_001_3.jpg", next)
        assertEquals("page_120.jpg", ExportNaming.imageDisplayName(120, existing))
        assertEquals("Download/译阅喵/", ExportNaming.zipRelativePath())
        assertEquals("第1话_译文.zip", ExportNaming.zipDisplayName("第1话", emptySet()))
        assertEquals("第1话_译文_2.zip", ExportNaming.zipDisplayName("第1话", setOf("第1话_译文.zip")))
        assertEquals("第1话/page_001.jpg", ExportNaming.zipEntryName("第1话", "page_001.jpg"))
    }

    @Test
    fun zipReadme_containsChapterInfo() {
        val readme = ExportNaming.zipReadme("第1话", "https://example.com/ch/1", 12, "2026-12-19 18:00")
        assertTrue(readme.contains("第1话"))
        assertTrue(readme.contains("https://example.com/ch/1"))
        assertTrue(readme.contains("12 页"))
        assertTrue(readme.contains("2026-12-19 18:00"))
    }
}

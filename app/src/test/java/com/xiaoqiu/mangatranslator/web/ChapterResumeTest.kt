package com.xiaoqiu.mangatranslator.web

import com.xiaoqiu.mangatranslator.data.ChapterPage
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_FAILED
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_PENDING
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_OK
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_TRANSLATION_FAILED
import com.xiaoqiu.mangatranslator.data.RunBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterResumeTest {

    private fun page(
        index: Int = 1,
        status: String,
        withBlocks: Boolean = false,
        imageUrl: String? = "https://img.example.com/p/$index.jpg",
    ): ChapterPage {
        val blocks = if (withBlocks) {
            listOf(
                RunBlock(
                    id = "b1",
                    left = 1f,
                    top = 2f,
                    right = 30f,
                    bottom = 40f,
                    original = "こんにちは",
                ),
            )
        } else {
            emptyList()
        }
        return ChapterPage(
            index = index,
            imageFile = "pages/page_$index.jpg",
            width = 800,
            height = 1200,
            status = status,
            blocks = blocks,
            imageUrl = imageUrl,
        )
    }

    @Test
    fun donePagesAreNeverRedone() {
        for (status in listOf(RUN_STATUS_OK, RUN_STATUS_NO_TEXT)) {
            val p = page(status = status, withBlocks = status == RUN_STATUS_OK)
            assertTrue(ChapterResume.isDone(p))
            assertFalse(ChapterResume.needsOcr(p))
            assertFalse(ChapterResume.needsTranslation(p))
        }
    }

    @Test
    fun pendingPageWithoutOcrNeedsOcrOnly() {
        val p = page(status = PAGE_STATUS_PENDING, withBlocks = false)
        assertTrue(ChapterResume.needsOcr(p))
        assertFalse(ChapterResume.needsTranslation(p))
    }

    @Test
    fun pendingPageWithOcrBlocksOnlyNeedsTranslation() {
        // App 在 OCR 完成、翻译前被杀：原文块已落盘，续做时不应重新 OCR
        val p = page(status = PAGE_STATUS_PENDING, withBlocks = true)
        assertFalse(ChapterResume.needsOcr(p))
        assertTrue(ChapterResume.needsTranslation(p))
    }

    @Test
    fun translationFailedPageOnlyRetriesTranslation() {
        val p = page(status = RUN_STATUS_TRANSLATION_FAILED, withBlocks = true)
        assertTrue(ChapterResume.isFailed(p))
        assertFalse(ChapterResume.isDone(p))
        assertFalse(ChapterResume.needsOcr(p))
        assertTrue(ChapterResume.needsTranslation(p))
    }

    @Test
    fun ocrFailedPageRetriesOcr() {
        val p = page(status = PAGE_STATUS_FAILED, withBlocks = false)
        assertTrue(ChapterResume.isFailed(p))
        assertTrue(ChapterResume.needsOcr(p))
        assertFalse(ChapterResume.needsTranslation(p))
    }

    @Test
    fun completeOnlyWhenEveryPageIsOkOrNoText() {
        assertFalse(ChapterResume.isComplete(emptyList()))
        assertTrue(
            ChapterResume.isComplete(
                listOf(
                    page(1, RUN_STATUS_OK, withBlocks = true),
                    page(2, RUN_STATUS_NO_TEXT),
                ),
            ),
        )
        assertFalse(
            ChapterResume.isComplete(
                listOf(
                    page(1, RUN_STATUS_OK, withBlocks = true),
                    page(2, RUN_STATUS_TRANSLATION_FAILED, withBlocks = true),
                ),
            ),
        )
        assertFalse(
            ChapterResume.isComplete(
                listOf(
                    page(1, RUN_STATUS_OK, withBlocks = true),
                    page(2, PAGE_STATUS_PENDING),
                ),
            ),
        )
    }

    @Test
    fun imageKeyIgnoresSignedQueryAndFragment() {
        val a = "https://cdn.example.com/pages/001.jpg?token=old&expires=1"
        val b = "https://CDN.example.com/pages/001.jpg?token=new&expires=2"
        val c = "https://cdn.example.com/pages/002.jpg?token=new"
        assertEquals(ChapterResume.imageKey(a), ChapterResume.imageKey(b))
        org.junit.Assert.assertNotEquals(ChapterResume.imageKey(a), ChapterResume.imageKey(c))
        assertEquals("cdn.example.com/pages/001.jpg", ChapterResume.imageKey(a))
        org.junit.Assert.assertNotEquals(
            ChapterResume.imageKey("https://cdn.example.com/img.jpg?id=1&token=a"),
            ChapterResume.imageKey("https://cdn.example.com/img.jpg?id=2&token=a"),
        )
    }

    @Test
    fun imageKeyKeepsQueryWhenPathHasNoImageExtension() {
        val a = "https://site.test/view.php?id=1&token=old"
        val b = "https://site.test/view.php?id=2&token=old"
        org.junit.Assert.assertNotEquals(ChapterResume.imageKey(a), ChapterResume.imageKey(b))
        assertEquals(
            ChapterResume.imageKey("https://site.test/view.php?id=1&token=old"),
            ChapterResume.imageKey("https://site.test/view.php?id=1&token=new"),
        )
        assertEquals(
            ChapterResume.imageKey("https://site.test/view.php?id=1&token=old"),
            ChapterResume.imageKey("https://SITE.test/view.php?id=1&token=new#frag"),
        )
    }
}

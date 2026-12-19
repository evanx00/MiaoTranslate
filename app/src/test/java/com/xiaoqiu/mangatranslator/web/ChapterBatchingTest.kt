package com.xiaoqiu.mangatranslator.web

import com.xiaoqiu.mangatranslator.data.ChapterPage
import com.xiaoqiu.mangatranslator.data.RunBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterBatchingTest {

    private fun page(index: Int, blocks: Int, charsPerBlock: Int): ChapterPage =
        ChapterPage(
            index = index,
            imageFile = "pages/page_$index.jpg",
            width = 800,
            height = 1200,
            blocks = (1..blocks).map { i ->
                RunBlock(
                    id = "b$i",
                    left = 0f,
                    top = 0f,
                    right = 10f,
                    bottom = 10f,
                    original = "あ".repeat(charsPerBlock),
                )
            },
        )

    @Test
    fun plan_empty() {
        assertTrue(ChapterBatching.plan(emptyList()).isEmpty())
    }

    @Test
    fun plan_limitsPagesPerGroup() {
        val pages = (1..10).map { page(it, blocks = 10, charsPerBlock = 10) }
        val groups = ChapterBatching.plan(pages)
        assertEquals(listOf(4, 4, 2), groups.map { it.size })
        assertEquals((1..10).toList(), groups.flatten().map { it.index })
    }

    @Test
    fun plan_limitsBlocksPerGroup() {
        val pages = (1..5).map { page(it, blocks = 25, charsPerBlock = 5) }
        val groups = ChapterBatching.plan(pages)
        assertEquals(listOf(2, 2, 1), groups.map { it.size })
        assertTrue(groups.all { group -> group.sumOf { it.blocks.size } <= 60 || group.size == 1 })
        assertEquals((1..5).toList(), groups.flatten().map { it.index })
    }

    @Test
    fun plan_limitsCharsPerGroup() {
        val pages = (1..3).map { page(it, blocks = 2, charsPerBlock = 1500) }
        val groups = ChapterBatching.plan(pages)
        assertEquals(listOf(1, 1, 1), groups.map { it.size })
    }

    @Test
    fun plan_oversizedSinglePageGetsOwnGroupAndNothingIsDropped() {
        val pages = listOf(
            page(1, blocks = 70, charsPerBlock = 10),
            page(2, blocks = 10, charsPerBlock = 10),
            page(3, blocks = 10, charsPerBlock = 10),
        )
        val groups = ChapterBatching.plan(pages)
        assertEquals(listOf(1, 2), groups.map { it.size })
        assertEquals(listOf(1, 2, 3), groups.flatten().map { it.index })
    }

    @Test
    fun canAppend_matchesPlanLimits() {
        val twoPages = listOf(page(1, blocks = 10, charsPerBlock = 10), page(2, blocks = 10, charsPerBlock = 10))
        assertTrue(ChapterBatching.canAppend(emptyList(), page(1, blocks = 999, charsPerBlock = 9999)))
        assertTrue(ChapterBatching.canAppend(twoPages, page(3, blocks = 10, charsPerBlock = 10)))
        assertFalse(ChapterBatching.canAppend(List(4) { page(it + 1, blocks = 1, charsPerBlock = 1) }, page(5, blocks = 1, charsPerBlock = 1)))
        assertFalse(ChapterBatching.canAppend(List(2) { page(it + 1, blocks = 25, charsPerBlock = 5) }, page(3, blocks = 11, charsPerBlock = 5)))
        assertFalse(ChapterBatching.canAppend(listOf(page(1, blocks = 2, charsPerBlock = 1500)), page(2, blocks = 2, charsPerBlock = 1500)))
    }

    @Test
    fun isFull_flushesAsSoonAsBatchIsReady() {
        assertFalse(ChapterBatching.isFull(emptyList()))
        assertFalse(ChapterBatching.isFull(listOf(page(1, blocks = 10, charsPerBlock = 10))))
        assertTrue(ChapterBatching.isFull(List(4) { page(it + 1, blocks = 1, charsPerBlock = 1) }))
        assertTrue(ChapterBatching.isFull(listOf(page(1, blocks = 60, charsPerBlock = 1))))
        assertTrue(ChapterBatching.isFull(listOf(page(1, blocks = 60, charsPerBlock = 90))))
        assertTrue(ChapterBatching.isFull(listOf(page(1, blocks = 5, charsPerBlock = 1000))))
    }
}

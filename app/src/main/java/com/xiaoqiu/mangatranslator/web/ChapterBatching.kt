package com.xiaoqiu.mangatranslator.web

import com.xiaoqiu.mangatranslator.data.ChapterPage

/**
 * 整话翻译的分批策略（纯逻辑，方便单测）：
 * 按页顺序把相邻页合并成小批次，每批尽量不超过单次请求上限（60 个文本块 / 5000 字），最多 4 页；
 * 单页本身超过上限时独占一批（交给翻译客户端内部再分批）。
 */
object ChapterBatching {
    const val MAX_BLOCKS_PER_REQUEST = 60
    const val MAX_CHARS_PER_REQUEST = 5000
    const val MAX_PAGES_PER_REQUEST = 4

    private fun blocksChars(page: ChapterPage): Int = page.blocks.sumOf { it.original.length }

    /**
     * 边取图边翻译（流式）时使用：当前缓冲区还能不能直接放下下一张 OCR 好的页。
     * 与 [plan] 的规则一致（≤4 页 / 60 块 / 5000 字）；空缓冲区永远可以放下第一页，
     * 即使单页本身就超过上限也独占一批。
     */
    fun canAppend(current: List<ChapterPage>, next: ChapterPage): Boolean {
        if (current.isEmpty()) return true
        if (current.size >= MAX_PAGES_PER_REQUEST) return false
        if (current.sumOf { it.blocks.size } + next.blocks.size > MAX_BLOCKS_PER_REQUEST) return false
        if (current.sumOf { blocksChars(it) } + blocksChars(next) > MAX_CHARS_PER_REQUEST) return false
        return true
    }

    /** 当前缓冲区是否已经达到任一上限，应立即发给 DeepSeek 翻译（让前面的页尽快可读）。 */
    fun isFull(current: List<ChapterPage>): Boolean {
        if (current.isEmpty()) return false
        if (current.size >= MAX_PAGES_PER_REQUEST) return true
        if (current.sumOf { it.blocks.size } >= MAX_BLOCKS_PER_REQUEST) return true
        if (current.sumOf { blocksChars(it) } >= MAX_CHARS_PER_REQUEST) return true
        return false
    }

    fun plan(pages: List<ChapterPage>): List<List<ChapterPage>> {
        val groups = ArrayList<List<ChapterPage>>()
        var current = ArrayList<ChapterPage>()
        for (page in pages) {
            if (current.isNotEmpty() && !canAppend(current, page)) {
                groups.add(current)
                current = ArrayList()
            }
            current.add(page)
        }
        if (current.isNotEmpty()) groups.add(current)
        return groups
    }
}

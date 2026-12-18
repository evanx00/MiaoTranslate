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

    fun plan(pages: List<ChapterPage>): List<List<ChapterPage>> {
        val groups = ArrayList<List<ChapterPage>>()
        var current = ArrayList<ChapterPage>()
        var blocks = 0
        var chars = 0
        for (page in pages) {
            val pageBlocks = page.blocks.size
            val pageChars = page.blocks.sumOf { it.original.length }
            if (current.isNotEmpty() && (
                    current.size >= MAX_PAGES_PER_REQUEST ||
                        blocks + pageBlocks > MAX_BLOCKS_PER_REQUEST ||
                        chars + pageChars > MAX_CHARS_PER_REQUEST
                    )
            ) {
                groups.add(current)
                current = ArrayList()
                blocks = 0
                chars = 0
            }
            current.add(page)
            blocks += pageBlocks
            chars += pageChars
        }
        if (current.isNotEmpty()) groups.add(current)
        return groups
    }
}

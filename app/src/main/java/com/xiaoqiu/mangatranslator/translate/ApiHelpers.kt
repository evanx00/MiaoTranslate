package com.xiaoqiu.mangatranslator.translate

object ApiHelpers {

    const val MAX_BLOCKS_PER_CHUNK = 60
    const val MAX_CHARS_PER_CHUNK = 5000

    /** 兼容 `https://api.deepseek.com`、`.../v1`、`.../chat/completions` 几种写法。 */
    fun endpointFor(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    }

    fun chunkPromptBlocks(blocks: List<PromptBlock>): List<List<PromptBlock>> {
        if (blocks.isEmpty()) return emptyList()
        val chunks = ArrayList<List<PromptBlock>>()
        var current = ArrayList<PromptBlock>()
        var chars = 0
        for (block in blocks) {
            val len = block.text.length
            if (current.isNotEmpty() && (current.size >= MAX_BLOCKS_PER_CHUNK || chars + len > MAX_CHARS_PER_CHUNK)) {
                chunks.add(current)
                current = ArrayList()
                chars = 0
            }
            current.add(block)
            chars += len
        }
        if (current.isNotEmpty()) chunks.add(current)
        return chunks
    }
}

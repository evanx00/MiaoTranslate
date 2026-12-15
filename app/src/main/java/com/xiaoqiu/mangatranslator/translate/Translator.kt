package com.xiaoqiu.mangatranslator.translate

import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.ocr.TextBlock

interface Translator {
    /** 返回 id → 译文；缺失的 id 由调用方标记为失败/原文。 */
    suspend fun translate(
        blocks: List<TextBlock>,
        source: SourceLanguage,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Map<String, String>
}

package com.xiaoqiu.mangatranslator.ocr

import android.graphics.Bitmap
import android.graphics.RectF
import com.xiaoqiu.mangatranslator.data.SourceLanguage

data class TextBlock(
    val id: String,
    val rect: RectF,
    val text: String,
)

interface OcrEngine {
    /**
     * @param highQuality 精细识别（放大后再识别，小字更准；长图更慢）
     * @param onProgress 已处理分块数 / 总分块数（长图分段识别时用于显示进度）
     */
    suspend fun recognize(
        bitmap: Bitmap,
        language: SourceLanguage,
        highQuality: Boolean = true,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<TextBlock>
}

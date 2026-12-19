package com.xiaoqiu.mangatranslator.pipeline

import android.graphics.Bitmap
import android.graphics.RectF
import com.xiaoqiu.mangatranslator.data.RunBlock
import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.ocr.OcrEngine
import com.xiaoqiu.mangatranslator.ocr.TextBlock
import com.xiaoqiu.mangatranslator.translate.Translator
import com.xiaoqiu.mangatranslator.util.ImageUtils
import com.xiaoqiu.mangatranslator.util.UserFacingException

/**
 * 「框选补译」的公共实现（单屏结果页与整话阅读页共用）：
 * 用户在画面上框选一块漏译/没认出的文字（小字、艺术字等），对框选区域放大
 * （没认出来时再灰度 + 对比度增强）重新 OCR，合并成一块发给翻译，返回新的译文块。
 * [existingIds] 用来生成不与已有块冲突的新 id。
 */
object RegionSupplementer {

    suspend fun supplement(
        ocrEngine: OcrEngine,
        translator: Translator,
        frame: Bitmap,
        rawSelection: RectF,
        source: SourceLanguage,
        existingIds: Set<String>,
    ): RunBlock {
        val selection = RectF(
            rawSelection.left.coerceIn(0f, frame.width.toFloat()),
            rawSelection.top.coerceIn(0f, frame.height.toFloat()),
            rawSelection.right.coerceIn(0f, frame.width.toFloat()),
            rawSelection.bottom.coerceIn(0f, frame.height.toFloat()),
        )
        if (selection.width() < 24f || selection.height() < 24f) {
            throw UserFacingException("框选区域太小了，重新框大一点试试")
        }
        val cropLeft = selection.left.toInt().coerceIn(0, frame.width - 1)
        val cropTop = selection.top.toInt().coerceIn(0, frame.height - 1)
        val cropRight = selection.right.toInt().coerceIn(cropLeft + 1, frame.width)
        val cropBottom = selection.bottom.toInt().coerceIn(cropTop + 1, frame.height)
        val crop = Bitmap.createBitmap(frame, cropLeft, cropTop, cropRight - cropLeft, cropBottom - cropTop)
        val recognized = ArrayList<TextBlock>()
        try {
            // 第一次：直接把框选区域放大后识别（小字通常靠这一步就能救回来）
            val up1 = minOf(2.2f, 2200f / maxOf(crop.width, crop.height)).coerceAtLeast(1f)
            val scaled1 = Bitmap.createScaledBitmap(
                crop,
                (crop.width * up1).toInt().coerceAtLeast(1),
                (crop.height * up1).toInt().coerceAtLeast(1),
                true,
            )
            try {
                val blocks = ocrEngine.recognize(scaled1, source, highQuality = false)
                for (b in blocks) {
                    recognized.add(
                        TextBlock(
                            id = b.id,
                            rect = RectF(
                                cropLeft + b.rect.left / up1,
                                cropTop + b.rect.top / up1,
                                cropLeft + b.rect.right / up1,
                                cropTop + b.rect.bottom / up1,
                            ),
                            text = b.text,
                        ),
                    )
                }
            } finally {
                runCatching { scaled1.recycle() }
            }
            if (recognized.isEmpty()) {
                // 第二次：放大 + 灰度 + 对比度增强（浅色字、细字、背景干扰多的情况）
                val up2 = minOf(2.8f, 2200f / maxOf(crop.width, crop.height)).coerceAtLeast(1f)
                val enhanced = ImageUtils.enhanceForOcr(crop, up2)
                try {
                    val blocks = ocrEngine.recognize(enhanced, source, highQuality = false)
                    for (b in blocks) {
                        recognized.add(
                            TextBlock(
                                id = b.id,
                                rect = RectF(
                                    cropLeft + b.rect.left / up2,
                                    cropTop + b.rect.top / up2,
                                    cropLeft + b.rect.right / up2,
                                    cropTop + b.rect.bottom / up2,
                                ),
                                text = b.text,
                            ),
                        )
                    }
                } finally {
                    runCatching { enhanced.recycle() }
                }
            }
        } finally {
            runCatching { crop.recycle() }
        }
        if (recognized.isEmpty()) {
            throw UserFacingException("这块没认出文字…可以框小一点、只框住要翻译的字，再试一次")
        }
        val ordered = if (source == SourceLanguage.JA) {
            recognized.sortedWith(compareBy({ (it.rect.top / 40f).toInt() }, { -it.rect.right }))
        } else {
            recognized.sortedWith(compareBy({ (it.rect.top / 40f).toInt() }, { it.rect.left }))
        }
        val separator = if (source == SourceLanguage.JA) "" else " "
        val text = ordered.joinToString(separator) { it.text }.trim()
        if (text.isEmpty() || text.none { it.isLetter() }) {
            throw UserFacingException("这块没认出文字…可以框小一点、只框住要翻译的字，再试一次")
        }
        val union = RectF(ordered.first().rect)
        ordered.forEach { union.union(it.rect) }
        val padX = maxOf(6f, union.width() * 0.06f)
        val padY = maxOf(6f, union.height() * 0.10f)
        val box = RectF(
            (union.left - padX).coerceAtLeast(0f),
            (union.top - padY).coerceAtLeast(0f),
            (union.right + padX).coerceAtMost(frame.width.toFloat()),
            (union.bottom + padY).coerceAtMost(frame.height.toFloat()),
        )
        if (box.width() < 12f || box.height() < 12f) box.set(selection)

        var index = existingIds.size + 1
        var newId = "m$index"
        while (existingIds.contains(newId)) {
            index++
            newId = "m$index"
        }
        val block = TextBlock(id = newId, rect = box, text = text)
        val translations = translator.translate(listOf(block), source)
        val translated = translations[newId]?.trim()?.ifEmpty { null }
            ?: throw UserFacingException("补译的翻译没有返回结果，请重试")
        return RunBlock(
            id = newId,
            left = box.left,
            top = box.top,
            right = box.right,
            bottom = box.bottom,
            original = text,
            translation = translated,
            failed = false,
        )
    }
}

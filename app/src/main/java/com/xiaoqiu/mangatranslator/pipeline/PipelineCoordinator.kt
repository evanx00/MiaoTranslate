package com.xiaoqiu.mangatranslator.pipeline

import android.graphics.Bitmap
import android.graphics.RectF
import com.xiaoqiu.mangatranslator.data.PipelineStage
import com.xiaoqiu.mangatranslator.data.ProcessedRun
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_OK
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_TRANSLATION_FAILED
import com.xiaoqiu.mangatranslator.data.RunBlock
import com.xiaoqiu.mangatranslator.data.RunRecord
import com.xiaoqiu.mangatranslator.data.RunStore
import com.xiaoqiu.mangatranslator.data.SettingsStore
import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.ocr.OcrEngine
import com.xiaoqiu.mangatranslator.ocr.TextBlock
import com.xiaoqiu.mangatranslator.translate.Translator
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.ImageUtils
import com.xiaoqiu.mangatranslator.util.UserFacingException
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 截屏之后的流水线：存截图 → OCR → DeepSeek 翻译 → 落盘结果。
 * 翻译失败不丢原文：返回 translation_failed 记录，结果页展示原图并提供「重试」。
 */
class PipelineCoordinator(
    private val settings: SettingsStore,
    private val runStore: RunStore,
    private val ocrEngine: OcrEngine,
    private val translator: Translator,
) {

    suspend fun process(
        bitmap: Bitmap,
        onStage: (PipelineStage) -> Unit = {},
        onStatus: (String) -> Unit = {},
    ): ProcessedRun =
        withContext(Dispatchers.Default) {
            val runId = UUID.randomUUID().toString().replace("-", "").take(12)
            val sourceLanguage = settings.sourceLanguage
            val highQuality = settings.ocrHighQuality
            AppLog.i("Pipeline", "start run=$runId source=${sourceLanguage.code} size=${bitmap.width}x${bitmap.height} hq=$highQuality")

            onStage(PipelineStage.RECOGNIZING)
            val framePath = runStore.saveFrame(runId, bitmap)
            val blocks = ocrEngine.recognize(bitmap, sourceLanguage, highQuality = highQuality) { done, total ->
                onStatus(if (total > 1) "正在识别文字 $done/$total…" else "正在识别文字…")
            }
            AppLog.i("Pipeline", "ocr blocks=${blocks.size}")

            if (blocks.isEmpty()) {
                val record = RunRecord(
                    runId = runId,
                    createdAt = System.currentTimeMillis(),
                    frameWidth = bitmap.width,
                    frameHeight = bitmap.height,
                    sourceLanguage = sourceLanguage.code,
                    status = RUN_STATUS_NO_TEXT,
                    errorMessage = null,
                    blocks = emptyList(),
                )
                runStore.saveRecord(record)
                runStore.cleanup()
                return@withContext ProcessedRun(runId, framePath, record)
            }

            onStage(PipelineStage.TRANSLATING)
            onStatus("正在翻译成中文…")
            val translationResult: Result<Map<String, String>> = try {
                Result.success(
                    translator.translate(blocks, sourceLanguage) { done, total ->
                        onStatus(if (total > 1) "正在翻译 $done/$total…" else "正在翻译成中文…")
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val translations = translationResult.getOrNull().orEmpty()
            val translatedOk = translationResult.isSuccess && translations.isNotEmpty()
            if (!translatedOk) {
                AppLog.e("Pipeline", "translate failed: ${translationResult.exceptionOrNull()?.friendlyMessage()}")
            } else {
                AppLog.i("Pipeline", "translate ok: ${translations.size}/${blocks.size} blocks")
            }

            val record = if (translatedOk) {
                RunRecord(
                    runId = runId,
                    createdAt = System.currentTimeMillis(),
                    frameWidth = bitmap.width,
                    frameHeight = bitmap.height,
                    sourceLanguage = sourceLanguage.code,
                    status = RUN_STATUS_OK,
                    errorMessage = null,
                    blocks = blocks.map { block ->
                        val tr = translations[block.id]?.trim()?.ifEmpty { null }
                        RunBlock(
                            id = block.id,
                            left = block.rect.left,
                            top = block.rect.top,
                            right = block.rect.right,
                            bottom = block.rect.bottom,
                            original = block.text,
                            translation = tr,
                            failed = tr == null,
                        )
                    },
                )
            } else {
                val err = translationResult.exceptionOrNull()
                RunRecord(
                    runId = runId,
                    createdAt = System.currentTimeMillis(),
                    frameWidth = bitmap.width,
                    frameHeight = bitmap.height,
                    sourceLanguage = sourceLanguage.code,
                    status = RUN_STATUS_TRANSLATION_FAILED,
                    errorMessage = err?.friendlyMessage() ?: "翻译失败，请重试",
                    blocks = blocks.map { block ->
                        RunBlock(
                            id = block.id,
                            left = block.rect.left,
                            top = block.rect.top,
                            right = block.rect.right,
                            bottom = block.rect.bottom,
                            original = block.text,
                            translation = null,
                            failed = true,
                        )
                    },
                )
            }
            runStore.saveRecord(record)
            runStore.cleanup()
            ProcessedRun(runId, framePath, record)
        }

    /** 结果页点「重试」：沿用已识别的文本块，只重新请求翻译。 */
    suspend fun retryTranslation(runId: String): RunRecord = withContext(Dispatchers.Default) {
        val existing = runStore.loadRecord(runId)
            ?: throw UserFacingException("这条翻译记录已经失效，请重新截屏翻译")
        if (existing.blocks.isEmpty()) return@withContext existing
        val blocks = existing.blocks.map {
            TextBlock(id = it.id, rect = RectF(it.left, it.top, it.right, it.bottom), text = it.original)
        }
        val source = SourceLanguage.fromCode(existing.sourceLanguage)
        val translations = translator.translate(blocks, source)
        AppLog.i("Pipeline", "retry translate run=$runId ok=${translations.size}/${blocks.size}")
        if (translations.isEmpty()) throw UserFacingException("翻译结果为空，请重试")
        val updated = existing.copy(
            createdAt = System.currentTimeMillis(),
            status = RUN_STATUS_OK,
            errorMessage = null,
            blocks = existing.blocks.map { block ->
                val tr = translations[block.id]?.trim()?.ifEmpty { null }
                block.copy(translation = tr, failed = tr == null)
            },
        )
        runStore.saveRecord(updated)
        updated
    }

    /**
     * 结果页「补译」：用户在画面上框选一块漏译/没认出的文字（小字、艺术字等），
     * 对框选区域放大（+ 必要时灰度/对比度增强）再 OCR，合并成一块重新翻译，追加到结果里。
     */
    suspend fun supplementRegion(runId: String, frame: Bitmap, rawSelection: RectF): RunRecord =
        withContext(Dispatchers.Default) {
            val existing = runStore.loadRecord(runId)
                ?: throw UserFacingException("这条翻译记录已经失效，请重新截屏翻译")
            val selection = RectF(
                rawSelection.left.coerceIn(0f, frame.width.toFloat()),
                rawSelection.top.coerceIn(0f, frame.height.toFloat()),
                rawSelection.right.coerceIn(0f, frame.width.toFloat()),
                rawSelection.bottom.coerceIn(0f, frame.height.toFloat()),
            )
            if (selection.width() < 24f || selection.height() < 24f) {
                throw UserFacingException("框选区域太小了，重新框大一点试试")
            }
            val source = SourceLanguage.fromCode(existing.sourceLanguage)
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

            val existingIds = existing.blocks.map { it.id }.toSet()
            var index = existing.blocks.size + 1
            var newId = "m$index"
            while (existingIds.contains(newId)) {
                index++
                newId = "m$index"
            }
            val block = TextBlock(id = newId, rect = box, text = text)
            val translations = translator.translate(listOf(block), source)
            val translated = translations[newId]?.trim()?.ifEmpty { null }
                ?: throw UserFacingException("补译的翻译没有返回结果，请重试")
            val updated = existing.copy(
                createdAt = System.currentTimeMillis(),
                status = RUN_STATUS_OK,
                errorMessage = null,
                blocks = existing.blocks + RunBlock(
                    id = newId,
                    left = box.left,
                    top = box.top,
                    right = box.right,
                    bottom = box.bottom,
                    original = text,
                    translation = translated,
                    failed = false,
                ),
            )
            runStore.saveRecord(updated)
            AppLog.i("Pipeline", "supplement ok run=$runId id=$newId textLen=${text.length}")
            updated
        }
}

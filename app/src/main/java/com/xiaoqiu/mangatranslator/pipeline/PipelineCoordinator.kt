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
            val source = SourceLanguage.fromCode(existing.sourceLanguage)
            val newBlock = RegionSupplementer.supplement(
                ocrEngine = ocrEngine,
                translator = translator,
                frame = frame,
                rawSelection = rawSelection,
                source = source,
                existingIds = existing.blocks.map { it.id }.toSet(),
            )
            val updated = existing.copy(
                createdAt = System.currentTimeMillis(),
                status = RUN_STATUS_OK,
                errorMessage = null,
                blocks = existing.blocks + newBlock,
            )
            runStore.saveRecord(updated)
            AppLog.i("Pipeline", "supplement ok run=$runId id=${newBlock.id} textLen=${newBlock.original.length}")
            updated
        }
}

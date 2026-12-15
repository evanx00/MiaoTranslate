package com.xiaoqiu.mangatranslator.ocr

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.util.OcrException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min

/**
 * ML Kit 文本识别 v2（日语 / 拉丁语），本地离线运行。
 *
 * 长图处理：按 2000px 一段（相邻段重叠 260px）切片识别，保留原生分辨率；
 * 精细模式下每段再放大 1.4 倍，让小字更容易被检测到（代价是速度慢一些）。
 * 所有坐标统一换算回原始位图坐标系，供结果页覆盖渲染。
 */
class MlKitOcrEngine : OcrEngine {

    private data class RawBlock(
        val rect: RectF,
        val text: String,
        val clipped: Boolean,
    )

    override suspend fun recognize(
        bitmap: Bitmap,
        language: SourceLanguage,
        highQuality: Boolean,
        onProgress: (done: Int, total: Int) -> Unit,
    ): List<TextBlock> = withContext(Dispatchers.Default) {
        if (bitmap.width <= 0 || bitmap.height <= 0) return@withContext emptyList()
        val recognizer: TextRecognizer = when (language) {
            SourceLanguage.JA -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            SourceLanguage.EN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
        val separator = if (language == SourceLanguage.JA) "" else " "
        val raw = ArrayList<RawBlock>()
        try {
            val tileStarts = computeTileStarts(bitmap.height)
            val totalTiles = tileStarts.size
            onProgress(0, totalTiles)
            for ((index, tileTop) in tileStarts.withIndex()) {
                val tileH = min(TILE_HEIGHT, bitmap.height - tileTop)
                val tileBottom = tileTop + tileH
                val tile = Bitmap.createBitmap(bitmap, 0, tileTop, bitmap.width, tileH)
                var processed: Bitmap? = null
                try {
                    var factor = if (highQuality) 1.4f else 1.0f
                    val longSide = max(bitmap.width, tileH).toFloat()
                    if (longSide * factor > MAX_OCR_SIDE) {
                        factor = (MAX_OCR_SIDE / longSide).coerceAtLeast(1f)
                    }
                    val input: Bitmap = if (factor > 1.01f) {
                        Bitmap.createScaledBitmap(
                            tile,
                            (bitmap.width * factor).toInt().coerceAtLeast(1),
                            (tileH * factor).toInt().coerceAtLeast(1),
                            true,
                        ).also { processed = it }
                    } else {
                        tile
                    }
                    val result = recognizer.process(InputImage.fromBitmap(input, 0)).awaitTask()
                    for (block in result.textBlocks) {
                        val box = block.boundingBox ?: continue
                        val text = block.lines.joinToString(separator) { it.text }.trim()
                        if (text.isEmpty()) continue
                        if (text.none { it.isLetter() }) continue
                        val rect = RectF(
                            (box.left / factor).coerceAtLeast(0f),
                            (box.top / factor + tileTop).coerceAtLeast(0f),
                            (box.right / factor).coerceAtMost(bitmap.width.toFloat()),
                            (box.bottom / factor + tileTop).coerceAtMost(bitmap.height.toFloat()),
                        )
                        if (rect.width() < 6f || rect.height() < 6f) continue
                        val clipped = (rect.top <= tileTop + 1f && tileTop > 0) ||
                            (rect.bottom >= tileBottom - 1f && tileBottom < bitmap.height)
                        raw.add(RawBlock(rect, text, clipped))
                    }
                } finally {
                    processed?.let { runCatching { it.recycle() } }
                    runCatching { tile.recycle() }
                }
                onProgress(index + 1, totalTiles)
            }
        } catch (t: Throwable) {
            throw OcrException("文字识别失败：${t.message ?: "未知错误"}")
        } finally {
            runCatching { recognizer.close() }
        }

        // 去重：完整块优先，再按重叠率合并同一块在相邻分段里的重复结果。
        val orderedRaw = raw.sortedWith(
            compareBy<RawBlock> { it.clipped }
                .thenByDescending { it.rect.width() * it.rect.height() },
        )
        val accepted = ArrayList<RawBlock>()
        for (candidate in orderedRaw) {
            val duplicate = accepted.any { existing ->
                val inter = intersectionArea(existing.rect, candidate.rect)
                if (inter <= 0f) {
                    false
                } else {
                    val minArea = min(area(existing.rect), area(candidate.rect)).coerceAtLeast(1f)
                    val union = area(existing.rect) + area(candidate.rect) - inter
                    val iou = if (union > 0f) inter / union else 0f
                    val overlapRatio = inter / minArea
                    iou > 0.35f || overlapRatio > 0.55f || (existing.text == candidate.text && overlapRatio > 0.25f)
                }
            }
            if (!duplicate) accepted.add(candidate)
        }

        // 按阅读顺序编号：日语漫画从右到左、从上到下；英语从左到右
        val band = max(48f, bitmap.height * 0.012f)
        val sorted = if (language == SourceLanguage.JA) {
            accepted.sortedWith(compareBy({ (it.rect.top / band).toInt() }, { -it.rect.right }))
        } else {
            accepted.sortedWith(compareBy({ (it.rect.top / band).toInt() }, { it.rect.left }))
        }
        sorted.mapIndexed { index, b -> TextBlock(id = "b${index + 1}", rect = b.rect, text = b.text) }
    }

    private fun computeTileStarts(height: Int): List<Int> {
        if (height <= TILE_HEIGHT) return listOf(0)
        val starts = ArrayList<Int>()
        var top = 0
        while (true) {
            starts.add(top)
            if (top + TILE_HEIGHT >= height) break
            top += TILE_HEIGHT - TILE_OVERLAP
        }
        return starts
    }

    private fun area(r: RectF): Float = max(0f, r.width()) * max(0f, r.height())

    private fun intersectionArea(a: RectF, b: RectF): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        return (right - left) * (bottom - top)
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { if (cont.isActive) cont.resume(it) }
        addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
        addOnCanceledListener { if (cont.isActive) cont.cancel() }
    }

    companion object {
        private const val TILE_HEIGHT = 2000
        private const val TILE_OVERLAP = 260
        private const val MAX_OCR_SIDE = 2600f
    }
}

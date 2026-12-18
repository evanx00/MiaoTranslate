package com.xiaoqiu.mangatranslator.web

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 把下载到的漫画图片解码为「OCR 和阅读页共用」的规范化位图：
 * 保留原始比例，最高 1440 宽、14000 高、约 1200 万像素（避免超大条漫解码 OOM）。
 * 后续统一存成 JPEG，OCR 坐标与阅读页位图坐标一致。
 */
object ChapterImages {

    private const val MAX_WIDTH = 1440
    private const val MAX_HEIGHT = 14000
    private const val MAX_PIXELS = 12_000_000L
    private const val DECODE_PIXEL_LIMIT = 24_000_000L

    fun decodeNormalized(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (t: Throwable) {
            return null
        }
        val ow = bounds.outWidth
        val oh = bounds.outHeight
        if (ow <= 0 || oh <= 0) return null
        var sample = 1
        while ((ow / sample).toLong() * (oh / sample).toLong() > DECODE_PIXEL_LIMIT) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded: Bitmap = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (t: Throwable) {
            null
        } ?: return null
        val w = decoded.width
        val h = decoded.height
        if (w <= 0 || h <= 0) {
            decoded.recycle()
            return null
        }
        val scale = min(
            1f,
            minOf(
                MAX_WIDTH.toFloat() / w,
                MAX_HEIGHT.toFloat() / h,
                sqrt(MAX_PIXELS.toDouble() / (w.toLong() * h.toLong())).toFloat(),
            ),
        )
        if (scale >= 0.999f) return decoded
        return try {
            val scaled = Bitmap.createScaledBitmap(
                decoded,
                max(1, (w * scale).toInt()),
                max(1, (h * scale).toInt()),
                true,
            )
            if (scaled !== decoded) decoded.recycle()
            scaled
        } catch (t: Throwable) {
            decoded.recycle()
            null
        }
    }
}

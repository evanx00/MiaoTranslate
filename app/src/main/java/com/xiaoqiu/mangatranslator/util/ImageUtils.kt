package com.xiaoqiu.mangatranslator.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import kotlin.math.min
import kotlin.math.sqrt

object ImageUtils {

    private const val MAX_WIDTH = 1440
    private const val MAX_HEIGHT = 14000
    private const val MAX_PIXELS = 21_000_000L
    private const val DECODE_PIXEL_LIMIT = 30_000_000L

    /**
     * 从相册/分享的 Uri 读入 Bitmap。
     * - 普通图限制在合理尺寸内；
     * - 手机长截屏这类长图保留原生宽度、最高 14000px，交给 OCR 引擎分段识别，避免整张缩得太小；
     * - 配合 AndroidManifest 的 largeHeap，长图也有足够内存余量。
     */
    fun loadBitmapFromUri(context: Context, uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw UserFacingException("读不到这张图片，换一张试试")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw UserFacingException("这张图片好像打不开，换一张试试")
        }
        var sample = 1
        while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > DECODE_PIXEL_LIMIT) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: throw UserFacingException("读不到这张图片，换一张试试")

        val w = decoded.width
        val h = decoded.height
        if (w <= 0 || h <= 0) throw UserFacingException("这张图片好像打不开，换一张试试")
        val scale = minOf(
            1f,
            MAX_WIDTH.toFloat() / w,
            MAX_HEIGHT.toFloat() / h,
            sqrt(MAX_PIXELS.toDouble() / (w.toLong() * h.toLong())).toFloat(),
        )
        if (scale >= 0.999f) return decoded
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /** 给「补译」用：放大 + 灰度 + 提高对比度，帮助识别小字、浅色字。 */
    fun enhanceForOcr(source: Bitmap, scale: Float): Bitmap {
        val w = (source.width * scale).toInt().coerceAtLeast(1)
        val h = (source.height * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val gray = ColorMatrix().apply { setSaturation(0f) }
        val contrast = 1.8f
        val translate = 128f * (1f - contrast)
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        gray.postConcat(contrastMatrix)
        paint.colorFilter = ColorMatrixColorFilter(gray)
        canvas.drawBitmap(source, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
        return out
    }
}

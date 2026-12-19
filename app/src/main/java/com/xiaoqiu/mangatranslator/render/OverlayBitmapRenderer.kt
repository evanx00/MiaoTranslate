package com.xiaoqiu.mangatranslator.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/**
 * 把一个页面的译文覆盖层直接画进全分辨率位图（与阅读页 ResultOverlayView 的绘制规则一致）：
 * 底衬颜色/圆角、字号、横排折行、竖排从右到左，用于「下载译文图片 / 打包 ZIP」。
 * 纯离屏绘制，不依赖 View，可在后台线程逐页执行。
 */
object OverlayBitmapRenderer {

    fun renderTranslated(source: Bitmap, items: List<OverlayItem>): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(source, 0f, 0f, bitmapPaint)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        for (item in items) {
            if (item.translation.isBlank()) continue
            val box = item.box
            bgPaint.color = item.background
            canvas.drawRoundRect(box, item.radius, item.radius, bgPaint)

            val inner = item.inner
            val fontPx = item.fontSize
            textPaint.textSize = fontPx
            textPaint.color = item.foreground
            canvas.save()
            canvas.clipRect(inner)
            if (item.vertical) {
                drawVertical(canvas, textPaint, item, inner, fontPx)
            } else {
                drawHorizontal(canvas, textPaint, item, inner, fontPx)
            }
            canvas.restore()
        }
        return out
    }

    private fun drawHorizontal(canvas: Canvas, paint: Paint, item: OverlayItem, inner: RectF, fontPx: Float) {
        val lineHeight = fontPx * 1.18f
        val totalH = item.lines.size * lineHeight
        val startY = inner.top + (inner.height() - totalH) / 2f
        val fm = paint.fontMetrics
        for ((index, line) in item.lines.withIndex()) {
            val y0 = startY + index * lineHeight
            val baseline = y0 + lineHeight / 2f - (fm.ascent + fm.descent) / 2f
            canvas.drawText(line, inner.centerX(), baseline, paint)
        }
    }

    private fun drawVertical(canvas: Canvas, paint: Paint, item: OverlayItem, inner: RectF, fontPx: Float) {
        val cols = item.columns
        if (cols.isEmpty()) return
        val cellH = fontPx * 1.08f
        val cellW = fontPx * 1.05f
        val totalW = cols.size * cellW
        val startRightCenter = inner.centerX() + totalW / 2f - cellW / 2f
        val fm = paint.fontMetrics
        for ((ci, col) in cols.withIndex()) {
            val centerX = startRightCenter - ci * cellW
            val colH = col.length * cellH
            val startY = inner.top + (inner.height() - colH) / 2f
            for ((ri, ch) in col.withIndex()) {
                val baseline = startY + ri * cellH + cellH / 2f - (fm.ascent + fm.descent) / 2f
                canvas.drawText(ch.toString(), centerX, baseline, paint)
            }
        }
    }
}

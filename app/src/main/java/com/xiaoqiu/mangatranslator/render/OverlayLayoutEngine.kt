package com.xiaoqiu.mangatranslator.render

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.xiaoqiu.mangatranslator.data.OverlayStyle
import com.xiaoqiu.mangatranslator.data.RunBlock
import kotlin.math.max
import kotlin.math.min

/**
 * 把「原文区域 + 译文」算成可绘制的块：
 * - 底衬：自动取原区域中位色 / 白底 / 黑底
 * - 横排：折行 + 二分字号自适应；竖排（窄高框）：按列从右到左
 * 纯计算逻辑，在后台线程调用，结果缓存到 OverlayItem 供 View 绘制。
 */
object OverlayLayoutEngine {

    // 阅读页排版与「下载图片」的离线排版可能同时在不同线程计算，文字测量用的 Paint 不能共用同一个实例。
    private val measurePaintLocal: ThreadLocal<Paint> = ThreadLocal.withInitial {
        newMeasurePaint()
    }

    private fun newMeasurePaint(): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }

    private fun measurePaint(): Paint {
        val cached = measurePaintLocal.get()
        if (cached != null) return cached
        val created = newMeasurePaint()
        measurePaintLocal.set(created)
        return created
    }

    fun compute(bitmap: Bitmap, blocks: List<RunBlock>, style: OverlayStyle): List<OverlayItem> {
        val items = ArrayList<OverlayItem>()
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f) return items
        // 用短边做字号参考：竖屏(1260 宽)和横屏(1260 高)下的可读字号基准一致
        val refSize = min(bw, bh)
        for (block in blocks) {
            val translation = block.translation?.trim().orEmpty()
            if (translation.isEmpty()) continue
            val raw = RectF(block.left, block.top, block.right, block.bottom)
            if (raw.width() < 2f || raw.height() < 2f) continue
            val padX = max(4f, raw.width() * 0.08f)
            val padY = max(4f, raw.height() * 0.14f)
            val box = RectF(
                (raw.left - padX).coerceAtLeast(0f),
                (raw.top - padY).coerceAtLeast(0f),
                (raw.right + padX).coerceAtMost(bw),
                (raw.bottom + padY).coerceAtMost(bh),
            )
            if (box.width() < 8f || box.height() < 8f) continue
            val innerPad = max(3f, min(box.width(), box.height()) * 0.09f)
            val inner = RectF(box.left + innerPad, box.top + innerPad, box.right - innerPad, box.bottom - innerPad)
            if (inner.width() < 6f || inner.height() < 6f) continue
            val (bg, fg) = resolveColors(bitmap, raw, style)
            val radius = min(box.width(), box.height()) * 0.16f
            val vertical = raw.height() > raw.width() * 1.35f
            val item = if (vertical) {
                layoutVertical(block, translation, box, inner, bg, fg, radius, refSize)
            } else {
                layoutHorizontal(block, translation, box, inner, bg, fg, radius, refSize)
            }
            if (item != null) items.add(item)
        }
        return items
    }

    private fun resolveColors(bitmap: Bitmap, raw: RectF, style: OverlayStyle): Pair<Int, Int> {
        when (style) {
            OverlayStyle.WHITE -> return Color.rgb(248, 245, 238) to Color.rgb(26, 26, 30)
            OverlayStyle.DARK -> return Color.rgb(24, 24, 28) to Color.rgb(250, 250, 250)
            OverlayStyle.AUTO -> Unit
        }
        val sampled = runCatching { sampleMedianColor(bitmap, raw) }.getOrDefault(Color.WHITE)
        val r = Color.red(sampled)
        val g = Color.green(sampled)
        val b = Color.blue(sampled)
        val lum = (299 * r + 587 * g + 114 * b) / 1000
        val fg = if (lum >= 150) Color.rgb(24, 24, 26) else Color.rgb(250, 250, 250)
        return sampled to fg
    }

    private fun sampleMedianColor(bitmap: Bitmap, rect: RectF): Int {
        val left = rect.left.toInt().coerceIn(0, bitmap.width - 1)
        val top = rect.top.toInt().coerceIn(0, bitmap.height - 1)
        val right = rect.right.toInt().coerceIn(left + 1, bitmap.width)
        val bottom = rect.bottom.toInt().coerceIn(top + 1, bitmap.height)
        val steps = 8
        val rs = ArrayList<Int>(steps * steps)
        val gs = ArrayList<Int>(steps * steps)
        val bs = ArrayList<Int>(steps * steps)
        for (iy in 0 until steps) {
            for (ix in 0 until steps) {
                val x = left + ((right - left) * ix / (steps - 1)).coerceIn(left, right - 1)
                val y = top + ((bottom - top) * iy / (steps - 1)).coerceIn(top, bottom - 1)
                val c = bitmap.getPixel(x, y)
                rs.add(Color.red(c))
                gs.add(Color.green(c))
                bs.add(Color.blue(c))
            }
        }
        rs.sort()
        gs.sort()
        bs.sort()
        val mid = rs.size / 2
        return Color.rgb(rs[mid], gs[mid], bs[mid])
    }

    private fun layoutHorizontal(
        block: RunBlock,
        text: String,
        box: RectF,
        inner: RectF,
        bg: Int,
        fg: Int,
        radius: Float,
        refSize: Float,
    ): OverlayItem {
        val innerW = inner.width()
        val innerH = inner.height()
        val minFont = max(14f, refSize * 0.024f)
        val maxFont = minOf(innerH * 0.94f, innerW, refSize * 0.10f).coerceAtLeast(minFont)
        var lo = minFont
        var hi = maxFont
        var bestSize = minFont
        var bestLines = wrapLines(text, minFont, innerW)
        repeat(16) {
            val mid = (lo + hi) / 2f
            val lines = wrapLines(text, mid, innerW)
            if (lines.size * lineHeight(mid) <= innerH + 0.5f) {
                bestSize = mid
                bestLines = lines
                lo = mid
            } else {
                hi = mid
            }
        }
        val maxLines = (innerH / lineHeight(bestSize)).toInt().coerceAtLeast(1)
        val finalLines = if (bestLines.size > maxLines) truncateLines(bestLines, maxLines, bestSize, innerW) else bestLines
        return OverlayItem(
            id = block.id,
            original = block.original,
            translation = text,
            box = box,
            inner = inner,
            background = bg,
            foreground = fg,
            fontSize = bestSize,
            radius = radius,
            vertical = false,
            lines = finalLines,
            columns = emptyList(),
        )
    }

    private fun layoutVertical(
        block: RunBlock,
        text: String,
        box: RectF,
        inner: RectF,
        bg: Int,
        fg: Int,
        radius: Float,
        refSize: Float,
    ): OverlayItem? {
        val chars = text.filter { !it.isWhitespace() }.toList()
        if (chars.isEmpty()) return null
        val n = chars.size
        val innerW = inner.width()
        val innerH = inner.height()
        val minFont = max(14f, refSize * 0.024f)
        val maxFont = minOf(innerW, innerH, refSize * 0.10f).coerceAtLeast(minFont)
        var lo = minFont
        var hi = maxFont
        var bestSize = minFont
        var bestCols = verticalColumns(chars, minFont, innerW, innerH)
        repeat(16) {
            val mid = (lo + hi) / 2f
            val cols = verticalColumns(chars, mid, innerW, innerH)
            if (cols.sumOf { it.length } >= n) {
                bestSize = mid
                bestCols = cols
                lo = mid
            } else {
                hi = mid
            }
        }
        if (bestCols.sumOf { it.length } < n) {
            val capacity = bestCols.sumOf { it.length }
            val flat = bestCols.joinToString("")
            val shown = flat.take((capacity - 1).coerceAtLeast(0)) + "…"
            bestCols = verticalColumns(shown.toList(), bestSize, innerW, innerH)
        }
        return OverlayItem(
            id = block.id,
            original = block.original,
            translation = text,
            box = box,
            inner = inner,
            background = bg,
            foreground = fg,
            fontSize = bestSize,
            radius = radius,
            vertical = true,
            lines = emptyList(),
            columns = bestCols,
        )
    }

    private fun verticalColumns(chars: List<Char>, fontSize: Float, innerW: Float, innerH: Float): List<String> {
        val cellH = fontSize * 1.08f
        val cellW = fontSize * 1.05f
        val rowsPerCol = (innerH / cellH).toInt().coerceAtLeast(1)
        val maxCols = (innerW / cellW).toInt().coerceAtLeast(1)
        val limit = rowsPerCol * maxCols
        val used = if (chars.size > limit) chars.take(limit) else chars
        return used.chunked(rowsPerCol).map { it.joinToString("") }
    }

    private fun lineHeight(fontSize: Float): Float = fontSize * 1.18f

    private fun wrapLines(text: String, fontSize: Float, maxWidth: Float): List<String> {
        val paint = measurePaint()
        paint.textSize = fontSize
        val lines = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            if (ch == '\n') {
                if (sb.isNotEmpty()) {
                    lines.add(sb.toString())
                    sb.setLength(0)
                }
                continue
            }
            sb.append(ch)
            if (sb.length > 1 && paint.measureText(sb.toString()) > maxWidth) {
                var breakIndex = sb.length - 1
                val isLatin = ch.code < 128
                if (isLatin) {
                    val lastSpace = sb.lastIndexOf(" ")
                    if (lastSpace > 0) breakIndex = lastSpace
                }
                val head = sb.substring(0, breakIndex).trimEnd()
                if (head.isNotEmpty()) lines.add(head)
                val remain = sb.substring(breakIndex).trimStart()
                sb.setLength(0)
                sb.append(remain)
            }
        }
        if (sb.isNotEmpty()) lines.add(sb.toString().trim())
        return if (lines.isEmpty()) listOf(text) else lines
    }

    private fun truncateLines(lines: List<String>, maxLines: Int, fontSize: Float, maxWidth: Float): List<String> {
        val kept = lines.take(maxLines.coerceAtLeast(1)).toMutableList()
        if (kept.isEmpty()) return kept
        var last = kept.removeAt(kept.size - 1)
        val paint = measurePaint()
        paint.textSize = fontSize
        while (last.isNotEmpty() && paint.measureText(last + "…") > maxWidth) {
            last = last.dropLast(1)
        }
        kept.add(last + "…")
        return kept
    }
}

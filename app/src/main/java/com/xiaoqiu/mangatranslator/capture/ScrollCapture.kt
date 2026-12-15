package com.xiaoqiu.mangatranslator.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.UserFacingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

data class ScrollCaptureOutcome(
    val bitmap: Bitmap,
    val pages: Int,
    val stitched: Boolean,
    val note: String,
)

/**
 * 自动滚屏采集：
 *   当前屏 → 无障碍手势上滑 → 等页面停稳 → 截下一屏 → 与上一屏做重叠匹配
 *   → 自动裁掉固定头尾（状态栏/标题栏/底部导航等）→ 把新内容拼进长图。
 *
 * 停止条件：页面无法滚动 / 已经到底 / 匹配失败 / 达到 10 屏或约 14000px 高度上限。
 * 如果一屏都没能拼成（页面不能滚、是分页阅读、或应用自己处理了手势），
 * 会退回「当前屏」的普通单屏结果，不影响原有使用。
 */
object ScrollCapture {

    const val MAX_PAGES = 10
    const val MAX_TOTAL_HEIGHT = 14000

    private const val COLS = 24
    private const val AFTER_SWIPE_DELAY_MS = 250L
    private const val SETTLE_DELAY_MS = 700L

    suspend fun run(
        onProgress: (page: Int, maxPages: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): ScrollCaptureOutcome = withContext(Dispatchers.Default) {
        val service = ScreenCaptureAccessibilityService.instance
            ?: throw UserFacingException("截屏权限还没开启，请先到权限引导里打开「无障碍截屏」")

        val first = when (val r = ScreenCapturer.capture()) {
            is CaptureResult.Success -> r.bitmap
            is CaptureResult.Failure -> throw UserFacingException(r.message)
        }
        val width = first.width
        val height = first.height

        var prev: Bitmap? = first
        var chromeKnown = false
        var topCrop = 0
        var bottomCrop = 0
        var baseCreated = false
        var appendedAny = false
        var pages = 1
        var totalHeight = 0
        var note = ""
        val strips = ArrayList<Bitmap>()
        // 首屏若没有固定栏要裁，cropRows 会直接返回 prevBmp 本身；这时首屏的所有权
        // 转交给 strips，后面不能再把它回收掉，否则拼图时就是 recycled bitmap。
        var baseSharesPrev = false

        try {
            while (pages < MAX_PAGES && !isCancelled()) {
                onProgress(pages + 1, MAX_PAGES)
                val swiped = runCatching { service.swipeUpForScroll() }.getOrDefault(false)
                if (!swiped) {
                    note = "无法自动滑动页面（可能该页面不支持滚动）"
                    break
                }
                delay(AFTER_SWIPE_DELAY_MS + SETTLE_DELAY_MS)
                val next = when (val r = ScreenCapturer.capture()) {
                    is CaptureResult.Success -> r.bitmap
                    is CaptureResult.Failure -> {
                        note = r.message
                        break
                    }
                }
                val prevBmp = prev
                if (prevBmp == null) {
                    next.recycle()
                    break
                }
                val prevRows = rowSamples(prevBmp, COLS)
                val nextRows = rowSamples(next, COLS)

                if (!chromeKnown) {
                    val bands = ScrollMatcher.detectStaticBands(prevRows, nextRows)
                    topCrop = bands.top
                    bottomCrop = bands.bottom
                    if (topCrop + bottomCrop > height * 0.40f) bottomCrop = 0
                    chromeKnown = true
                    AppLog.i("ScrollCapture", "chrome top=$topCrop bottom=$bottomCrop")
                }

                val contentHeight = height - topCrop - bottomCrop
                val minDelta = max(60, (height * 0.10f).toInt())
                val maxDelta = min((height * 0.88f).toInt(), contentHeight - 12)
                val match = ScrollMatcher.findScrollDelta(
                    prev = prevRows,
                    next = nextRows,
                    topSkip = topCrop + 2,
                    bottomSkip = bottomCrop + 2,
                    minDelta = minDelta,
                    maxDelta = maxDelta,
                )
                if (match == null) {
                    note = "页面没有继续滚动（可能已经到底）"
                    next.recycle()
                    break
                }
                val dy = match.delta
                val stripTop = height - bottomCrop - dy
                if (stripTop < topCrop || dy <= 0) {
                    note = "页面滚动位置异常，已停止"
                    next.recycle()
                    break
                }
                if (!baseCreated) {
                    val base = cropRows(prevBmp, topCrop, height - bottomCrop)
                    if (base.width <= 0 || base.height <= 0) {
                        next.recycle()
                        break
                    }
                    baseSharesPrev = !shouldRecyclePrevious(base, prevBmp)
                    strips.add(base)
                    totalHeight = base.height
                    baseCreated = true
                }
                if (totalHeight + dy > MAX_TOTAL_HEIGHT) {
                    note = "已达到长图高度上限"
                    next.recycle()
                    break
                }
                val strip = Bitmap.createBitmap(next, 0, stripTop, width, dy)
                strips.add(strip)
                totalHeight += dy
                pages++
                appendedAny = true
                AppLog.i("ScrollCapture", "page=$pages dy=$dy score=${"%.1f".format(match.score)} total=$totalHeight")
                if (!baseSharesPrev) runCatching { prevBmp.recycle() }
                baseSharesPrev = false
                prev = next
            }
        } catch (t: Throwable) {
            val p = prev
            prev = null
            runCatching { p?.recycle() }
            strips.forEach { runCatching { it.recycle() } }
            throw t
        }

        val lastScreen = prev
        prev = null

        if (!appendedAny) {
            // 一屏都没拼成：退回当前屏的普通单屏结果
            // 若首屏被直接当成 base 收进 strips（无固定栏可裁），它就是 lastScreen，
            // 要留给调用方继续 OCR，不能在这里回收掉。
            strips.forEach { strip -> if (strip !== lastScreen) runCatching { strip.recycle() } }
            val keep = lastScreen ?: first
            return@withContext ScrollCaptureOutcome(
                bitmap = keep,
                pages = 1,
                stitched = false,
                note = note.ifBlank { "页面没有继续滚动，已按当前屏翻译" },
            )
        }

        runCatching { lastScreen?.recycle() }
        try {
            val out = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            var y = 0
            for (strip in strips) {
                canvas.drawBitmap(strip, 0f, y.toFloat(), null)
                y += strip.height
            }
            ScrollCaptureOutcome(bitmap = out, pages = pages, stitched = true, note = note)
        } finally {
            strips.forEach { runCatching { it.recycle() } }
        }
    }

    /** 把一屏缩成「每行 24 个亮度采样」，用于固定栏检测和重叠匹配。 */
    private fun rowSamples(bitmap: Bitmap, cols: Int): Array<IntArray> {
        val w = bitmap.width
        val h = bitmap.height
        val out = Array(h) { IntArray(cols) }
        val xs = IntArray(cols) { c -> ((c + 0.5f) * w / cols).toInt().coerceIn(0, w - 1) }
        for (y in 0 until h) {
            val row = out[y]
            for (c in 0 until cols) {
                val px = bitmap.getPixel(xs[c], y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                row[c] = (299 * r + 587 * g + 114 * b) / 1000
            }
        }
        return out
    }

    private fun cropRows(bitmap: Bitmap, top: Int, bottomExclusive: Int): Bitmap {
        val t = top.coerceIn(0, bitmap.height - 1)
        val b = bottomExclusive.coerceIn(t + 1, bitmap.height)
        return Bitmap.createBitmap(bitmap, 0, t, bitmap.width, b - t)
    }

    /**
     * 首屏裁切结果和上一屏是同一个对象时（没裁掉任何固定栏），它已经被放进拼图条列表，
     * 上一屏的 Bitmap 不能再由循环回收。抽成纯函数方便单测覆盖这条所有权规则。
     */
    internal fun shouldRecyclePrevious(base: Any?, previous: Any): Boolean = base !== previous
}

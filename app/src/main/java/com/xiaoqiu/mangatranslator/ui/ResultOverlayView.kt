package com.xiaoqiu.mangatranslator.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.xiaoqiu.mangatranslator.render.OverlayItem
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 冻结帧 + 译文覆盖层：
 * - 统一按宽度适配：普通图铺满宽度；长图/长截屏向下延伸，可直接上下拖动浏览
 * - 双指缩放（1x–4.5x）、拖动、点译文块看原文
 * - 框选模式：拖动出一个矩形，松手后把位图坐标回调给结果页做「补译」
 */
class ResultOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private var items: List<OverlayItem> = emptyList()
    private var selectedId: String? = null
    private var workW = 0
    private var workH = 0

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val scrimPaint = Paint().apply { color = Color.parseColor("#66000000") }
    private val selectionFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#33FFB4A8")
    }
    private val selectionStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFFFB4A8")
    }

    private var baseScale = 0f
    private var baseTx = 0f
    private var baseTy = 0f
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var pivotX = 0f
    private var pivotY = 0f

    var showTranslations: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var onBlockTap: ((OverlayItem?) -> Unit)? = null

    /** 框选补译模式：开启后单指拖动画框，松手回调位图坐标。 */
    var selectionMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                selectionRect = null
                invalidate()
            }
        }

    var onSelectionFinished: ((RectF) -> Unit)? = null

    /** 整话阅读模式：未放大时水平快滑翻页。forward=true 表示下一页（向左滑）。 */
    var onPageFlip: ((forward: Boolean) -> Unit)? = null

    private var selStartX = 0f
    private var selStartY = 0f
    private var selectionRect: RectF? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val oldZoom = zoom
            val newZoom = (zoom * detector.scaleFactor).coerceIn(1f, 4.5f)
            if (newZoom != oldZoom) {
                val fx = detector.focusX
                val fy = detector.focusY
                val baseX = (fx - pivotX - panX) / oldZoom + pivotX
                val baseY = (fy - pivotY - panY) / oldZoom + pivotY
                zoom = newZoom
                panX = fx - pivotX - (baseX - pivotX) * zoom
                panY = fy - pivotY - (baseY - pivotY) * zoom
                clampPan()
                invalidate()
            }
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            // 普通图在 1x 时 clampPan 会把位移收回去；长图/放大后则正常滚动
            panX -= distanceX
            panY -= distanceY
            clampPan()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (zoom <= 1.01f && abs(velocityX) >= 900f && abs(velocityX) > abs(velocityY) * 1.6f) {
                onPageFlip?.invoke(velocityX < 0)
                return true
            }
            return false
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onBlockTap?.invoke(findItemAt(e.x, e.y))
            return true
        }
    })

    init {
        isClickable = true
        contentDescription = "翻译结果画面"
        strokePaint.strokeWidth = 2.5f * density
        strokePaint.color = Color.parseColor("#FFFFB4A8")
        selectionStrokePaint.strokeWidth = 2.5f * density
    }

    fun setData(newBitmap: Bitmap?, newItems: List<OverlayItem>?, newSelectedId: String?) {
        val changedBitmap = bitmap !== newBitmap
        val changedItems = newItems != null && items !== newItems
        val changedSelected = selectedId != newSelectedId
        bitmap = newBitmap
        if (newItems != null) items = newItems
        selectedId = newSelectedId
        if (changedBitmap) {
            // 很长的长截图可能超过硬件加速的纹理尺寸上限；高图改用软件绘制保证能显示出来。
            val tall = newBitmap != null && newBitmap.height > 3800
            setLayerType(if (tall) LAYER_TYPE_SOFTWARE else LAYER_TYPE_NONE, null)
            zoom = 1f
            panX = 0f
            panY = 0f
            recomputeBase()
            clampPan()
        }
        if (changedBitmap || changedItems || changedSelected) invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        workW = w
        workH = h
        pivotX = w / 2f
        pivotY = h / 2f
        recomputeBase()
        clampPan()
        invalidate()
    }

    private fun recomputeBase() {
        val bmp = bitmap ?: return
        if (workW <= 0 || workH <= 0) return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        // 统一按宽度适配：长图自然向下延伸；比屏幕矮的图垂直居中。
        baseScale = workW / bw
        baseTx = 0f
        val scaledH = bh * baseScale
        baseTy = if (scaledH < workH) (workH - scaledH) / 2f else 0f
    }

    private fun clampPan() {
        val bmp = bitmap ?: return
        if (workW <= 0 || workH <= 0 || baseScale <= 0f) return
        val imgW = bmp.width * baseScale * zoom
        val imgH = bmp.height * baseScale * zoom
        // pan=0 时图片左上角在视图中的位置
        val left0 = (baseTx - pivotX) * zoom + pivotX
        val top0 = (baseTy - pivotY) * zoom + pivotY
        panX = if (imgW <= workW) {
            (workW - imgW) / 2f - left0
        } else {
            panX.coerceIn(workW - imgW - left0, -left0)
        }
        panY = if (imgH <= workH) {
            (workH - imgH) / 2f - top0
        } else {
            panY.coerceIn(workH - imgH - top0, -top0)
        }
    }

    private fun viewToBitmapX(vx: Float): Float = ((vx - pivotX - panX) / zoom + pivotX - baseTx) / baseScale

    private fun viewToBitmapY(vy: Float): Float = ((vy - pivotY - panY) / zoom + pivotY - baseTy) / baseScale

    private fun visibleBitmapRect(): RectF {
        val x1 = viewToBitmapX(0f)
        val x2 = viewToBitmapX(width.toFloat())
        val y1 = viewToBitmapY(0f)
        val y2 = viewToBitmapY(height.toFloat())
        return RectF(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
    }

    private fun rectsIntersect(a: RectF, b: RectF): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selectionMode) return handleSelectionTouch(event)
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleSelectionTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                selStartX = event.x
                selStartY = event.y
                selectionRect = RectF(selStartX, selStartY, selStartX, selStartY)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val r = selectionRect ?: return true
                r.set(
                    min(selStartX, event.x),
                    min(selStartY, event.y),
                    max(selStartX, event.x),
                    max(selStartY, event.y),
                )
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                val r = selectionRect
                selectionRect = null
                invalidate()
                if (r != null && r.width() >= 26f * density && r.height() >= 26f * density) {
                    val bmp = bitmap
                    if (bmp != null) {
                        val x1 = viewToBitmapX(r.left).coerceIn(0f, bmp.width.toFloat())
                        val y1 = viewToBitmapY(r.top).coerceIn(0f, bmp.height.toFloat())
                        val x2 = viewToBitmapX(r.right).coerceIn(0f, bmp.width.toFloat())
                        val y2 = viewToBitmapY(r.bottom).coerceIn(0f, bmp.height.toFloat())
                        val sel = RectF(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
                        if (sel.width() > 16f && sel.height() > 16f) {
                            performClick()
                            onSelectionFinished?.invoke(sel)
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                selectionRect = null
                invalidate()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun findItemAt(vx: Float, vy: Float): OverlayItem? {
        if (!showTranslations || selectionMode || baseScale <= 0f) return null
        val bx = viewToBitmapX(vx)
        val by = viewToBitmapY(vy)
        for (i in items.indices.reversed()) {
            val item = items[i]
            val b = item.box
            if (bx >= b.left - 2f && bx <= b.right + 2f && by >= b.top - 2f && by <= b.bottom + 2f) return item
        }
        return null
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.translate(panX, panY)
        canvas.scale(zoom, zoom, pivotX, pivotY)

        val s = baseScale
        canvas.drawBitmap(
            bmp,
            null,
            RectF(baseTx, baseTy, baseTx + bmp.width * s, baseTy + bmp.height * s),
            bitmapPaint,
        )

        if (showTranslations) {
            val visible = visibleBitmapRect()
            for (item in items) {
                if (!rectsIntersect(item.box, visible)) continue
                val box = RectF(
                    baseTx + item.box.left * s,
                    baseTy + item.box.top * s,
                    baseTx + item.box.right * s,
                    baseTy + item.box.bottom * s,
                )
                bgPaint.color = item.background
                canvas.drawRoundRect(box, item.radius * s, item.radius * s, bgPaint)

                val inner = RectF(
                    baseTx + item.inner.left * s,
                    baseTy + item.inner.top * s,
                    baseTx + item.inner.right * s,
                    baseTy + item.inner.bottom * s,
                )
                val fontPx = item.fontSize * s
                textPaint.textSize = fontPx
                textPaint.color = item.foreground
                textPaint.textAlign = Paint.Align.CENTER

                canvas.save()
                canvas.clipRect(inner)
                if (item.vertical) {
                    drawVertical(canvas, item, inner, fontPx)
                } else {
                    drawHorizontal(canvas, item, inner, fontPx)
                }
                canvas.restore()

                if (item.id == selectedId) {
                    canvas.drawRoundRect(box, item.radius * s, item.radius * s, strokePaint)
                }
            }
        }
        canvas.restore()

        // 框选补译：压暗画面 + 高亮选择框
        if (selectionMode) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            selectionRect?.let { r ->
                canvas.drawRect(r, selectionFillPaint)
                canvas.drawRect(r, selectionStrokePaint)
            }
        }
    }

    private fun drawHorizontal(canvas: Canvas, item: OverlayItem, inner: RectF, fontPx: Float) {
        val lineHeight = fontPx * 1.18f
        val totalH = item.lines.size * lineHeight
        val startY = inner.top + (inner.height() - totalH) / 2f
        val fm = textPaint.fontMetrics
        for ((index, line) in item.lines.withIndex()) {
            val y0 = startY + index * lineHeight
            val baseline = y0 + lineHeight / 2f - (fm.ascent + fm.descent) / 2f
            canvas.drawText(line, inner.centerX(), baseline, textPaint)
        }
    }

    private fun drawVertical(canvas: Canvas, item: OverlayItem, inner: RectF, fontPx: Float) {
        val cols = item.columns
        if (cols.isEmpty()) return
        val cellH = fontPx * 1.08f
        val cellW = fontPx * 1.05f
        val totalW = cols.size * cellW
        val startRightCenter = inner.centerX() + totalW / 2f - cellW / 2f
        val fm = textPaint.fontMetrics
        for ((ci, col) in cols.withIndex()) {
            val centerX = startRightCenter - ci * cellW
            val colH = col.length * cellH
            val startY = inner.top + (inner.height() - colH) / 2f
            for ((ri, ch) in col.withIndex()) {
                val baseline = startY + ri * cellH + cellH / 2f - (fm.ascent + fm.descent) / 2f
                canvas.drawText(ch.toString(), centerX, baseline, textPaint)
            }
        }
    }
}

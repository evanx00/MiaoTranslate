package com.xiaoqiu.mangatranslator.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.hypot
import kotlin.math.min

/**
 * 悬浮球：一个带猫耳的小圆球，单击触发翻译，拖动移动位置、松手贴边。
 */
class FloatingBallView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val sizePx = (60f * density).toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 25f * density
    }
    private val earPath = Path()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var wm: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var longPressed = false
    private var downAt = 0L

    var isBusy: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (value) {
                    removeCallbacks(fadeRunnable)
                    alpha = 1f
                } else {
                    scheduleFade(1500L)
                }
                invalidate()
            }
        }

    var onTap: (() -> Unit)? = null

    /** 长按：自动向下滚动并采集长图（由服务处理）。 */
    var onLongPress: (() -> Unit)? = null

    /** 闲置自动变淡开关（由服务从设置里读取）。 */
    var shouldAutoFade: () -> Boolean = { true }

    private val fadeRunnable = Runnable {
        if (!isBusy && shouldAutoFade() && visibility == VISIBLE) alpha = IDLE_ALPHA
    }

    private val longPressRunnable = Runnable {
        if (!dragging && params != null) {
            longPressed = true
            onLongPress?.invoke()
        }
    }

    val ballSizePx: Int get() = sizePx

    init {
        isClickable = true
        contentDescription = "译阅喵悬浮球：点击翻译当前屏，长按自动滚屏翻译长图"
    }

    fun attach(windowManager: WindowManager, layoutParams: WindowManager.LayoutParams) {
        wm = windowManager
        params = layoutParams
        windowManager.addView(this, layoutParams)
    }

    /** 点一下/重新显示时恢复不透明，并重新开始闲置计时。 */
    fun wakeUp() {
        alpha = 1f
        scheduleFade(FADE_DELAY_MS)
    }

    private fun scheduleFade(delayMs: Long) {
        removeCallbacks(fadeRunnable)
        if (shouldAutoFade() && !isBusy) postDelayed(fadeRunnable, delayMs)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        wakeUp()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(fadeRunnable)
        removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(sizePx, sizePx)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val radius = min(w, h) / 2f - 2f * density
        val baseColor = Color.parseColor("#F21F2937")

        // 猫耳
        paint.color = baseColor
        earPath.reset()
        earPath.moveTo(cx - radius * 0.80f, cy - radius * 0.38f)
        earPath.lineTo(cx - radius * 0.72f, cy - radius * 0.96f)
        earPath.lineTo(cx - radius * 0.16f, cy - radius * 0.70f)
        earPath.close()
        canvas.drawPath(earPath, paint)
        earPath.reset()
        earPath.moveTo(cx + radius * 0.80f, cy - radius * 0.38f)
        earPath.lineTo(cx + radius * 0.72f, cy - radius * 0.96f)
        earPath.lineTo(cx + radius * 0.16f, cy - radius * 0.70f)
        earPath.close()
        canvas.drawPath(earPath, paint)

        // 圆底
        canvas.drawCircle(cx, cy, radius, paint)
        // 细描边
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f * density
        paint.color = Color.parseColor("#66FFFFFF")
        canvas.drawCircle(cx, cy, radius - 0.8f * density, paint)
        paint.style = Paint.Style.FILL

        // 「译」字，稍微下移给猫耳让位
        val ty = cy + radius * 0.08f - (textPaint.ascent() + textPaint.descent()) / 2f
        canvas.drawText("译", cx, ty, textPaint)

        // 忙碌转圈
        if (isBusy) {
            val angle = (SystemClock.uptimeMillis() % 1200L) / 1200f * 360f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Color.parseColor("#FFFFB4A8")
            val arcRect = RectF(
                cx - radius - 5f * density,
                cy - radius - 5f * density,
                cx + radius + 5f * density,
                cy + radius + 5f * density,
            )
            canvas.drawArc(arcRect, angle, 110f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
            paint.style = Paint.Style.FILL
            postInvalidateOnAnimation()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = params ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(fadeRunnable)
                alpha = 1f
                downRawX = event.rawX
                downRawY = event.rawY
                startX = p.x
                startY = p.y
                dragging = false
                longPressed = false
                downAt = SystemClock.uptimeMillis()
                postDelayed(longPressRunnable, LONG_PRESS_DELAY_MS)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (longPressed) return true
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                    dragging = true
                    removeCallbacks(longPressRunnable)
                }
                if (dragging) {
                    val bounds = wm?.currentWindowMetrics?.bounds
                    val maxX = ((bounds?.width() ?: sizePx) - sizePx).coerceAtLeast(0)
                    val maxY = ((bounds?.height() ?: sizePx) - sizePx).coerceAtLeast(0)
                    p.x = (startX + dx.toInt()).coerceIn(0, maxX)
                    p.y = (startY + dy.toInt()).coerceIn(0, maxY)
                    wm?.updateViewLayout(this, p)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                if (longPressed) {
                    longPressed = false
                    dragging = false
                    scheduleFade(2200L)
                    return true
                }
                val elapsed = SystemClock.uptimeMillis() - downAt
                if (!dragging && event.actionMasked == MotionEvent.ACTION_UP && elapsed < 600L) {
                    performClick()
                    onTap?.invoke()
                } else if (dragging) {
                    // 松手后吸附到左右最近边
                    val bounds = wm?.currentWindowMetrics?.bounds
                    val w = bounds?.width() ?: (p.x + sizePx)
                    val maxX = (w - sizePx).coerceAtLeast(0)
                    p.x = if (p.x + sizePx / 2 < w / 2) 0 else maxX
                    wm?.updateViewLayout(this, p)
                }
                dragging = false
                scheduleFade(2200L)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    companion object {
        private const val IDLE_ALPHA = 0.35f
        private const val FADE_DELAY_MS = 3500L
        private const val LONG_PRESS_DELAY_MS = 550L

        fun createParams(context: Context, ballSizePx: Int): WindowManager.LayoutParams {
            val wm = context.getSystemService(WindowManager::class.java)
            val bounds = wm.currentWindowMetrics.bounds
            val density = context.resources.displayMetrics.density
            val params = WindowManager.LayoutParams(
                ballSizePx,
                ballSizePx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            )
            params.gravity = Gravity.TOP or Gravity.START
            params.x = (bounds.width() - ballSizePx - (6f * density).toInt()).coerceAtLeast(0)
            params.y = (bounds.height() * 0.62f).toInt()
            return params
        }
    }
}

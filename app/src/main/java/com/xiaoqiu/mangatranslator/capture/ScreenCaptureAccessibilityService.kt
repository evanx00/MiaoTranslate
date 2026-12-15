package com.xiaoqiu.mangatranslator.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 只做一件事：通过系统无障碍能力截取当前屏幕（API 30+）。
 * 悬浮球由 FloatingBallService 负责，二者解耦：无障碍被关闭时悬浮球仍在，点击时提示重新开启。
 */
class ScreenCaptureAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 本服务不读取界面内容，只用于截屏
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun captureToBitmap(displayId: Int, onResult: (Result<Bitmap>) -> Unit) {
        try {
            takeScreenshot(displayId, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val buffer: HardwareBuffer = result.hardwareBuffer
                    try {
                        val hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        val softwareBitmap = hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        if (softwareBitmap != null) {
                            onResult(Result.success(softwareBitmap))
                        } else {
                            onResult(Result.failure(IllegalStateException("系统返回了空画面")))
                        }
                    } catch (t: Throwable) {
                        onResult(Result.failure(t))
                    } finally {
                        runCatching { buffer.close() }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    onResult(Result.failure(IllegalStateException("takeScreenshot error=$errorCode")))
                }
            })
        } catch (t: Throwable) {
            onResult(Result.failure(t))
        }
    }

    /**
     * 自动滚屏采集用：从屏幕 78% 高度慢速滑到 20% 高度（约 0.58 屏），
     * 用慢速拖拽尽量减少惯性滚动，方便下一屏与上一屏做重叠匹配。
     * 需要 accessibility_service_config 里声明 android:canPerformGestures="true"。
     */
    suspend fun swipeUpForScroll(): Boolean = withContext(Dispatchers.Main) {
        val bounds = getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
            ?: return@withContext false
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return@withContext false
        val path = Path().apply {
            moveTo(w * 0.5f, h * 0.74f)
            lineTo(w * 0.5f, h * 0.30f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, SCROLL_SWIPE_DURATION_MS))
            .build()
        withTimeoutOrNull(2500L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    Handler(Looper.getMainLooper()),
                )
                if (!dispatched && cont.isActive) cont.resume(false)
            }
        } ?: false
    }

    companion object {
        private const val SCROLL_SWIPE_DURATION_MS = 650L

        @Volatile
        var instance: ScreenCaptureAccessibilityService? = null
            private set
    }
}

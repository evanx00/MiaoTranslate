package com.xiaoqiu.mangatranslator.capture

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

sealed interface CaptureResult {
    data class Success(val bitmap: Bitmap) : CaptureResult
    data class Failure(val message: String) : CaptureResult
}

object ScreenCapturer {

    private const val MIN_INTERVAL_MS = 600L
    private const val DISPLAY_ID = 0 // Display.DEFAULT_DISPLAY

    @Volatile
    private var lastCaptureAt = 0L

    suspend fun capture(): CaptureResult {
        val service = ScreenCaptureAccessibilityService.instance
            ?: return CaptureResult.Failure("截屏权限还没开启，请先到权限引导里打开「无障碍截屏」")
        val now = System.currentTimeMillis()
        if (now - lastCaptureAt < MIN_INTERVAL_MS) {
            return CaptureResult.Failure("点得太快啦，等一秒再试")
        }
        lastCaptureAt = now
        val result = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Result<Bitmap>> { cont ->
                service.captureToBitmap(DISPLAY_ID) { r ->
                    if (cont.isActive) cont.resume(r)
                }
            }
        }
        val bitmap = result.getOrElse { e ->
            return CaptureResult.Failure("截屏失败：${e.message ?: "系统没有返回画面"}")
        }
        val blank = withContext(Dispatchers.Default) { isLikelyBlank(bitmap) }
        if (blank) {
            runCatching { bitmap.recycle() }
            return CaptureResult.Failure("这个页面可能禁止截屏（画面是黑的）。可以试试浏览器网页版，或改用相册/分享图片。")
        }
        return CaptureResult.Success(bitmap)
    }

    /** 采样判断是否近乎纯黑/纯色：典型 FLAG_SECURE 页面截出来就是这样。 */
    fun isLikelyBlank(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        val stepX = (w / 32).coerceAtLeast(1)
        val stepY = (h / 48).coerceAtLeast(1)
        var minLum = 255
        var maxLum = 0
        var sumLum = 0L
        var count = 0
        var colored = 0
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val c = bitmap.getPixel(x, y)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val lum = (299 * r + 587 * g + 114 * b) / 1000
                if (lum < minLum) minLum = lum
                if (lum > maxLum) maxLum = lum
                sumLum += lum
                count++
                if (maxOf(r, g, b) - minOf(r, g, b) > 18) colored++
                x += stepX
            }
            y += stepY
        }
        if (count == 0) return true
        val avg = sumLum / count
        if (maxLum <= 12 && avg <= 8) return true
        if ((maxLum - minLum) <= 6 && colored == 0 && avg <= 20) return true
        return false
    }
}

package com.xiaoqiu.mangatranslator.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.R
import com.xiaoqiu.mangatranslator.capture.CaptureResult
import com.xiaoqiu.mangatranslator.capture.ScreenCaptureAccessibilityService
import com.xiaoqiu.mangatranslator.capture.ScreenCapturer
import com.xiaoqiu.mangatranslator.capture.ScrollCapture
import com.xiaoqiu.mangatranslator.data.PipelineStage
import com.xiaoqiu.mangatranslator.ui.MainActivity
import com.xiaoqiu.mangatranslator.ui.ResultViewerActivity
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 前台服务：常驻悬浮球 + 接收点击 → 隐藏球 → 截屏 → OCR → 翻译 → 打开结果页。
 * 悬浮球本身不依赖无障碍服务；无障碍只负责截屏，被系统关掉时点击会提示并带用户去重新开启。
 */
class FloatingBallService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ballView: FloatingBallView? = null
    private var pillView: TextView? = null
    private var hidePillJob: Job? = null
    private var processing = false
    private lateinit var windowManager: WindowManager

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(WindowManager::class.java)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForegroundCompat()
        } catch (t: Throwable) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureOverlay()
        BallServiceState.setRunning(true)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        processing = false
        scope.cancel()
        hidePillJob?.cancel()
        ballView?.let { runCatching { windowManager.removeView(it) } }
        pillView?.let { runCatching { windowManager.removeView(it) } }
        ballView = null
        pillView = null
        BallServiceState.setRunning(false)
        super.onDestroy()
    }

    /** 结果页打开时把悬浮球藏起来，关掉结果页再显示。 */
    fun setOverlayVisible(visible: Boolean) {
        if (processing) {
            if (visible) {
                ballView?.visibility = View.VISIBLE
                ballView?.wakeUp()
            }
            return
        }
        ballView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (visible) ballView?.wakeUp()
        if (!visible) pillView?.visibility = View.INVISIBLE
    }

    private fun startForegroundCompat() {
        val notification = buildNotification(NOTIFY_DEFAULT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingBallService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_translate)
            .setContentTitle("译阅喵悬浮球运行中")
            .setContentText(contentText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_stat_translate, "停止悬浮球", stopIntent)
            .build()
    }

    private fun updateNotification(contentText: String) {
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(contentText))
        }
    }

    private fun ensureOverlay() {
        if (ballView != null) return
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        try {
            val ball = FloatingBallView(this)
            val params = FloatingBallView.createParams(this, ball.ballSizePx)
            ball.onTap = { onBallTap() }
            ball.onLongPress = { onBallLongPress() }
            ball.shouldAutoFade = { (applicationContext as MangaTransApp).settings.ballAutoFade }
            ball.attach(windowManager, params)
            ballView = ball

            val pill = TextView(this).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(16), dp(9), dp(16), dp(9))
                background = GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(Color.parseColor("#F21F2937"))
                    setStroke(dp(1), Color.parseColor("#33FFFFFF"))
                }
                visibility = View.INVISIBLE
            }
            val pillLayout = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(96)
            }
            windowManager.addView(pill, pillLayout)
            pillView = pill
        } catch (t: Throwable) {
            ballView?.let { runCatching { windowManager.removeView(it) } }
            pillView?.let { runCatching { windowManager.removeView(it) } }
            ballView = null
            pillView = null
            stopSelf()
        }
    }

    private fun onBallTap() {
        if (processing) return
        processing = true
        scope.launch { runPipeline() }
    }

    private fun onBallLongPress() {
        if (processing) return
        processing = true
        scope.launch { runScrollPipeline() }
    }

    private fun buzz(ms: Long) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            vibrator?.vibrate(
                VibrationEffect.createOneShot(ms.coerceIn(1L, 200L), VibrationEffect.DEFAULT_AMPLITUDE),
            )
        }
    }

    /**
     * 长按悬浮球：自动向下滚动采集长图 → 分块 OCR → 整张翻译 → 结果页。
     * 采集期间不显示任何悬浮窗（避免被截进画面），只通过通知栏文案提示进度。
     */
    private suspend fun runScrollPipeline() {
        val ball = ballView
        val pill = pillView
        val app = applicationContext as MangaTransApp
        var captured: android.graphics.Bitmap? = null
        setBusy(true)
        try {
            if (ScreenCaptureAccessibilityService.instance == null) {
                AppLog.i("Ball", "long-press ignored: accessibility not connected")
                showPill("截屏权限还没开启，带你去开一下～", 4000)
                openMain(MainActivity.NAV_ONBOARDING)
                return
            }
            if (app.settings.apiKey.isBlank()) {
                AppLog.i("Ball", "long-press: api key missing")
                showPill("还没填 DeepSeek API Key，带你去设置～", 4000)
                openMain(MainActivity.NAV_SETTINGS)
                return
            }
            showPill("开始自动向下滚动采集长图…", 0)
            buzz(45L)
            delay(850)
            // 采集期间藏起所有悬浮窗，避免被截进画面
            pill?.visibility = View.INVISIBLE
            ball?.visibility = View.INVISIBLE
            delay(180)
            updateNotification("正在自动向下滚动采集长图…")
            val outcome = ScrollCapture.run(
                onProgress = { page, maxPages ->
                    mainHandler.post { updateNotification("自动滚屏采集长图 第 $page/$maxPages 屏…") }
                },
            )
            val bitmap = outcome.bitmap
            captured = bitmap
            ball?.visibility = View.VISIBLE
            ball?.wakeUp()
            buzz(35L)
            updateNotification(NOTIFY_DEFAULT)
            AppLog.i("Ball", "scroll capture done pages=${outcome.pages} stitched=${outcome.stitched} note=${outcome.note}")
            val toastText = if (outcome.stitched) {
                buildString {
                    append("已采集 ${outcome.pages} 屏")
                    if (outcome.note.isNotBlank()) append("，${outcome.note}")
                    append("，正在识别并翻译…")
                }
            } else {
                outcome.note
            }
            Toast.makeText(this, toastText, Toast.LENGTH_LONG).show()
            showPill(if (outcome.stitched) "正在识别整张长图…" else "正在识别文字…", 0)
            val run = app.pipeline.process(
                bitmap,
                onStage = { stage ->
                    mainHandler.post {
                        if (pill?.visibility == View.VISIBLE) {
                            pill.text = when (stage) {
                                PipelineStage.RECOGNIZING -> if (outcome.stitched) "正在识别整张长图…" else "正在识别文字…"
                                PipelineStage.TRANSLATING -> "正在翻译成中文…"
                            }
                        }
                    }
                },
                onStatus = { text ->
                    mainHandler.post {
                        if (pill?.visibility == View.VISIBLE) pill.text = text
                    }
                },
            )
            AppLog.i("Ball", "scroll pipeline done run=${run.runId} status=${run.record.status} pages=${outcome.pages}")
            hidePill()
            startActivity(ResultViewerActivity.intent(this, run.runId))
        } catch (t: Throwable) {
            AppLog.e("Ball", "scroll pipeline error", t)
            updateNotification(NOTIFY_DEFAULT)
            showPill(
                if (t is OutOfMemoryError) "长图太长了，内存不够…试试系统长截屏/长图" else t.friendlyMessage(),
                5500,
            )
        } finally {
            ball?.visibility = View.VISIBLE
            ball?.wakeUp()
            captured?.let { runCatching { it.recycle() } }
            setBusy(false)
            processing = false
        }
    }

    private suspend fun runPipeline() {
        val ball = ballView
        val pill = pillView
        val app = applicationContext as MangaTransApp
        var captured: android.graphics.Bitmap? = null
        setBusy(true)
        try {
            if (ScreenCaptureAccessibilityService.instance == null) {
                AppLog.i("Ball", "tap ignored: accessibility not connected")
                showPill("截屏权限还没开启，带你去开一下～", 4000)
                openMain(MainActivity.NAV_ONBOARDING)
                return
            }
            if (app.settings.apiKey.isBlank()) {
                AppLog.i("Ball", "tap: api key missing")
                showPill("还没填 DeepSeek API Key，带你去设置～", 4000)
                openMain(MainActivity.NAV_SETTINGS)
                return
            }
            // 先把悬浮球和提示藏起来，避免截进画面
            pill?.visibility = View.INVISIBLE
            ball?.visibility = View.INVISIBLE
            delay(180)
            val captureResult = ScreenCapturer.capture()
            ball?.visibility = View.VISIBLE
            ball?.wakeUp()
            when (captureResult) {
                is CaptureResult.Failure -> {
                    AppLog.e("Ball", "capture failed: ${captureResult.message}")
                    showPill(captureResult.message, 4500)
                    return
                }

                is CaptureResult.Success -> {
                    captured = captureResult.bitmap
                    AppLog.i("Ball", "captured ${captureResult.bitmap.width}x${captureResult.bitmap.height}")
                }
            }
            val bitmap = captured ?: return
            showPill("正在识别文字…", 0)
            val run = app.pipeline.process(
                bitmap,
                onStage = { stage ->
                    mainHandler.post {
                        if (pill?.visibility == View.VISIBLE) {
                            pill.text = when (stage) {
                                PipelineStage.RECOGNIZING -> "正在识别文字…"
                                PipelineStage.TRANSLATING -> "正在翻译成中文…"
                            }
                        }
                    }
                },
                onStatus = { text ->
                    mainHandler.post {
                        if (pill?.visibility == View.VISIBLE) pill.text = text
                    }
                },
            )
            AppLog.i("Ball", "pipeline done run=${run.runId} status=${run.record.status}")
            hidePill()
            startActivity(ResultViewerActivity.intent(this, run.runId))
        } catch (t: Throwable) {
            AppLog.e("Ball", "pipeline error", t)
            showPill(t.friendlyMessage(), 4500)
        } finally {
            ball?.visibility = View.VISIBLE
            ball?.wakeUp()
            captured?.let { runCatching { it.recycle() } }
            setBusy(false)
            processing = false
        }
    }

    private fun setBusy(busy: Boolean) {
        ballView?.isBusy = busy
    }

    private fun showPill(message: String, autoHideMs: Long) {
        val pill = pillView ?: return
        hidePillJob?.cancel()
        pill.text = message
        pill.visibility = View.VISIBLE
        if (autoHideMs > 0) {
            hidePillJob = scope.launch {
                delay(autoHideMs)
                if (!processing) pill.visibility = View.INVISIBLE
            }
        }
    }

    private fun hidePill() {
        hidePillJob?.cancel()
        pillView?.visibility = View.INVISIBLE
    }

    private fun openMain(nav: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_NAV, nav)
        }
        runCatching { startActivity(intent) }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "悬浮球", NotificationManager.IMPORTANCE_LOW).apply {
            description = "译阅喵悬浮球运行状态"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_STOP = "com.xiaoqiu.mangatranslator.action.STOP_BALL"
        private const val NOTIFY_DEFAULT = "点一下翻译当前屏 · 长按自动滚屏翻长图 · 免费分享请勿倒卖"
        private const val CHANNEL_ID = "floating_ball"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        @SuppressLint("StaticFieldLeak")
        var instance: FloatingBallService? = null
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, FloatingBallService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingBallService::class.java))
        }
    }
}

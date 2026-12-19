package com.xiaoqiu.mangatranslator.web

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 整话后台翻译的前台服务：
 * - 只负责让进程在切到别的 App / 锁屏后继续存活 + 更新状态栏里的进度通知，真正干活的是
 *   Application 级单例 [ChapterManager]（队列、取图、OCR、翻译、落盘都在那边）；
 * - 通知带「暂停翻译」按钮；点通知本身会打开阅读页（已有译好的页时）或网页整话页；
 * - 队列全部完成/中断/暂停后自动退出前台并停止，不会常驻耗电。
 */
class ChapterTranslationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collector: Job? = null
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        ChapterNotifier.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = (applicationContext as MangaTransApp).chapterManager
        if (intent?.action == ACTION_PAUSE) {
            AppLog.i("ChapterService", "pause requested from notification")
            manager.pauseAll()
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val tasks = manager.tasks.value
            val active = tasks.firstOrNull { it.status == ChapterTaskStatus.RUNNING }
                ?: tasks.firstOrNull { it.status == ChapterTaskStatus.QUEUED }
            val queued = tasks.count { it.status == ChapterTaskStatus.QUEUED }
            val notification = ChapterNotifier.buildOngoing(this, active, queued)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    ChapterNotifier.ONGOING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(ChapterNotifier.ONGOING_NOTIFICATION_ID, notification)
            }
            foregroundStarted = true
        } catch (t: Throwable) {
            AppLog.e("ChapterService", "startForeground failed: ${t.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (collector?.isActive != true) {
            collector = scope.launch {
                combine(manager.tasks, manager.state) { tasks, state -> tasks to state }.collect { (tasks, state) ->
                    val running = tasks.firstOrNull { it.status == ChapterTaskStatus.RUNNING }
                    val queuedTasks = tasks.count { it.status == ChapterTaskStatus.QUEUED }
                    val active = running != null || queuedTasks > 0
                    if (active) {
                        val shown = running ?: tasks.firstOrNull { it.status == ChapterTaskStatus.QUEUED }
                        runCatching {
                            getSystemService(NotificationManager::class.java)?.notify(
                                ChapterNotifier.ONGOING_NOTIFICATION_ID,
                                ChapterNotifier.buildOngoing(this@ChapterTranslationService, shown, queuedTasks),
                            )
                        }
                    } else if (state !is ChapterJobState.Working) {
                        // 队列已清空（完成/中断/暂停）：收起前台通知并退出服务。
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stopForegroundCompat() {
        if (!foregroundStarted) return
        foregroundStarted = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    override fun onDestroy() {
        collector?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.xiaoqiu.mangatranslator.action.START_CHAPTER_TRANSLATION"
        const val ACTION_PAUSE = "com.xiaoqiu.mangatranslator.action.PAUSE_CHAPTER_TRANSLATION"

        /** 加入后台任务后调用：启动（或复用）前台服务保活。失败也不影响前台使用。 */
        fun start(context: Context) {
            runCatching {
                context.startForegroundService(
                    Intent(context.applicationContext, ChapterTranslationService::class.java).setAction(ACTION_START),
                )
            }.onFailure {
                AppLog.e("ChapterService", "start failed: ${it.message}")
            }
        }
    }
}

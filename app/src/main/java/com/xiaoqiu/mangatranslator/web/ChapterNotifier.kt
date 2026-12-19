package com.xiaoqiu.mangatranslator.web

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.xiaoqiu.mangatranslator.R
import com.xiaoqiu.mangatranslator.ui.ChapterReaderActivity
import com.xiaoqiu.mangatranslator.ui.MainActivity
import com.xiaoqiu.mangatranslator.util.AppLog
import kotlin.math.abs

/**
 * 整话后台翻译的通知：
 * - 进行中通知（低优先级、常驻、带进度条和「暂停」按钮）由 ChapterTranslationService 前台保活时显示；
 * - 完成/中断通知（普通优先级）由 ChapterManager 在每条任务结束时发出，点一下直接回到阅读页。
 */
object ChapterNotifier {

    const val CHANNEL_ONGOING = "chapter_translation_progress"
    const val CHANNEL_DONE = "chapter_translation_done"
    const val ONGOING_NOTIFICATION_ID = 2101
    private const val DONE_ID_BASE = 3100

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val ongoing = NotificationChannel(
            CHANNEL_ONGOING,
            "整话后台翻译",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "边取图边翻译整话漫画的进度（可暂停）"
            setShowBadge(false)
        }
        val done = NotificationChannel(
            CHANNEL_DONE,
            "整话翻译完成提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "一整话翻译完成或中途中断时提醒，点击可回到阅读页"
        }
        manager.createNotificationChannel(ongoing)
        manager.createNotificationChannel(done)
    }

    private fun displayTitle(task: ChapterTask?): String {
        val title = task?.title?.trim().orEmpty()
        if (title.isNotEmpty()) return title.take(24)
        val label = task?.sourceLabel.orEmpty()
        val host = runCatching { java.net.URI(label).host }.getOrNull()
        return (host?.takeIf { it.isNotBlank() } ?: "网页漫画").take(24)
    }

    private fun openAppIntent(context: Context, task: ChapterTask?, notice: String? = null): Intent {
        val chapterId = task?.chapterId
        if (chapterId != null && (task.pageCount > 0 || task.readyPages > 0)) {
            return ChapterReaderActivity.intent(context, chapterId, notice).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        }
        return Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_NAV, MainActivity.NAV_WEB)
        }
    }

    /** 前台服务用的进行中通知：标题+当前步骤+已译页数进度条+暂停按钮。 */
    fun buildOngoing(context: Context, task: ChapterTask?, queuedCount: Int): Notification {
        val title = displayTitle(task)
        val titleText = if (task?.status == ChapterTaskStatus.QUEUED) {
            "译阅喵 · 排队等待翻译"
        } else {
            "译阅喵 · 正在后台翻译《$title》"
        }
        val baseText = task?.message?.takeIf { it.isNotBlank() } ?: "正在准备整话翻译…"
        val progressText = if (task != null && task.pageCount > 0) {
            "已译好 ${task.readyPages}/${task.pageCount} 页"
        } else {
            ""
        }
        val contentText = buildString {
            append(baseText)
            if (progressText.isNotEmpty()) append(" · ").append(progressText)
            if (queuedCount > 0) append(" · 还有 $queuedCount 话排队")
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            2110,
            openAppIntent(context, task),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseIntent = PendingIntent.getService(
            context,
            2111,
            Intent(context, ChapterTranslationService::class.java).setAction(ChapterTranslationService.ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_stat_translate)
            .setContentTitle(titleText)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent)
            .addAction(R.drawable.ic_stat_translate, "暂停翻译", pauseIntent)
        if (task != null && task.status == ChapterTaskStatus.RUNNING && task.pageCount > 0) {
            val percent = ((task.readyPages.toFloat() / task.pageCount.toFloat()) * 100f).toInt().coerceIn(0, 100)
            builder.setProgress(100, percent, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun doneNotificationId(taskId: String): Int = DONE_ID_BASE + abs(taskId.hashCode() % 400)

    /** 每条任务完成/中断时发一条可点击的通知；暂停/主动取消不发。 */
    fun notifyOutcome(context: Context, task: ChapterTask) {
        if (task.status != ChapterTaskStatus.DONE && task.status != ChapterTaskStatus.FAILED) return
        try {
            ensureChannels(context)
            val title = displayTitle(task)
            val (notifTitle, notifText) = if (task.status == ChapterTaskStatus.DONE) {
                val main = if (task.failedPages > 0) {
                    "整话翻译完成（${task.failedPages} 页失败）"
                } else {
                    "整话翻译完成"
                }
                main to "《$title》共 ${task.pageCount} 页，已译好 ${task.readyPages} 页 · 点击阅读"
            } else {
                "整话翻译中断" to "《$title》${task.error ?: "翻译没有成功"}；已有进度会保留，点击查看或补翻"
            }
            val contentIntent = PendingIntent.getActivity(
                context,
                2120 + (abs(task.taskId.hashCode()) % 200),
                openAppIntent(context, task),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_stat_translate)
                .setContentTitle(notifTitle)
                .setContentText(notifText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(notifText))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(contentIntent)
                .build()
            context.getSystemService(NotificationManager::class.java)
                ?.notify(doneNotificationId(task.taskId), notification)
        } catch (t: Throwable) {
            AppLog.e("ChapterNotifier", "notify outcome failed: ${t.message}")
        }
    }
}

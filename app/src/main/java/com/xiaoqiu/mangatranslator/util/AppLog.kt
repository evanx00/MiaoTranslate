package com.xiaoqiu.mangatranslator.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 极简本地诊断日志：只记录运行步骤与错误摘要，不记录截图、API Key 或完整译文。
 * 文件位置：应用私有目录 files/logs/app.log，最多保留约 100 KB。
 * 出问题时可在「设置 → 缓存与隐私 → 复制最近诊断日志」里复制出来发给开发者。
 */
object AppLog {

    private const val FILE_NAME = "app.log"
    private const val MAX_BYTES = 100 * 1024L

    @Volatile
    private var logFile: File? = null

    fun init(context: Context) {
        val dir = File(context.applicationContext.filesDir, "logs")
        runCatching { dir.mkdirs() }
        logFile = File(dir, FILE_NAME)
    }

    fun i(tag: String, message: String) = write("I", tag, message)

    fun e(tag: String, message: String, t: Throwable? = null) = write("E", tag, message, t)

    @Synchronized
    private fun write(level: String, tag: String, message: String, t: Throwable? = null) {
        val file = logFile ?: return
        try {
            val line = "${timestamp()} $level/$tag $message" +
                if (t != null) " | ${t.javaClass.simpleName}: ${t.message.orEmpty().take(300)}" else ""
            if (file.length() > MAX_BYTES) {
                val bytes = file.readBytes()
                file.writeBytes(bytes.copyOfRange(bytes.size / 2, bytes.size))
            }
            file.appendText(line + "\n")
        } catch (_: Throwable) {
            // 日志失败不影响功能
        }
    }

    @Synchronized
    fun tailLines(maxLines: Int = 120): String {
        val file = logFile ?: return ""
        return try {
            if (!file.exists()) "" else file.readLines().takeLast(maxLines).joinToString("\n")
        } catch (_: Throwable) {
            ""
        }
    }

    @Synchronized
    fun clear() {
        runCatching { logFile?.let { if (it.exists()) it.delete() } }
    }

    private fun timestamp(): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
}

package com.xiaoqiu.mangatranslator.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * 截图缓存与翻译结果（JSON）的本地存取；都在应用私有 cacheDir 下，系统可随时回收。
 */
class RunStore(context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
    private val runsDir = File(context.cacheDir, "runs")
    private val framesDir = File(context.cacheDir, "frames")

    fun frameFile(runId: String): File = File(framesDir, "$runId.png")

    fun recordFile(runId: String): File = File(runsDir, "$runId.json")

    fun saveFrame(runId: String, bitmap: Bitmap): String {
        framesDir.mkdirs()
        val file = frameFile(runId)
        FileOutputStream(file).use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IllegalStateException("截图保存失败")
            }
        }
        return file.absolutePath
    }

    fun saveRecord(record: RunRecord) {
        runsDir.mkdirs()
        recordFile(record.runId).writeText(json.encodeToString(RunRecord.serializer(), record), Charsets.UTF_8)
    }

    fun loadRecord(runId: String): RunRecord? = try {
        val file = recordFile(runId)
        if (!file.exists()) null else json.decodeFromString(RunRecord.serializer(), file.readText(Charsets.UTF_8))
    } catch (t: Throwable) {
        null
    }

    fun loadFrameBitmap(runId: String): Bitmap? = try {
        val file = frameFile(runId)
        if (!file.exists()) null else BitmapFactory.decodeFile(file.absolutePath)
    } catch (t: Throwable) {
        null
    }

    fun clear() {
        runsDir.listFiles()?.forEach { runCatching { it.delete() } }
        framesDir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    /** 只保留最近 keep 条记录及其截图，清理孤儿文件。 */
    fun cleanup(keep: Int = 12) {
        try {
            val records = runsDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
            val keepIds = records.take(keep).map { it.nameWithoutExtension }.toSet()
            records.drop(keep).forEach { runCatching { it.delete() } }
            framesDir.listFiles()?.forEach { file ->
                if (file.nameWithoutExtension !in keepIds) runCatching { file.delete() }
            }
        } catch (_: Throwable) {
            // 清理失败不影响主流程
        }
    }
}

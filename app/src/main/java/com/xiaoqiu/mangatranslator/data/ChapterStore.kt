package com.xiaoqiu.mangatranslator.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * 整话模式的本地缓存：
 * cacheDir/chapters/<chapterId>/record.json
 * cacheDir/chapters/<chapterId>/pages/page_001.jpg ...
 *
 * 和单屏翻译一样只落在应用私有缓存里；系统/用户清缓存后需重新翻译。
 */
class ChapterStore(context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
    private val root = File(context.cacheDir, "chapters")

    fun chapterDir(chapterId: String): File = File(root, chapterId)

    fun pagesDir(chapterId: String): File = File(chapterDir(chapterId), "pages")

    fun recordFile(chapterId: String): File = File(chapterDir(chapterId), "record.json")

    fun prepare(chapterId: String) {
        pagesDir(chapterId).mkdirs()
    }

    /** 把规范化后的页面位图存成 JPEG；带透明通道的图先垫白底。 */
    fun savePageJpeg(chapterId: String, fileName: String, bitmap: Bitmap, quality: Int = 92) {
        val dir = pagesDir(chapterId)
        dir.mkdirs()
        val file = File(dir, fileName)
        file.parentFile?.mkdirs()
        var opaque: Bitmap? = null
        try {
            val source = if (bitmap.hasAlpha()) {
                Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also { out ->
                    opaque = out
                    val canvas = Canvas(out)
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                }
            } else {
                bitmap
            }
            FileOutputStream(file).use { out ->
                if (!source.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                    throw IllegalStateException("页面保存失败")
                }
            }
        } finally {
            runCatching { opaque?.recycle() }
        }
    }

    fun saveRecord(record: ChapterRecord) {
        val dir = chapterDir(record.chapterId)
        dir.mkdirs()
        recordFile(record.chapterId).writeText(
            json.encodeToString(ChapterRecord.serializer(), record),
            Charsets.UTF_8,
        )
        // 刷新目录时间，供 LRU 清理判断
        dir.setLastModified(System.currentTimeMillis())
    }

    fun loadRecord(chapterId: String): ChapterRecord? = try {
        val file = recordFile(chapterId)
        if (!file.exists()) null else json.decodeFromString(ChapterRecord.serializer(), file.readText(Charsets.UTF_8))
    } catch (t: Throwable) {
        null
    }

    /** 读取一页的规范化位图（与 OCR 坐标一致）。 */
    fun loadPageBitmap(chapterId: String, page: ChapterPage): Bitmap? = try {
        val file = File(chapterDir(chapterId), page.imageFile)
        if (!file.exists()) null else android.graphics.BitmapFactory.decodeFile(file.absolutePath)
    } catch (t: Throwable) {
        null
    }

    fun delete(chapterId: String) {
        runCatching { chapterDir(chapterId).deleteRecursively() }
    }

    /** 「清空缓存」：删除所有整话图片与记录。 */
    fun clear() {
        runCatching { root.listFiles()?.forEach { it.deleteRecursively() } }
    }

    /** 只保留最近 keep 话（正在处理/阅读的一话永不删除）。 */
    fun cleanup(keep: Int = 4, activeId: String? = null) {
        try {
            if (!root.exists()) return
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: return
            val sorted = dirs.sortedByDescending { it.lastModified() }
            val kept = HashSet<String>()
            activeId?.let { kept.add(it) }
            for (dir in sorted) {
                if (kept.size >= keep) break
                kept.add(dir.name)
            }
            for (dir in dirs) {
                if (dir.name !in kept) runCatching { dir.deleteRecursively() }
            }
        } catch (_: Throwable) {
            // 清理失败不影响主流程
        }
    }
}

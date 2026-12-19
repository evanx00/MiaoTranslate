package com.xiaoqiu.mangatranslator.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.xiaoqiu.mangatranslator.web.ChapterExtractor
import com.xiaoqiu.mangatranslator.web.ChapterResume
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * 整话模式的本地存储：
 * filesDir/chapters/<chapterId>/record.json
 * filesDir/chapters/<chapterId>/pages/page_001.jpg ...
 *
 * 放在应用私有 filesDir（不是系统可随时回收的 cacheDir），这样 200～300 页的长章节
 * 取到一半/译到一半时，暂停、退到后台甚至进程被系统回收后，再用同一链接打开还能接着做。
 * 只能在设置里「清空截图、整话与结果缓存」或卸载 App 时删除。
 */
class ChapterStore internal constructor(private val root: File) {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, "chapters"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }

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

    @Synchronized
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

    @Synchronized
    fun loadRecord(chapterId: String): ChapterRecord? = try {
        val file = recordFile(chapterId)
        if (!file.exists()) null else json.decodeFromString(ChapterRecord.serializer(), file.readText(Charsets.UTF_8))
    } catch (t: Throwable) {
        null
    }

    /**
     * 原子地「读最新记录 → 只改需要改的字段 → 写回」。
     * 整话后台任务、阅读页的「重试本页 / 补译」可能同时更新同一话的不同页：
     * 每次都基于磁盘上的最新记录修改，就不会用旧内存里的整份记录覆盖掉别人刚补好的译文。
     */
    @Synchronized
    fun updateRecord(chapterId: String, transform: (ChapterRecord) -> ChapterRecord): ChapterRecord? {
        val current = loadRecord(chapterId) ?: return null
        val updated = transform(current)
        if (updated != current) saveRecord(updated)
        return updated
    }

    /** 列出本地保存的所有整话记录（按创建时间从新到旧）。 */
    fun listRecords(): List<ChapterRecord> {
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir -> loadRecord(dir.name) }.sortedByDescending { it.createdAt }
    }

    /**
     * 按章节网页链接找回之前的整话记录（包括未完成的进度），
     * 匹配最终地址和用户最初贴入的地址，忽略末尾斜杠、域名大小写、#片段等差异。
     */
    fun findRecordByUrl(vararg urls: String?): ChapterRecord? {
        val targets = urls.filterNotNull().map { ChapterExtractor.canonicalUrl(it) }.toSet()
        if (targets.isEmpty()) return null
        return listRecords().firstOrNull { rec ->
            listOfNotNull(rec.sourceUrl, rec.requestedUrl).any { ChapterExtractor.canonicalUrl(it) in targets }
        }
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

    /**
     * 清理策略：
     * - 未完成的章节（有 pending / failed / translation_failed 页）全部保留，方便下次同一链接续翻；
     * - 已完成的章节只保留最近 keep 话；
     * - 没有有效记录的孤儿目录删除（正在处理的 activeId 除外）。
     */
    fun cleanup(keep: Int = 4, activeId: String? = null) {
        try {
            if (!root.exists()) return
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: return
            val records = dirs.mapNotNull { dir -> loadRecord(dir.name)?.let { dir to it } }
            val validIds = records.map { it.first.name }.toSet()
            val protectedIds = HashSet<String>()
            activeId?.let { protectedIds.add(it) }
            for ((dir, rec) in records) {
                if (rec.pages.isEmpty() || !isComplete(rec)) protectedIds.add(dir.name)
            }
            var keptCompleted = 0
            for ((dir, rec) in records.sortedByDescending { it.first.lastModified() }) {
                if (dir.name in protectedIds) continue
                if (isComplete(rec) && keptCompleted < keep) {
                    keptCompleted++
                    protectedIds.add(dir.name)
                } else {
                    runCatching { dir.deleteRecursively() }
                }
            }
            for (dir in dirs) {
                if (dir.name !in validIds && dir.name != activeId) {
                    runCatching { dir.deleteRecursively() }
                }
            }
        } catch (_: Throwable) {
            // 清理失败不影响主流程
        }
    }

    companion object {
        /** 所有页都译好（或确认无字）才算完成；有失败页的章节保留，等待重试/续翻。 */
        fun isComplete(record: ChapterRecord): Boolean = ChapterResume.isComplete(record.pages)
    }
}

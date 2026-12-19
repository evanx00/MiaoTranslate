package com.xiaoqiu.mangatranslator.export

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import com.xiaoqiu.mangatranslator.data.ChapterPage
import com.xiaoqiu.mangatranslator.data.ChapterRecord
import com.xiaoqiu.mangatranslator.data.ChapterStore
import com.xiaoqiu.mangatranslator.data.OverlayStyle
import com.xiaoqiu.mangatranslator.data.SettingsStore
import com.xiaoqiu.mangatranslator.render.OverlayBitmapRenderer
import com.xiaoqiu.mangatranslator.render.OverlayLayoutEngine
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.UserFacingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class ExportKind { IMAGES, ZIP }

data class ChapterExportResult(
    val kind: ExportKind,
    /** 实际导出的页数（只包含已译好的页） */
    val pageCount: Int,
    /** 给用户看的位置：Pictures/译阅喵/<标题>/ 或 Download/译阅喵/<文件名>.zip */
    val location: String,
    val fileName: String = "",
)

/**
 * 翻译后下载：把「原页图 + 译文覆盖层」离线合成为全分辨率 JPG，通过 MediaStore 保存：
 * - [exportImages]：逐页保存到相册目录 Pictures/译阅喵/<标题>/（无需存储权限，Android 10+）；
 * - [exportZip]：打包成一个 ZIP 保存到 Download/译阅喵/<标题>_译文.zip。
 * 只导出已经译好的页（OK / 确认无字），未完成或失败的页不会用原文充数；中途失败或取消会清理本次写入的不完整文件。
 */
class ChapterExporter(
    context: Context,
    private val store: ChapterStore,
    private val settings: SettingsStore,
) {
    private val appContext: Context = context.applicationContext

    suspend fun exportImages(
        chapterId: String,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ChapterExportResult = withContext(Dispatchers.IO) {
        val (record, ready) = loadReady(chapterId)
        val title = record.title.trim().ifBlank { "漫画" }
        val style = settings.overlayStyle
        val resolver = appContext.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relativePath = ExportNaming.imageRelativePath(title)
        val existingNames = queryExistingNames(resolver, collection, relativePath)
        val created = ArrayList<Uri>()
        onProgress(0, ready.size)
        try {
            for ((position, page) in ready.withIndex()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val displayName = ExportNaming.imageDisplayName(page.index, existingNames)
                existingNames.add(displayName)
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values)
                    ?: throw UserFacingException("无法在相册里创建文件，请检查手机存储空间")
                created.add(uri)
                composePageJpeg(chapterId, page, style, quality = 92) { jpeg ->
                    resolver.openOutputStream(uri)?.use { out -> out.write(jpeg) }
                        ?: throw UserFacingException("无法写入相册文件，请检查手机存储空间")
                }
                val doneValues = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, doneValues, null, null)
                onProgress(position + 1, ready.size)
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
        } catch (t: Throwable) {
            // 失败/取消：清掉本次已插入的相册条目，不留下半套图片或一直处于 pending 的文件
            created.forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
            throw exportFailure(t)
        }
        AppLog.i("Exporter", "images ok chapter=$chapterId pages=${ready.size} dir=$relativePath")
        ChapterExportResult(
            kind = ExportKind.IMAGES,
            pageCount = ready.size,
            location = relativePath.trimEnd('/') + "/",
            fileName = "",
        )
    }

    suspend fun exportZip(
        chapterId: String,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ChapterExportResult = withContext(Dispatchers.IO) {
        val (record, ready) = loadReady(chapterId)
        val title = record.title.trim().ifBlank { "漫画" }
        val style = settings.overlayStyle
        val resolver = appContext.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relativePath = ExportNaming.zipRelativePath()
        val existingNames = queryExistingNames(resolver, collection, relativePath)
        val zipName = ExportNaming.zipDisplayName(title, existingNames)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, zipName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw UserFacingException("无法在 Download 里创建压缩包，请检查手机存储空间")
        onProgress(0, ready.size)
        try {
            resolver.openOutputStream(uri)?.use { raw ->
                val buffered = BufferedOutputStream(raw)
                ZipOutputStream(buffered).use { zos ->
                    val folder = ExportNaming.safeTitle(title)
                    // 先放一份说明，解压后一眼能看出是哪一话、多少页、来源链接
                    val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                        .apply { timeZone = TimeZone.getDefault() }
                        .format(Date())
                    val readme = ExportNaming.zipReadme(title, record.sourceUrl, ready.size, stamp)
                    zos.putNextEntry(ZipEntry("$folder/${ExportNaming.ZIP_README_NAME}"))
                    zos.write(readme.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    for ((position, page) in ready.withIndex()) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val jpeg = renderPageJpegBytes(chapterId, page, style, quality = 92)
                        val entry = ZipEntry(ExportNaming.zipEntryName(title, ExportNaming.pageFileBase(page.index) + ".jpg")).apply {
                            method = ZipEntry.STORED
                            size = jpeg.size.toLong()
                            compressedSize = jpeg.size.toLong()
                            crc = CRC32().apply { update(jpeg) }.value
                        }
                        zos.putNextEntry(entry)
                        zos.write(jpeg)
                        zos.closeEntry()
                        onProgress(position + 1, ready.size)
                    }
                }
            } ?: throw UserFacingException("无法写入 Download 文件，请检查手机存储空间")
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val doneValues = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, doneValues, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw exportFailure(t)
        }
        AppLog.i("Exporter", "zip ok chapter=$chapterId pages=${ready.size} name=$zipName")
        ChapterExportResult(
            kind = ExportKind.ZIP,
            pageCount = ready.size,
            location = "$relativePath$zipName",
            fileName = zipName,
        )
    }

    private fun loadReady(chapterId: String): Pair<ChapterRecord, List<ChapterPage>> {
        val record = store.loadRecord(chapterId)
            ?: throw UserFacingException("这一话的记录已经失效（缓存被清理了），无法下载")
        val ready = ExportNaming.readyForExport(record.pages)
        if (ready.isEmpty()) {
            throw UserFacingException("还没有译好的页可以下载，等翻译完成后再试～")
        }
        return record to ready
    }

    /** 把写文件时的 IO/内存错误换成用户看得懂的提示，避免被误报成「网络请求失败」。 */
    private fun exportFailure(t: Throwable): Throwable = when (t) {
        is kotlinx.coroutines.CancellationException -> t
        is UserFacingException -> t
        is OutOfMemoryError -> UserFacingException("这一页图片太大，手机内存不够，暂时无法导出", t)
        is java.io.IOException -> UserFacingException("保存失败：写入文件时出错，请检查手机存储空间是否充足", t)
        else -> UserFacingException("保存失败：${t.message ?: "未知错误"}", t)
    }

    private fun queryExistingNames(resolver: ContentResolver, collection: Uri, relativePath: String): MutableSet<String> {
        val names = HashSet<String>()
        runCatching {
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(relativePath),
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (column >= 0) {
                    while (cursor.moveToNext()) {
                        cursor.getString(column)?.let { names.add(it) }
                    }
                }
            }
        }
        return names
    }

    private fun composePageJpeg(
        chapterId: String,
        page: ChapterPage,
        style: OverlayStyle,
        quality: Int,
        onJpeg: (ByteArray) -> Unit,
    ) {
        val bytes = renderPageJpegBytes(chapterId, page, style, quality)
        onJpeg(bytes)
    }

    /** 解码原页 → 计算译文排版（与原阅读页同一套引擎）→ 画到全分辨率位图 → 压缩为 JPG。 */
    private fun renderPageJpegBytes(
        chapterId: String,
        page: ChapterPage,
        style: OverlayStyle,
        quality: Int,
    ): ByteArray {
        val source = store.loadPageBitmap(chapterId, page)
            ?: throw UserFacingException("第 ${page.index} 页的图片缓存丢失了，无法导出")
        var composed: Bitmap? = null
        try {
            val items = OverlayLayoutEngine.compute(source, page.blocks, style)
            val rendered = OverlayBitmapRenderer.renderTranslated(source, items)
            composed = rendered
            val buffer = ByteArrayOutputStream()
            if (!rendered.compress(Bitmap.CompressFormat.JPEG, quality, buffer)) {
                throw UserFacingException("第 ${page.index} 页图片压缩失败，请重试")
            }
            return buffer.toByteArray()
        } finally {
            runCatching { composed?.recycle() }
            runCatching { source.recycle() }
        }
    }
}

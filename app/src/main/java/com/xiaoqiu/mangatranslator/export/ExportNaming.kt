package com.xiaoqiu.mangatranslator.export

import com.xiaoqiu.mangatranslator.data.ChapterPage
import com.xiaoqiu.mangatranslator.web.ChapterResume
import java.util.Locale

/** 下载导出的纯逻辑（文件名/目录/只导出哪些页），方便 JVM 单测。 */
object ExportNaming {

    const val IMAGES_FOLDER_ROOT = "Pictures/译阅喵"
    const val DOWNLOAD_FOLDER_ROOT = "Download/译阅喵"
    const val ZIP_README_NAME = "说明.txt"

    /** 只导出已经译好的页（OK 或确认无字 NO_TEXT）；未完成/失败的页不用原文充数。 */
    fun readyForExport(pages: List<ChapterPage>): List<ChapterPage> =
        pages.filter { ChapterResume.isDone(it) }.sortedBy { it.index }

    /** 把章节标题变成适合做文件夹/压缩包名字的文本：去掉路径分隔符等非法字符并限长。 */
    fun safeTitle(raw: String, fallback: String = "漫画"): String {
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .take(48)
            .trim()
            .trim('.')
            .trim()
        return cleaned.ifBlank { fallback }
    }

    /** 相册/图片导出的相对目录（MediaStore RELATIVE_PATH，以 / 结尾）。 */
    fun imageRelativePath(title: String): String = "$IMAGES_FOLDER_ROOT/${safeTitle(title)}/"

    /** ZIP 导出的相对目录（MediaStore Downloads）。 */
    fun zipRelativePath(): String = "$DOWNLOAD_FOLDER_ROOT/"

    fun pageFileBase(index: Int): String = String.format(Locale.US, "page_%03d", index)

    fun uniqueFileName(base: String, ext: String, existing: Set<String>): String {
        val suffix = ext.trimStart('.')
        val first = if (suffix.isEmpty()) base else "$base.$suffix"
        if (first !in existing) return first
        var n = 2
        while (true) {
            val candidate = if (suffix.isEmpty()) "${base}_$n" else "${base}_$n.$suffix"
            if (candidate !in existing) return candidate
            n++
        }
    }

    /** 相册里每页的文件名：page_001.jpg；同一话重复下载时自动用 page_001_2.jpg，不覆盖旧文件也不产生重名。 */
    fun imageDisplayName(index: Int, existing: Set<String>): String =
        uniqueFileName(pageFileBase(index), "jpg", existing)

    fun zipDisplayName(title: String, existing: Set<String> = emptySet()): String =
        uniqueFileName("${safeTitle(title)}_译文", "zip", existing)

    /** ZIP 里统一放在「标题/文件名」目录下，解压后就是一章整齐的图片。 */
    fun zipEntryName(title: String, fileName: String): String = "${safeTitle(title)}/$fileName"

    fun zipReadme(title: String, sourceUrl: String, pageCount: Int, exportedAt: String): String = buildString {
        appendLine("译阅喵（MiaoTranslate）译文导出")
        appendLine("章节：${title.trim().ifBlank { "未命名" }}")
        if (sourceUrl.isNotBlank()) appendLine("来源：$sourceUrl")
        appendLine("页数：$pageCount 页（仅包含已翻译完成的页）")
        appendLine("导出时间：$exportedAt")
        appendLine()
        appendLine("图片已合成为译文版本，按页码顺序阅读即可。仅供个人阅读学习，请支持正版。")
    }
}

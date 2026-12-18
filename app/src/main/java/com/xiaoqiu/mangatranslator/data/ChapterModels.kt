package com.xiaoqiu.mangatranslator.data

import kotlinx.serialization.Serializable

/** 整话模式里单页的处理状态（与单屏 RunRecord 的状态常量保持兼容）。 */
const val PAGE_STATUS_PENDING = "pending"
const val PAGE_STATUS_FAILED = "failed"

/**
 * 整话模式（网页版）的一页漫画。
 * 图片坐标都相对于保存下来的规范化后的 page_XXX.jpg（不是网页原图尺寸）。
 */
@Serializable
data class ChapterPage(
    /** 从 1 开始的页序号（给用户看的「第 x 页」）。 */
    val index: Int,
    /** 相对章节目录的图片文件名，例如 pages/page_001.jpg。 */
    val imageFile: String,
    val width: Int,
    val height: Int,
    /** pending / ok / no_text / translation_failed / failed */
    val status: String = PAGE_STATUS_PENDING,
    val blocks: List<RunBlock> = emptyList(),
    val error: String? = null,
    /** 这张页图在章节网页里的原始地址，用于同一链接续翻时跳过已经取好的图片。 */
    val imageUrl: String? = null,
)

/**
 * 一话漫画的翻译记录。图片与记录都放在 cacheDir/chapters/<chapterId>/ 下。
 */
@Serializable
data class ChapterRecord(
    val chapterId: String,
    val createdAt: Long,
    val title: String,
    val sourceUrl: String,
    val sourceLanguage: String,
    val pages: List<ChapterPage> = emptyList(),
    /** 用户最初贴入的链接（网页可能跳转，和最终 sourceUrl 一起用于匹配续翻进度）。 */
    val requestedUrl: String? = null,
)

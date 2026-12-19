package com.xiaoqiu.mangatranslator.web

/** 后台翻译队列里的任务状态。 */
enum class ChapterTaskStatus { QUEUED, RUNNING, DONE, FAILED }

/**
 * 一条整话后台任务（贴在网页链接后的取图+识别+翻译，或本地章节的「补翻未完成页」）。
 * 同一时间只处理一条（按加入顺序排队），保证手机内存、OCR 与 DeepSeek 请求都稳定；
 * 排队中的任务可以在列表里暂停/移除，正在跑的任务暂停后进度会保留。
 */
data class ChapterTask(
    val taskId: String,
    val chapterId: String? = null,
    val title: String = "",
    /** 用户贴入/提取到的章节网页地址，标题还没解析出来时用它显示。 */
    val sourceLabel: String = "",
    val status: ChapterTaskStatus = ChapterTaskStatus.QUEUED,
    val message: String = "排队等待中…",
    /** 当前阶段内部进度（例如正在处理第几张候选图/第几页） */
    val current: Int = 0,
    val total: Int = 0,
    /** 已译好的页数（状态 ok 或确认无字 no_text） */
    val readyPages: Int = 0,
    /** 目前已取到的页数（边取图边翻译时会逐渐增加） */
    val pageCount: Int = 0,
    val failedPages: Int = 0,
    val notice: String? = null,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * 「边译边看」打开阅读页的请求：由 ChapterManager 在某一话第一次有译好的页时发出一次，
 * 网页整话页消费后清空；用户从阅读页返回后不会又被强行弹回阅读页。
 */
data class ChapterReaderRequest(
    val taskId: String,
    val chapterId: String,
    val title: String = "",
    val notice: String? = null,
)

package com.xiaoqiu.mangatranslator.web

import com.xiaoqiu.mangatranslator.data.ChapterPage
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_FAILED
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_PENDING
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_OK
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_TRANSLATION_FAILED
import java.net.URI

/**
 * 整话续翻/断点续做的纯逻辑（方便单测）：
 * - 哪些页算完成、哪些页还要 OCR、哪些页只差翻译；
 * - 同一条链接再次开始时如何认出一张页图（忽略会变的签名查询参数）。
 */
object ChapterResume {

    private val VOLATILE_QUERY_KEYS = setOf(
        "token", "access_token", "expires", "expire", "expires_at", "expiresat", "signature", "sig", "sign",
        "policy", "key-pair-id", "x-amz-signature", "x-amz-credential", "x-amz-date",
        "x-amz-expires", "x-amz-signedheaders", "x-amz-security-token", "auth_key",
        "wssecret", "wstime", "hdnea",
    )

    fun isDone(page: ChapterPage): Boolean =
        page.status == RUN_STATUS_OK || page.status == RUN_STATUS_NO_TEXT

    fun isFailed(page: ChapterPage): Boolean =
        page.status == RUN_STATUS_TRANSLATION_FAILED || page.status == PAGE_STATUS_FAILED

    /** 已完成（全 OK 或确认无字）才算整话完成；有失败页的算未完成，保留等待续做。 */
    fun isComplete(pages: List<ChapterPage>): Boolean =
        pages.isNotEmpty() && pages.all { isDone(it) }

    /** 已完成、已确认无字的页不需要 OCR；已有原文块但只是翻译没完成的页也不需要重新 OCR。 */
    fun needsOcr(page: ChapterPage): Boolean {
        if (isDone(page)) return false
        if (page.blocks.isNotEmpty() && (
                page.status == PAGE_STATUS_PENDING || page.status == RUN_STATUS_TRANSLATION_FAILED
                )
        ) return false
        return true
    }

    /** 有原文块、且状态是待翻译或上次翻译失败的页才送去翻译；已译好的页不重发。 */
    fun needsTranslation(page: ChapterPage): Boolean =
        page.blocks.isNotEmpty() && (
            page.status == PAGE_STATUS_PENDING || page.status == RUN_STATUS_TRANSLATION_FAILED
            )

    /**
     * 判断续翻时两张候选图是不是同一张：
     * 只看域名 + 路径 + 稳定的查询参数：去掉 token/expires/signature 等会变的签名参数与片段；
     * 保留 id/page/img 等可能用来区分不同页的参数，避免把 001.jpg?token=old 与 002.jpg?token=new 搞混，
     * 也避免把 view.php?id=1 与 view.php?id=2 当成同一张。
     */
    fun imageKey(url: String): String = try {
        val uri = URI(url)
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.rawPath.orEmpty()
        when {
            path.isEmpty() -> url.substringBefore('#').substringBefore('?')
            else -> "$host$path${stableQuery(uri.rawQuery)}"
        }
    } catch (t: Throwable) {
        url.substringBefore('#').substringBefore('?')
    }

    private fun stableQuery(rawQuery: String?): String {
        if (rawQuery.isNullOrEmpty()) return ""
        val kept = rawQuery.split("&").filter { param ->
            param.isNotEmpty() && param.substringBefore('=').lowercase() !in VOLATILE_QUERY_KEYS
        }
        return if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
    }
}

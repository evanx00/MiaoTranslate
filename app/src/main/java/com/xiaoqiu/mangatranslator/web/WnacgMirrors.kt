package com.xiaoqiu.mangatranslator.web

import java.net.URI

/**
 * 绅士漫画 / 紳士漫畫（wnacg）的官方线路与镜像。
 *
 * 主域名 www.wnacg.com 在部分移动网络/代理规则下会连接超时；其官方发布页
 * （wnacglink.com，2026-11-16 版）列出了当前可用线路。镜像站点路径、HTML 结构一致，
 * 因此连接失败时可以保留原章节路径、只替换域名来重试。
 *
 * 纯 JVM 逻辑，方便单元测试。
 */
object WnacgMirrors {

    /** 为避免在无法直连的网络里一直等主域名，按官方发布页列出的顺序排列镜像。 */
    val MIRROR_HOSTS: List<String> = listOf(
        "www.cloudwn.shop",
        "www.wnacg.buzz",
        "www.wnacg.site",
        "www.wnacgfan.shop",
        "www.wnacghub.shop",
        "www.wnadult.shop",
        "www.wnmanga.shop",
        "www.wnacg.ru",
    )

    private val MIRROR_HOST_SET: Set<String> = MIRROR_HOSTS.toSet()

    fun hostOf(rawUrl: String): String? = try {
        URI(rawUrl.trim()).host?.lowercase()
    } catch (t: Throwable) {
        null
    }

    fun isWnacgHost(host: String?): Boolean {
        val h = host?.lowercase()?.trim()?.trimEnd('.') ?: return false
        if (h == "wnacg.com" || h.endsWith(".wnacg.com")) return true
        return h in MIRROR_HOST_SET
    }

    fun isWnacgUrl(rawUrl: String): Boolean = isWnacgHost(hostOf(rawUrl))

    /**
     * 返回保留原路径/查询参数的一组候选地址：第一个始终是原始地址，其后是其他官方镜像。
     * 非 wnacg 域名只返回原始地址，绝不改写到别的站点。
     */
    fun candidatesFor(rawUrl: String): List<String> {
        val url = rawUrl.trim()
        if (url.isEmpty()) return listOf(url)
        val uri = try {
            URI(url)
        } catch (t: Throwable) {
            return listOf(url)
        }
        val host = uri.host?.lowercase() ?: return listOf(url)
        if (!isWnacgHost(host)) return listOf(url)
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val query = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""
        val hosts = ArrayList<String>(1 + MIRROR_HOSTS.size)
        hosts.add(host)
        for (m in MIRROR_HOSTS) if (m != host && m !in hosts) hosts.add(m)
        return hosts.map { "https://$it$path$query" }.distinct()
    }
}

package com.xiaoqiu.mangatranslator.web

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URL

data class ExtractedChapter(
    val title: String?,
    val images: List<String>,
)

/**
 * 从漫画章节网页的 HTML 里提取「这一话的图片」。
 * 纯 JVM 逻辑（Jsoup 解析），方便做单元测试；不负责网络请求。
 */
object ChapterExtractor {

    private val IMAGE_EXT_RE = Regex("""(?i)\.(?:jpe?g|png|webp|bmp|avif)(?:[?#].*)?$""")
    private val NON_IMAGE_EXT_RE = Regex("""(?i)\.(?:svg|ico|gif|js|css)(?:[?#].*)?$""")
    private val NON_CONTENT_RE = Regex(
        """(?i)(?:^|[/_.\-])(?:logo|favicon|avatar|icon|sprite|sprites|emoji|emoticon|qrcode|qr-code|loading|loader|placeholder|spacer|blank|pixel|transparent|advert|ads?|banner|doubleclick|googlesyndication|analytics)(?:[/_.\-]|$)""",
    )
    private val PLACEHOLDER_RE = Regex(
        """(?i)(?:^|[_.\-/])(?:placeholder|loading|loader|blank|spacer|pixel|transparent|lazy)(?:[_.\-/]|$)|about:blank|^data:|^javascript:""",
    )
    private val HTTP_URL_RE = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val BARE_URL_RE = Regex(
        """(?:www\.)?[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+(?::\d+)?(?:/[^\s<>"']*)?""",
    )
    private val QUOTED_RE = Regex("""(["'])(.*?)\1""")
    private val READER_ITEM_URL_RE = Regex("""photos-item-aid-\d+\.html""", RegexOption.IGNORE_CASE)
    private val SLIDE_AID_RE = Regex("""photos-slide-aid-(\d+)\.html""", RegexOption.IGNORE_CASE)

    // 懒加载图片真实地址所在的属性（找不到再退回 srcset / src）
    private val LAZY_ATTRS = listOf(
        "data-original",
        "data-src",
        "data-lazy-src",
        "data-lazy",
        "data-echo",
        "data-url",
        "data-actualsrc",
        "data-original-src",
        "data-original-url",
        "data-original-image",
        "data-lazy-img",
        "data-image",
        "data-img",
        "data-pagespeed-lazy-src",
        "data-echo-src",
    )

    /** 解析网页标题和图片候选列表（按 DOM 出现顺序去重）。 */
    fun extract(html: String, pageUrl: String): ExtractedChapter {
        val doc = try {
            Jsoup.parse(html, pageUrl)
        } catch (t: Throwable) {
            return ExtractedChapter(null, emptyList())
        }
        val title = doc.title().trim().take(120).ifEmpty { null }
        val out = LinkedHashSet<String>()

        // 1) 页面里的 <img>（兼容懒加载属性、<picture>、外层大图链接、srcset）
        for (img in doc.select("img")) {
            val raw = pickImageUrl(img) ?: continue
            addCandidate(out, raw, pageUrl)
        }

        // 2) 很多阅读器把整话图片放在 <script> 的 JSON/JS 数组里，页面里没有现成 <img>。
        //    只有 DOM 里几乎没找到图时才启用，避免把脚本里无关的图标/封面混进来。
        if (out.size < 3) {
            for (raw in extractScriptUrls(doc)) {
                addCandidate(out, raw, pageUrl)
            }
        }
        return ExtractedChapter(title, out.toList())
    }

    /**
     * 新版绅士漫画（wnacg / MeiuPic 2.x）的阅读页 `photos-slide-aid-xxx.html` 本身没有
     * 漫画 <img>：页面脚本会把图片列表地址指向同域的 `photos-item-aid-xxx.html`
     * （返回 mReader.initData({"page_url":[...]})）。识别出来交给网络层再取一次，
     * 这类 JS 阅读页才能走“贴链接后台取图”。
     *
     * 不是这种阅读页时返回 null，不改变其他网站的解析。
     */
    fun readerDataUrl(html: String, pageUrl: String): String? {
        if (html.isBlank() && pageUrl.isBlank()) return null
        val looksLikeReader = html.contains("mReader") || pageUrl.contains("photos-slide-aid-", ignoreCase = true)
        if (!looksLikeReader) return null
        val direct = READER_ITEM_URL_RE.find(html)?.value
        if (direct != null) {
            val withLeadingSlash = if (direct.startsWith("/")) direct else "/$direct"
            return normalizeUrl(withLeadingSlash, pageUrl)
        }
        val aid = SLIDE_AID_RE.find(pageUrl)?.groupValues?.getOrNull(1)
            ?: SLIDE_AID_RE.find(html)?.groupValues?.getOrNull(1)
            ?: return null
        return normalizeUrl("/photos-item-aid-$aid.html", pageUrl)
    }

    /**
     * 解析 `photos-item-aid-xxx.html` 返回的纯 JavaScript 文本
     * （`mReader.initData({"page_url":[...]})`，末尾带逗号，不是严格 JSON）。
     * 这类响应没有 <script> 外壳，不能按 HTML DOM 的 script 节点来取。
     */
    fun extractReaderDataImages(rawJs: String, pageUrl: String): List<String> {
        if (rawJs.isBlank()) return emptyList()
        val text = rawJs.replace("\\/", "/")
            .replace("\\u002F", "/", ignoreCase = true)
            .replace("\\u0026", "&", ignoreCase = true)
        val out = LinkedHashSet<String>()
        for (match in QUOTED_RE.findAll(text)) {
            val value = match.groupValues[2].trim()
            if (value.length < 8 || value.length > 2048) continue
            if (!value.contains("/")) continue
            if (!IMAGE_EXT_RE.containsMatchIn(value)) continue
            if (isPlaceholderUrl(value)) continue
            addCandidate(out, value, pageUrl)
        }
        return out.toList()
    }

    /** 将网页里的相对地址解析为绝对 http(s) 地址；data:/blob:/javascript: 返回 null。 */
    fun normalizeUrl(raw: String, baseUrl: String): String? {
        val cleaned = Parser.unescapeEntities(raw.trim(), false)
            .trim('"', '\'', ' ')
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()
        if (lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:") ||
            lower.startsWith("about:") || lower.startsWith("#")
        ) return null
        val resolved = when {
            lower.startsWith("http://") || lower.startsWith("https://") -> cleaned
            cleaned.startsWith("//") -> {
                val scheme = baseUrl.substringBefore("://", "https").ifBlank { "https" }
                "$scheme:$cleaned"
            }
            else -> try {
                URI(baseUrl.replace(" ", "%20")).resolve(cleaned.replace(" ", "%20")).toString()
            } catch (t: Throwable) {
                return null
            }
        }
        val lowerResolved = resolved.lowercase()
        if (!lowerResolved.startsWith("http://") && !lowerResolved.startsWith("https://")) return null
        return resolved
    }

    /** 从用户输入/分享文本里取出第一个网页链接并规范化；不是网页地址返回 null。 */
    fun normalizeUserInput(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val hasHttp = HTTP_URL_RE.containsMatchIn(trimmed)
        if (!hasHttp && trimmed.contains("://")) return null
        val raw = HTTP_URL_RE.find(trimmed)?.value
            ?: BARE_URL_RE.find(trimmed)?.value?.let { "https://$it" }
            ?: return null
        val cleaned = raw.trimEnd { it in ".,;:!?)]}>\"'，。；：！？）】》」』、…" }
        return try {
            val url = URL(cleaned)
            val scheme = url.protocol.lowercase()
            if ((scheme != "http" && scheme != "https") || url.host.isNullOrBlank()) null else cleaned
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * 用于续翻匹配的链接规范化：协议/域名小写、去默认端口、去 # 片段、去末尾斜杠；
     * 保留路径和查询参数（有些章节靠 query 区分）。
     */
    fun canonicalUrl(raw: String): String {
        val trimmed = raw.trim()
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return trimmed
            val host = uri.host?.lowercase() ?: return trimmed
            val defaultPort = (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)
            val port = if (uri.port > 0 && !defaultPort) ":${uri.port}" else ""
            val path = (uri.rawPath ?: "").ifBlank { "/" }.trimEnd('/').ifBlank { "/" }
            val query = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""
            "$scheme://$host$port$path$query"
        } catch (t: Throwable) {
            trimmed
        }
    }

    /** 大致判断下载下来的图片是否像一页漫画，过滤网站图标、头像、横幅广告等。 */
    fun isLikelyMangaPage(width: Int, height: Int): Boolean {
        if (width < 260 || height < 260) return false
        val ratio = width.toDouble() / height.toDouble()
        // 宽高比超过 5.5:1 的极扁横幅一般是广告/装饰；宽度极小、高度极大的也不是正常页。
        if (ratio > 5.5 || ratio < 1.0 / 25.0) return false
        return true
    }

    /** 从 srcset 里挑一个分辨率最高的地址（支持 w 宽度描述符和 x 像素密度描述符）。 */
    fun pickLargestFromSrcset(srcset: String): String? {
        if (srcset.isBlank()) return null
        var best: String? = null
        var bestScore = -1f
        for (part in srcset.split(",")) {
            val p = part.trim()
            if (p.isEmpty() || p.startsWith("data:", ignoreCase = true)) continue
            val pieces = p.split(Regex("""\s+"""))
            val url = pieces.firstOrNull()?.trim().orEmpty()
            if (url.isEmpty()) continue
            val descriptor = pieces.drop(1).firstOrNull()?.lowercase().orEmpty()
            val score = when {
                descriptor.endsWith("w") -> descriptor.dropLast(1).toFloatOrNull() ?: 0f
                descriptor.endsWith("x") -> (descriptor.dropLast(1).toFloatOrNull() ?: 1f) * 1000f
                else -> 0f
            }
            if (score >= bestScore) {
                bestScore = score
                best = url
            }
        }
        return best
    }

    private fun pickImageUrl(img: Element): String? {
        // 缩略图被 <a href="大图.jpg"> 包着时优先用大图链接
        val anchor = img.closest("a[href]")
        if (anchor != null) {
            val href = anchor.attr("href").trim()
            if (href.isNotEmpty() && !isPlaceholderUrl(href) && IMAGE_EXT_RE.containsMatchIn(href)) {
                return href
            }
        }
        // <picture><source srcset=...> 优先
        val parent = img.parent()
        if (parent != null && parent.tagName().equals("picture", ignoreCase = true)) {
            for (source in parent.select("source")) {
                val raw = source.attr("srcset").ifBlank { source.attr("data-srcset") }
                val best = pickLargestFromSrcset(raw)
                if (best != null && !isPlaceholderUrl(best)) return best
            }
        }
        for (attr in LAZY_ATTRS) {
            val v = img.attr(attr).trim()
            if (v.isNotEmpty() && !isPlaceholderUrl(v)) return v
        }
        val srcset = img.attr("data-srcset").ifBlank { img.attr("srcset") }
        if (srcset.isNotBlank()) {
            for (part in srcset.split(",")) {
                val url = part.trim().split(Regex("""\s+""")).firstOrNull().orEmpty()
                if (url.isNotEmpty() && !isPlaceholderUrl(url)) {
                    val best = pickLargestFromSrcset(srcset)
                    if (best != null && !isPlaceholderUrl(best)) return best
                }
            }
        }
        val src = img.attr("src").trim()
        if (src.isNotEmpty() && !isPlaceholderUrl(src)) return src
        return null
    }

    private fun extractScriptUrls(doc: org.jsoup.nodes.Document): List<String> {
        val out = ArrayList<String>()
        for (script in doc.select("script")) {
            var text = script.data()
            if (text.isBlank()) continue
            // 常见 JS/JSON 里的转义：\/ 、\u002F、\u0026
            text = text.replace("\\/", "/")
                .replace("\\u002F", "/", ignoreCase = true)
                .replace("\\u0026", "&", ignoreCase = true)
            for (match in QUOTED_RE.findAll(text)) {
                val value = match.groupValues[2].trim()
                if (value.length < 8 || value.length > 2048) continue
                if (!value.contains("/")) continue
                if (!IMAGE_EXT_RE.containsMatchIn(value)) continue
                if (isPlaceholderUrl(value)) continue
                out.add(value)
            }
        }
        return out
    }

    private fun addCandidate(out: MutableSet<String>, raw: String, pageUrl: String) {
        val resolved = normalizeUrl(raw, pageUrl) ?: return
        if (isPlaceholderUrl(resolved)) return
        if (NON_IMAGE_EXT_RE.containsMatchIn(resolved)) return
        val path = pathOf(resolved)
        if (NON_CONTENT_RE.containsMatchIn(path)) return
        out.add(resolved)
    }

    private fun isPlaceholderUrl(raw: String): Boolean {
        val v = raw.trim()
        if (v.isEmpty()) return true
        val lower = v.lowercase()
        if (lower.startsWith("data:") || lower.startsWith("javascript:") || lower.startsWith("blob:") ||
            lower.startsWith("about:") || lower.startsWith("#")
        ) return true
        val path = pathOf(lower)
        return PLACEHOLDER_RE.containsMatchIn(path)
    }

    /** 只取 URL 的路径部分做 logo/icon/loading 等关键词过滤，避免把域名误伤。 */
    private fun pathOf(url: String): String {
        return try {
            val uri = URI(url)
            uri.rawPath?.ifBlank { "/" } ?: "/"
        } catch (t: Throwable) {
            url.substringBefore('#').substringBefore('?')
        }
    }
}

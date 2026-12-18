package com.xiaoqiu.mangatranslator.web

import com.xiaoqiu.mangatranslator.util.UserFacingException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class FetchedHtml(
    val html: String,
    val finalUrl: String,
)

data class DownloadedImage(
    val bytes: ByteArray,
    val contentType: String?,
)

/**
 * 整话模式的网络层：读网页 HTML、后台下载图片。
 * 图片只落到本机缓存，不上传；下载时带上网页的 Referer 和内置浏览器登录后的 Cookie。
 */
class ChapterFetcher {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun fetchHtml(url: String): FetchedHtml {
        val request = try {
            Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,ja;q=0.8,en;q=0.7")
                .header("Referer", originOf(url))
                .build()
        } catch (t: Throwable) {
            throw UserFacingException("链接格式不对，请贴完整的漫画章节网页链接")
        }
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw UserFacingException(httpHint(response.code))
                val body = response.body ?: throw UserFacingException("网页没有返回内容，请稍后再试")
                val length = body.contentLength()
                if (length > MAX_HTML_BYTES) throw UserFacingException("这个网页太大了，不像是一个漫画章节页")
                val bytes = body.byteStream().use { readLimited(it, MAX_HTML_BYTES.toInt(), "网页内容过大") }
                val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val html = String(bytes, charset)
                val finalUrl = response.request.url.toString()
                return FetchedHtml(html, finalUrl)
            }
        } catch (e: UserFacingException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw UserFacingException("打开网页超时了，请检查网络或稍后再试", e)
        } catch (e: UnknownHostException) {
            throw UserFacingException("网络好像不通，打不开这个网页", e)
        } catch (e: IOException) {
            throw UserFacingException("打不开这个网页：${e.message ?: "网络错误"}", e)
        }
    }

    /**
     * 下载一张图片。失败时抛 IOException（调用方会跳过这一张候选图，不影响整话）。
     * 带内置浏览器 Cookie / UA 时，可处理需要登录或防盗链的图片。
     */
    @Throws(IOException::class)
    fun downloadImage(
        url: String,
        referer: String?,
        cookie: String?,
        userAgent: String?,
    ): DownloadedImage {
        val builder = try {
            Request.Builder()
                .url(url)
                .header("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: MOBILE_USER_AGENT)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,ja;q=0.8,en;q=0.7")
        } catch (t: Throwable) {
            throw IOException("图片地址不合法", t)
        }
        if (!referer.isNullOrBlank()) builder.header("Referer", referer)
        if (!cookie.isNullOrBlank()) builder.header("Cookie", cookie)
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("空响应")
            val type = body.contentType()?.toString()?.lowercase().orEmpty()
            if (type.isNotEmpty() && !type.startsWith("image/") && !type.contains("octet-stream")) {
                throw IOException("不是图片（$type）")
            }
            val length = body.contentLength()
            if (length > MAX_IMAGE_BYTES) throw IOException("图片过大")
            val bytes = body.byteStream().use { readLimited(it, MAX_IMAGE_BYTES.toInt(), "图片过大") }
            if (bytes.isEmpty()) throw IOException("图片内容为空")
            return DownloadedImage(bytes, type)
        }
    }

    private fun readLimited(input: InputStream, limit: Int, tooLargeMessage: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) throw IOException(tooLargeMessage)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun originOf(url: String): String = try {
        val uri = URI(url)
        val port = if (uri.port > 0) ":${uri.port}" else ""
        "${uri.scheme}://${uri.host}$port/"
    } catch (t: Throwable) {
        ""
    }

    private fun httpHint(code: Int): String = when (code) {
        401, 403 -> "网页拒绝访问（HTTP $code），可能需要登录：请用「内置浏览器取图」打开并登录后再提取"
        404 -> "网页不存在（HTTP 404），请检查链接是否完整"
        429 -> "请求太频繁了（HTTP 429），请稍等一会儿再试"
        in 500..599 -> "网页服务器暂时出错（HTTP $code），请稍后再试"
        else -> "网页打不开（HTTP $code）"
    }

    companion object {
        const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        const val MAX_HTML_BYTES = 6L * 1024 * 1024
        const val MAX_IMAGE_BYTES = 25L * 1024 * 1024
    }
}

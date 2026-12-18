package com.xiaoqiu.mangatranslator.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.xiaoqiu.mangatranslator.ui.theme.MangaTransTheme
import com.xiaoqiu.mangatranslator.util.UserFacingException
import com.xiaoqiu.mangatranslator.web.ChapterFetcher
import com.xiaoqiu.mangatranslator.web.WnacgMirrors
import com.xiaoqiu.mangatranslator.web.WebExtractParser
import com.xiaoqiu.mangatranslator.web.WebExtractScript

/**
 * 内置浏览器取图（整话模式的兜底取图入口）：
 * 用户在 WebView 里正常登录/打开漫画页，点「提取本话」后把当前页面 DOM 里的图片地址、
 * Cookie、User-Agent 回传给网页整话入口，由它在后台下载并翻译。
 *
 * 这是普通网页阅读器，不内置书源、不保存账号密码；Cookie 只保存在 WebView 自己的 cookie 库里。
 *
 * 网络处理（v1.4.2 修复）：
 * - wnacg / 绅士漫画的阅读页在现代手机网络里可能只连不上主域名，进入前先用与后台取图相同的
 *   并发线路探测选出可达的官方镜像，再让 WebView 加载该镜像；页面里的图片列表也会走同一域名。
 * - 所有线路都失败或普通网页加载报错时，用应用内错误面板说明原因并提供「重试」，不再把
 *   WebView 默认的白底报错页当成应用内容展示（右上角「提取本话」也会禁用）。
 * - 允许 HTTPS 页面里的 HTTP 图片（很多漫画图床仍是 http），后台下载同样允许明文图片。
 */
class WebExtractActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val startUrl = intent.getStringExtra(EXTRA_START_URL).orEmpty()
        setContent {
            MangaTransTheme {
                WebExtractScreen(
                    startUrl = startUrl,
                    onClose = { finish() },
                    onExtracted = { data ->
                        setResult(RESULT_OK, data)
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_START_URL = "start_url"
        const val EXTRA_PAGE_URL = "page_url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_USER_AGENT = "user_agent"
        const val EXTRA_IMAGES = "images"

        fun intent(context: Context, startUrl: String): Intent =
            Intent(context, WebExtractActivity::class.java).apply {
                putExtra(EXTRA_START_URL, startUrl)
            }
    }
}

@Composable
private fun WebExtractScreen(
    startUrl: String,
    onClose: () -> Unit,
    onExtracted: (Intent) -> Unit,
) {
    val fetcher = remember { ChapterFetcher() }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageTitle by remember { mutableStateOf("正在载入…") }
    var pageUrl by remember { mutableStateOf(startUrl) }
    var message by remember { mutableStateOf<String?>(null) }
    var extracting by remember { mutableStateOf(false) }
    var webError by remember { mutableStateOf<String?>(null) }
    var mirrorHint by remember { mutableStateOf<String?>(null) }
    var routeTag by remember { mutableStateOf<String?>(null) }

    BackHandler {
        if (webError != null) {
            onClose()
        } else {
            val wv = webView
            if (wv != null && wv.canGoBack()) wv.goBack() else onClose()
        }
    }

    /** 开始/重试加载。wnacg 域名先并发探测可用线路，避免 WebView 在主域名上黑屏等到超时。 */
    fun loadStart(view: WebView) {
        webError = null
        mirrorHint = null
        routeTag = null
        message = null
        pageTitle = "正在载入…"
        pageUrl = startUrl
        if (startUrl.isBlank()) {
            view.loadUrl("about:blank")
            return
        }
        if (!WnacgMirrors.isWnacgUrl(startUrl)) {
            view.loadUrl(startUrl)
            return
        }
        mirrorHint = "正在检测可用线路…"
        Thread({
            val result = runCatching { fetcher.fetchHtmlResilient(startUrl) }
            val page = result.getOrNull()
            val err = result.exceptionOrNull()
            view.post {
                if (page != null) {
                    mirrorHint = null
                    pageUrl = page.finalUrl
                    val finalHost = WnacgMirrors.hostOf(page.finalUrl)
                    val originalHost = WnacgMirrors.hostOf(startUrl)
                    routeTag = if (finalHost != null && finalHost != originalHost) {
                        "主线路不可用，已自动切换到官方线路：$finalHost"
                    } else {
                        null
                    }
                    view.loadUrl(page.finalUrl)
                } else {
                    mirrorHint = null
                    pageTitle = "网页打不开"
                    pageUrl = startUrl
                    webError = (err as? UserFacingException)?.message
                        ?: "打不开这个网页：${err?.message ?: "当前网络没有响应"}"
                }
            }
        }, "wnacg-route-probe").start()
    }

    fun describeWebError(error: WebResourceError?, url: String): String {
        val host = WnacgMirrors.hostOf(url) ?: url
        val what = when (error?.errorCode) {
            WebViewClient.ERROR_HOST_LOOKUP -> "域名解析失败"
            WebViewClient.ERROR_CONNECT -> "连接被拒绝或中断"
            WebViewClient.ERROR_TIMEOUT -> "连接超时"
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "HTTPS 安全连接失败"
            WebViewClient.ERROR_REDIRECT_LOOP -> "网页重定向次数过多"
            else -> error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "网络错误"
        }
        return "当前网络打不开 $host：$what。如果手机开着 VPN/代理，请把「译阅喵」也加入代理列表，" +
            "或切换为全局模式后点「重试」；也可以返回整话页直接贴链接，后台会自动尝试官方镜像线路。"
    }

    fun extractNow() {
        val wv = webView ?: return
        if (extracting) return
        if (webError != null) {
            message = "当前网页没有成功打开，请先点「重试」等页面正常显示后再提取。"
            return
        }
        extracting = true
        message = null
        wv.evaluateJavascript(WebExtractScript.JS) { raw ->
            extracting = false
            val parsed = WebExtractParser.parse(raw)
            if (parsed == null) {
                message = "没取到页面内容，请等网页加载完再点一次「提取本话」。"
                return@evaluateJavascript
            }
            if (parsed.images.isEmpty()) {
                message = "这个页面里暂时没找到图片：可能需要登录、等图片加载出来，或先往下滑一点再点「提取本话」。" +
                    "如果是需要滚动加载的阅读页，也可以回到整话页直接贴章节链接，让后台读取整话图片列表。"
                return@evaluateJavascript
            }
            val finalUrl = parsed.url.ifBlank { wv.url ?: pageUrl }
            val ua = runCatching { wv.settings.userAgentString }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: ChapterFetcher.MOBILE_USER_AGENT
            val data = Intent().apply {
                putStringArrayListExtra(WebExtractActivity.EXTRA_IMAGES, ArrayList(parsed.images))
                putExtra(WebExtractActivity.EXTRA_PAGE_URL, finalUrl)
                putExtra(WebExtractActivity.EXTRA_TITLE, parsed.title)
                putExtra(WebExtractActivity.EXTRA_USER_AGENT, ua)
            }
            onExtracted(data)
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onClose) { Text("← 返回") }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pageTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = pageUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = { extractNow() },
                    enabled = !extracting && webView != null && webError == null && mirrorHint == null,
                ) {
                    Text(
                        when {
                            extracting -> "提取中…"
                            mirrorHint != null -> "检测线路…"
                            else -> "提取本话"
                        },
                    )
                }
            }
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "在内置浏览器里打开要翻译的漫画章节页；需要登录就先登录。加载好后点右上角「提取本话」。\n" +
                        "只读取当前页面里的图片链接，之后由译阅喵在后台取图、翻译，不会一页页翻给你看。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            mirrorHint?.let { hint ->
                Text(
                    text = hint,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            routeTag?.let { tag ->
                Text(
                    text = tag,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            message?.let { msg ->
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.loadsImagesAutomatically = true
                            // 漫画图床不少还是 http；HTTPS 阅读页里的 http 图片也要能显示。
                            @Suppress("DEPRECATION")
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            settings.userAgentString = ChapterFetcher.MOBILE_USER_AGENT
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase()
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    if (!url.isNullOrBlank() && !url.startsWith("about:")) pageUrl = url
                                    if (webError == null && mirrorHint == null) pageTitle = "正在载入…"
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    super.onReceivedError(view, request, error)
                                    if (request?.isForMainFrame != true) return
                                    val failed = request.url?.toString() ?: view?.url ?: pageUrl
                                    mirrorHint = null
                                    pageTitle = "网页打不开"
                                    pageUrl = failed
                                    webError = describeWebError(error, failed)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    if (!url.isNullOrBlank()) pageUrl = url
                                    if (webError != null) return
                                    val t = view?.title
                                    if (!t.isNullOrBlank()) pageTitle = t
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    if (webError == null && !title.isNullOrBlank()) pageTitle = title
                                }
                            }
                            webView = this@apply
                            loadStart(this@apply)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { view ->
                        runCatching {
                            view.stopLoading()
                            view.destroy()
                        }
                    },
                )
                val err = webError
                if (err != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 24.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "这个网页在当前网络打不开",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "这是网络连接失败，不是 App 解析出错。先在手机浏览器里打开同一个链接确认网络，再回来点重试。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(22.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Button(onClick = { webView?.let { loadStart(it) } }) { Text("重试") }
                                OutlinedButton(onClick = onClose) { Text("返回整话页") }
                            }
                        }
                    }
                }
            }
        }
    }
}

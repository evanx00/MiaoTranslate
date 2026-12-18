package com.xiaoqiu.mangatranslator.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import com.xiaoqiu.mangatranslator.web.ChapterFetcher
import com.xiaoqiu.mangatranslator.web.WebExtractParser
import com.xiaoqiu.mangatranslator.web.WebExtractScript

/**
 * 内置浏览器取图（整话模式的兜底取图入口）：
 * 用户在 WebView 里正常登录/打开漫画页，点「提取本话」后把当前页面 DOM 里的图片地址、
 * Cookie、User-Agent 回传给网页整话入口，由它在后台下载并翻译。
 *
 * 这是普通网页阅读器，不内置书源、不保存账号密码；Cookie 只保存在 WebView 自己的 cookie 库里。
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
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageTitle by remember { mutableStateOf("正在载入…") }
    var pageUrl by remember { mutableStateOf(startUrl) }
    var message by remember { mutableStateOf<String?>(null) }
    var extracting by remember { mutableStateOf(false) }

    BackHandler {
        val wv = webView
        if (wv != null && wv.canGoBack()) wv.goBack() else onClose()
    }

    fun extractNow() {
        val wv = webView ?: return
        if (extracting) return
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
                message = "这个页面里暂时没找到图片：可能需要登录、等图片加载出来，或先往下滑一点再点「提取本话」。"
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
                    enabled = !extracting && webView != null,
                ) {
                    Text(if (extracting) "提取中…" else "提取本话")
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
            message?.let { msg ->
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.userAgentString = ChapterFetcher.MOBILE_USER_AGENT
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val scheme = request?.url?.scheme?.lowercase()
                                return scheme != "http" && scheme != "https"
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (!url.isNullOrBlank()) pageUrl = url
                                val t = view?.title
                                if (!t.isNullOrBlank()) pageTitle = t
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onReceivedTitle(view: WebView?, title: String?) {
                                if (!title.isNullOrBlank()) pageTitle = title
                            }
                        }
                        loadUrl(startUrl.ifBlank { "about:blank" })
                        webView = this@apply
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                onRelease = { view ->
                    runCatching {
                        view.stopLoading()
                        view.destroy()
                    }
                },
            )
        }
    }
}

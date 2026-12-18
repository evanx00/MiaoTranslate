package com.xiaoqiu.mangatranslator.ui

import android.app.Activity
import android.webkit.CookieManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.web.ChapterExtractor
import com.xiaoqiu.mangatranslator.web.ChapterJobState
import com.xiaoqiu.mangatranslator.web.MAX_CHAPTER_PAGES

/**
 * 网页整话模式入口：
 * 贴链接后台取图（不展示原图）→ 逐页识别/翻译 → 译完自动打开 [ChapterReaderActivity] 从第 1 页读起。
 * 需要登录或自动取图失败时，可用内置浏览器打开并在页面里点「提取本话」。
 */
@Composable
fun WebChapterScreen(
    initialUrl: String?,
    urlDraft: String,
    onUrlDraftChange: (String) -> Unit,
    apiKeyPresent: Boolean,
    onPrefillConsumed: () -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReader: (String, String?) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MangaTransApp
    val manager = app.chapterManager
    val jobState by manager.state.collectAsStateWithLifecycle()

    var inputMessage by remember { mutableStateOf<String?>(null) }
    val url = urlDraft

    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank()) {
            val extracted = ChapterExtractor.normalizeUserInput(initialUrl)
            if (extracted != null) {
                onUrlDraftChange(extracted)
                inputMessage = null
            }
            onPrefillConsumed()
        }
    }

    val extractLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val images = data?.getStringArrayListExtra(WebExtractActivity.EXTRA_IMAGES).orEmpty()
            val pageUrl = data?.getStringExtra(WebExtractActivity.EXTRA_PAGE_URL).orEmpty()
            val title = data?.getStringExtra(WebExtractActivity.EXTRA_TITLE)
            val ua = data?.getStringExtra(WebExtractActivity.EXTRA_USER_AGENT)
            // 每张图只取「该图片域名自己」的 Cookie，避免把章节页的登录 Cookie 发给第三方图床
            val cookieJar = CookieManager.getInstance()
            val cookiesByUrl = images.associateWith { imageUrl ->
                runCatching { cookieJar.getCookie(imageUrl) }.getOrNull().orEmpty()
            }
            inputMessage = null
            manager.startFromCandidates(
                images = images,
                pageUrl = pageUrl,
                title = title,
                cookieProvider = { imageUrl -> cookiesByUrl[imageUrl] },
                userAgent = ua,
            )
        }
    }

    // 整话处理完成 → 自动打开阅读页（从第 1 页开始），并消费掉 Done，避免返回时重复打开。
    LaunchedEffect(jobState) {
        val done = jobState as? ChapterJobState.Done ?: return@LaunchedEffect
        onOpenReader(done.chapterId, done.notice)
        manager.clearFinished()
    }

    fun startDirect() {
        val normalized = ChapterExtractor.normalizeUserInput(url)
        if (normalized == null) {
            inputMessage = "链接格式不对，请贴完整的漫画章节网页链接（以 http:// 或 https:// 开头）"
            return
        }
        onUrlDraftChange(normalized)
        inputMessage = null
        if (!apiKeyPresent) {
            inputMessage = "还没填 DeepSeek API Key，请先到「设置」里填好再翻译"
            return
        }
        manager.startFromUrl(normalized)
    }

    fun startWebExtract() {
        if (!apiKeyPresent) {
            inputMessage = "还没填 DeepSeek API Key，请先到「设置」里填好再翻译"
            return
        }
        val normalized = ChapterExtractor.normalizeUserInput(url)
        if (normalized == null) {
            inputMessage = "先在上面贴入漫画章节链接，再用内置浏览器打开（需要登录时可在里面登录）"
            return
        }
        onUrlDraftChange(normalized)
        inputMessage = null
        extractLauncher.launch(WebExtractActivity.intent(context, normalized))
    }

    BackHandler { onBack() }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("← 返回") }
                Text(
                    text = "网页整话翻译",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = "贴入漫画章节的网页链接：后台直接取图 → 整话识别翻译 → 从第 1 页开始读译文。不用先自己滚一遍原图，不剧透。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "章节网页链接",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = {
                            onUrlDraftChange(it)
                            inputMessage = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("https://… 漫画章节页") },
                        singleLine = true,
                        enabled = jobState !is ChapterJobState.Working,
                    )
                    if (!apiKeyPresent) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "还没填 DeepSeek API Key，翻译前需要先填。",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onOpenSettings) { Text("去设置") }
                        }
                    }
                    Button(
                        onClick = { startDirect() },
                        enabled = jobState !is ChapterJobState.Working && url.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (jobState is ChapterJobState.Working) "正在后台处理…" else "开始整话翻译（后台取图）")
                    }
                    OutlinedButton(
                        onClick = { startWebExtract() },
                        enabled = jobState !is ChapterJobState.Working,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("用内置浏览器取图（需登录 / 自动取不到时）")
                    }
                    inputMessage?.let { msg ->
                        Text(
                            text = msg,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            when (val st = jobState) {
                is ChapterJobState.Working -> WebWorkingCard(st, onCancel = { manager.cancel() })
                is ChapterJobState.Error -> WebErrorCard(
                    message = st.message,
                    apiKeyPresent = apiKeyPresent,
                    onRetry = { startDirect() },
                    onOpenSettings = onOpenSettings,
                    onWebExtract = { startWebExtract() },
                    onDismiss = { manager.clearFinished() },
                )

                is ChapterJobState.Done -> Unit
                ChapterJobState.Idle -> WebInfoCard()
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

@Composable
private fun WebWorkingCard(state: ChapterJobState.Working, onCancel: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "正在后台处理整话",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(text = state.message, style = MaterialTheme.typography.bodyMedium)
            val fraction = if (state.total > 0) {
                (state.current.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            if (state.total > 0) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "${state.current} / ${state.total}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Text(
                text = "取图和翻译都在后台进行，不会把原图一页页滚给你看。全部译完后会自动从第 1 页打开译文阅读（离开了这个页面，回来时也会自动打开）；中途回首页任务也会继续。翻译期间尽量不要锁屏或让译阅喵在后台被系统清理，否则需要重新开始。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                Text("取消这次整话翻译")
            }
        }
    }
}

@Composable
private fun WebErrorCard(
    message: String,
    apiKeyPresent: Boolean,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onWebExtract: () -> Unit,
    onDismiss: () -> Unit,
) {
    val keyIssue = message.contains("API Key") || message.contains("余额") || message.contains("接口地址")
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "这次没有成功",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(text = message, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (apiKeyPresent && !keyIssue) {
                    Button(onClick = onRetry) { Text("重试") }
                }
                if (keyIssue || !apiKeyPresent) {
                    Button(onClick = onOpenSettings) { Text("去设置") }
                }
            }
            TextButton(onClick = onWebExtract) { Text("改用内置浏览器取图") }
            TextButton(onClick = onDismiss) { Text("清除提示") }
        }
    }
}

@Composable
private fun WebInfoCard() {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "不剧透的整话流程",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            WebStepRow("1", "后台读取网页并下载这一话的漫画图片（不显示原图、不滚动页面）")
            WebStepRow("2", "逐页本地 OCR 识别文字，再把文字按批发给 DeepSeek 翻译（图片不上传）")
            WebStepRow("3", "译完从第 1 页开始读：翻页、双指缩放、点译文块看原文；失败页可单独重试")
            Text(
                text = "能翻什么网页 / 限制",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "· 适合公开可访问的漫画章节页，或需要登录但能在内置浏览器里正常打开的网页。\n" +
                    "· 每话最多取 $MAX_CHAPTER_PAGES 页；只支持普通图片，不支持加密流、DRM、纯 Canvas 绘制的图片。\n" +
                    "· 不同网站页面结构不同，自动取图不保证每个站都成功；取不到时会提示你用「内置浏览器取图」，提取时会带上那时网页里的登录状态和来源页。\n" +
                    "· 只有 OCR 识别出的文字会发给 DeepSeek；图片只保存在本机缓存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "只翻译你自己有权访问的内容，仅供个人阅读学习；不内置书源、不保存账号密码，请支持正版。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WebStepRow(index: String, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
            Text(
                text = index,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(text = text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

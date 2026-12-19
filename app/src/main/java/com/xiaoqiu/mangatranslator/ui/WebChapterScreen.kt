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
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.data.ChapterRecord
import com.xiaoqiu.mangatranslator.web.ChapterExtractor
import com.xiaoqiu.mangatranslator.web.ChapterResume
import com.xiaoqiu.mangatranslator.web.ChapterTask
import com.xiaoqiu.mangatranslator.web.ChapterTaskStatus
import com.xiaoqiu.mangatranslator.web.MAX_CHAPTER_PAGES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/**
 * 网页整话模式入口：
 * - 贴链接或内置浏览器取图 → 加入**后台翻译队列**（可连续加多话；前台服务保活，切去别的事也继续）；
 * - **边译边看**：前几页译好就通过 readerRequest 自动打开阅读页，后面的页译好会实时出现；
 * - 后台任务卡片：进度、边译边看、暂停/取消排队、重试、移除；
 * - 本机整话列表：保存的每一话（含未完成/失败页）都能阅读或「补翻未完成页」，已译好的可进阅读页下载。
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
    val tasks by manager.tasks.collectAsStateWithLifecycle()
    val readerRequest by manager.readerRequest.collectAsStateWithLifecycle()
    val revision by manager.revision.collectAsStateWithLifecycle()

    var inputMessage by remember { mutableStateOf<String?>(null) }
    var library by remember { mutableStateOf<List<ChapterRecord>>(emptyList()) }
    var libraryTick by remember { mutableIntStateOf(0) }
    val url = urlDraft

    fun openChapter(chapterId: String, notice: String?, requestTaskId: String? = null) {
        if (requestTaskId != null) manager.consumeReaderRequest(requestTaskId)
        onOpenReader(chapterId, notice)
    }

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

    // 边译边看：某话第一次有译好的页（或全部译好）时，自动打开整话阅读页；只消费一次，返回后不再强行弹进去
    LaunchedEffect(readerRequest?.taskId) {
        val request = readerRequest ?: return@LaunchedEffect
        manager.consumeReaderRequest(request.taskId)
        onOpenReader(request.chapterId, request.notice)
    }

    // 本机整话列表：每当进度变化（新页/译好一批/重试/补译）或回到本页时刷新
    LaunchedEffect(revision, libraryTick) {
        val loaded = runCatching { withContext(Dispatchers.IO) { app.chapterStore.listRecords() } }.getOrNull()
        if (loaded != null) library = loaded
    }
    LifecycleResumeEffect(Unit) {
        libraryTick++
        onPauseOrDispose { }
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
            val added = manager.startFromCandidates(
                images = images,
                pageUrl = pageUrl,
                title = title,
                cookieProvider = { imageUrl -> cookiesByUrl[imageUrl] },
                userAgent = ua,
            )
            if (!added) {
                inputMessage = "没有加入新任务：这一话可能已经在后台队列里了，可在下面查看进度"
            } else {
                inputMessage = "已加入后台翻译队列，前几页译好后会自动打开阅读页～"
            }
        }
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
        val added = manager.startFromUrl(normalized)
        inputMessage = if (added) {
            "已加入后台翻译队列：前几页译好后会自动打开阅读页，期间可以继续加别的链接，或切去做别的事～"
        } else {
            "这个链接已经在后台翻译/排队里了，可在下面查看进度"
        }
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

    val activeTasks = tasks.filter { it.status == ChapterTaskStatus.RUNNING || it.status == ChapterTaskStatus.QUEUED }
        .sortedWith(compareBy({ if (it.status == ChapterTaskStatus.RUNNING) 0 else 1 }, { it.createdAt }))
    val finishedTasks = tasks.filter { it.status == ChapterTaskStatus.DONE || it.status == ChapterTaskStatus.FAILED }
        .sortedByDescending { it.updatedAt }
    val orderedTasks = activeTasks + finishedTasks
    val activeByChapter = activeTasks.mapNotNull { task -> task.chapterId?.let { it to task } }.toMap()
    val visibleLibrary = library.filter { it.pages.isNotEmpty() }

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
                text = "贴入漫画章节链接：后台取图 → 边取边识别边翻译 → 前几页译好就能开始看，后面的页会自动接着出来。" +
                    "可以连续加多话排队，切到别的 App 也会继续翻译。全部译好后可在阅读页下载译文图片。",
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
                        trailingIcon = {
                            if (url.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        onUrlDraftChange("")
                                        inputMessage = null
                                    },
                                ) {
                                    Text("清除", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        },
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
                        enabled = url.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("开始 / 加入后台翻译（可边译边看）")
                    }
                    OutlinedButton(
                        onClick = { startWebExtract() },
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

            if (orderedTasks.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (activeTasks.isEmpty()) {
                            "后台任务（已结束）"
                        } else {
                            "后台任务（${activeTasks.size} 个进行中/排队）"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (finishedTasks.isNotEmpty()) {
                        TextButton(onClick = { manager.clearFinished() }) { Text("清除已结束") }
                    }
                }
                orderedTasks.forEach { task ->
                    TaskCard(
                        task = task,
                        onOpenReader = { chapterId, notice -> openChapter(chapterId, notice, task.taskId) },
                        onPause = { manager.pauseTask(task.taskId) },
                        onRetry = { manager.retryTask(task.taskId) },
                        onDismiss = { manager.dismissTask(task.taskId) },
                        onResume = { chapterId -> manager.resumeChapter(chapterId) },
                    )
                }
            }

            if (visibleLibrary.isNotEmpty()) {
                Text(
                    text = "本机整话（${visibleLibrary.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                visibleLibrary.sortedByDescending { it.createdAt }.forEach { record ->
                    LibraryCard(
                        record = record,
                        activeTask = activeByChapter[record.chapterId],
                        onOpenReader = { chapterId, notice -> openChapter(chapterId, notice) },
                        onResume = { chapterId ->
                            val added = manager.resumeChapter(chapterId)
                            if (!added) inputMessage = "这一话已经在后台任务里了，或记录已经失效"
                        },
                    )
                }
            }

            WebInfoCard()

            if (orderedTasks.isEmpty() && visibleLibrary.isEmpty()) {
                Spacer(Modifier.size(4.dp))
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

@Composable
private fun TaskCard(
    task: ChapterTask,
    onOpenReader: (String, String?) -> Unit,
    onPause: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onResume: (String) -> Unit,
) {
    val heading = task.title.trim().ifBlank { hostLabel(task.sourceLabel).ifBlank { "网页漫画" } }
    val sourceHost = hostLabel(task.sourceLabel)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TaskBadge(task.status)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = heading,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (sourceHost.isNotBlank() && sourceHost != heading) {
                Text(
                    text = "来源：$sourceHost",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (task.status == ChapterTaskStatus.RUNNING || task.status == ChapterTaskStatus.QUEUED) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = task.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            if (task.pageCount > 0) {
                if (task.status == ChapterTaskStatus.RUNNING) {
                    val fraction = (task.readyPages.toFloat() / task.pageCount.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    text = buildString {
                        append("已译好 ${task.readyPages} / ${task.pageCount} 页")
                        if (task.failedPages > 0) append(" · 失败 ${task.failedPages} 页")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            task.notice?.takeIf { it.isNotBlank() && task.status == ChapterTaskStatus.DONE }?.let { notice ->
                Text(
                    text = "提示：$notice",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (task.status == ChapterTaskStatus.FAILED) {
                Text(
                    text = "中断原因：${task.error ?: task.message}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = "已经取到/译好的进度都保留着，可以点「重试」或到下面本机整话里「补翻未完成页」。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (task.status) {
                    ChapterTaskStatus.RUNNING, ChapterTaskStatus.QUEUED -> {
                        val chapterId = task.chapterId
                        if (chapterId != null && task.readyPages > 0) {
                            Button(onClick = { onOpenReader(chapterId, null) }) { Text("边译边看") }
                        }
                        TextButton(onClick = onPause) {
                            Text(if (task.status == ChapterTaskStatus.RUNNING) "暂停（保留进度）" else "取消排队")
                        }
                    }

                    ChapterTaskStatus.DONE -> {
                        val chapterId = task.chapterId
                        if (chapterId != null && task.pageCount > 0) {
                            Button(onClick = { onOpenReader(chapterId, task.notice) }) { Text("阅读") }
                        }
                        if (chapterId != null && task.failedPages > 0) {
                            TextButton(onClick = { onResume(chapterId) }) { Text("补翻失败页") }
                        }
                        TextButton(onClick = onDismiss) { Text("移除") }
                    }

                    ChapterTaskStatus.FAILED -> {
                        val chapterId = task.chapterId
                        if (chapterId != null && task.pageCount > 0) {
                            Button(onClick = { onOpenReader(chapterId, null) }) { Text("阅读") }
                        }
                        TextButton(onClick = onRetry) { Text("重试") }
                        TextButton(onClick = onDismiss) { Text("移除") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskBadge(status: ChapterTaskStatus) {
    val text = when (status) {
        ChapterTaskStatus.QUEUED -> "排队中"
        ChapterTaskStatus.RUNNING -> "翻译中"
        ChapterTaskStatus.DONE -> "已完成"
        ChapterTaskStatus.FAILED -> "已中断"
    }
    val active = status == ChapterTaskStatus.RUNNING || status == ChapterTaskStatus.QUEUED
    Surface(
        shape = RoundedCornerShape(50),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun LibraryCard(
    record: ChapterRecord,
    activeTask: ChapterTask?,
    onOpenReader: (String, String?) -> Unit,
    onResume: (String) -> Unit,
) {
    val total = record.pages.size
    val ready = record.pages.count { ChapterResume.isDone(it) }
    val failed = record.pages.count { ChapterResume.isFailed(it) }
    val incomplete = total - ready
    val heading = record.title.trim().ifBlank { hostLabel(record.sourceUrl).ifBlank { "网页漫画" } }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (badge, active) = when {
                    activeTask?.status == ChapterTaskStatus.RUNNING -> "正在翻译" to true
                    activeTask?.status == ChapterTaskStatus.QUEUED -> "排队中" to true
                    total > 0 && ready == total -> "已全部译好" to false
                    failed > 0 -> "有 $failed 页待补翻" to false
                    else -> "未完成" to false
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = heading,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (total > 0) {
                val fraction = (ready.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = buildString {
                    append("共 $total 页 · 已译好 $ready 页")
                    if (failed > 0) append(" · 失败 $failed 页")
                    if (incomplete > 0 && incomplete != failed) append(" · 还有 ${incomplete - failed} 页未处理")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            activeTask?.let { task ->
                Text(
                    text = task.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ready > 0) {
                    Button(onClick = { onOpenReader(record.chapterId, activeTask?.notice) }) {
                        Text(if (incomplete > 0) "边译边看" else "阅读")
                    }
                }
                if (incomplete > 0 && activeTask == null) {
                    TextButton(onClick = { onResume(record.chapterId) }) {
                        Text("补翻未完成页")
                    }
                } else if (incomplete > 0 && activeTask != null) {
                    Text(
                        text = "后台处理中…",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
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
                text = "不剧透的整话流程（边译边看 · 后台翻译）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            WebStepRow("1", "贴入章节链接加入后台翻译队列：可以连续加多话排队；不想等就切去做别的事，状态栏通知会显示进度，点通知可回到阅读")
            WebStepRow("2", "边取图边识别边翻译：每译好一小批就落盘，前几页译好后自动打开阅读页从第 1 页读起；读到还没译好的页时会显示进度，译好自动出现")
            WebStepRow("3", "阅读页右上角「补译」：框选这一页漏译/没认出的文字（小字、艺术字）放大重认并补到原位置；还有未完成或失败的页可点「补翻未完成页」批量补齐")
            WebStepRow("4", "阅读页右上角「下载」：把已译好的页保存成图片到相册（Pictures/译阅喵）或打包成 ZIP 到 Download/译阅喵，未译好的页不会用原文充数")
            WebStepRow("5", "进度自动保存：暂停、退出、被系统回收后都不丢。已取到的页：用同一链接再开始会接着取剩下的页（已取/已译不重做）；只差识别或翻译的：到下方「本机整话」点「补翻未完成页」即可，不重新取图")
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
                    "· 后台翻译靠前台服务保活；如果手机系统管理较激进（如 vivo），建议在系统设置里允许「译阅喵」后台高耗电/自启动，通知权限也请允许。\n" +
                    "· 只有 OCR 识别出的文字会发给 DeepSeek；图片与进度保存在应用私有存储，已译完的保留最近 4 话，未完成的进度会一直保留到清空缓存。已下载到相册/Download 的文件不受清空缓存影响。",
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

private fun hostLabel(url: String): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching { URI(trimmed).host }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: trimmed.take(48)
}

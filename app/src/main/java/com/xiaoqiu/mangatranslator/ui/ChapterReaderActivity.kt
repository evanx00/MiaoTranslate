package com.xiaoqiu.mangatranslator.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.data.ChapterRecord
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_OK
import com.xiaoqiu.mangatranslator.overlay.FloatingBallService
import com.xiaoqiu.mangatranslator.render.OverlayItem
import com.xiaoqiu.mangatranslator.render.OverlayLayoutEngine
import com.xiaoqiu.mangatranslator.ui.theme.MangaTransTheme
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import com.xiaoqiu.mangatranslator.web.ChapterResume
import com.xiaoqiu.mangatranslator.web.ChapterTask
import com.xiaoqiu.mangatranslator.web.ChapterTaskStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 网页整话模式的阅读页（v1.5.0）：
 * - 永远从第 1 页打开，只加载当前这一页的位图，不会把后面还没读的原图提前展示出来；
 * - **边译边看**：监听 ChapterManager.revision 实时刷新；前几页译好就能开始读，还没译好的页显示后台进度，
 *   译好自动出现；当前页的译文/补译更新时实时重排，不必退出重进；
 * - 复用单屏结果页的 [ResultOverlayView]：译文覆盖、看原文、双指缩放、点译文块看原文、框选补译；
 * - 右上角「补译」：框选本页漏译/没认出的文字放大重认并翻译；底部「补翻未完成页」批量补做未完成/失败页；
 * - 右上角「下载」：把已译好的页保存为相册图片或打包 ZIP 到 Download。
 */
class ChapterReaderActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val chapterId = intent.getStringExtra(EXTRA_CHAPTER_ID).orEmpty()
        val notice = intent.getStringExtra(EXTRA_NOTICE)
        setContent {
            MangaTransTheme {
                ChapterReaderScreen(chapterId = chapterId, notice = notice, onClose = { finish() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    companion object {
        private const val EXTRA_CHAPTER_ID = "chapter_id"
        private const val EXTRA_NOTICE = "notice"

        fun intent(context: Context, chapterId: String, notice: String? = null): Intent =
            Intent(context, ChapterReaderActivity::class.java).apply {
                putExtra(EXTRA_CHAPTER_ID, chapterId)
                if (!notice.isNullOrBlank()) putExtra(EXTRA_NOTICE, notice)
            }
    }
}

private data class PageRender(
    val pageIndex: Int,
    val bitmap: Bitmap,
    val items: List<OverlayItem>,
)

@Composable
private fun ChapterReaderScreen(chapterId: String, notice: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as MangaTransApp
    val manager = app.chapterManager
    val scope = rememberCoroutineScope()
    val store = app.chapterStore
    val revision by manager.revision.collectAsStateWithLifecycle()
    val tasks by manager.tasks.collectAsStateWithLifecycle()

    var record by remember { mutableStateOf<ChapterRecord?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var pageImageError by remember { mutableStateOf<String?>(null) }
    var pageIndex by rememberSaveable { mutableIntStateOf(0) }
    var rendered by remember { mutableStateOf<PageRender?>(null) }
    var pageLoading by remember { mutableStateOf(true) }
    var showTranslations by remember { mutableStateOf(true) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var uiVisible by remember { mutableStateOf(true) }
    var retrying by remember { mutableStateOf(false) }
    var retryError by remember { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var supplementing by remember { mutableStateOf(false) }
    var supplementMessage by remember { mutableStateOf<String?>(null) }
    var showDownloadDialog by remember { mutableStateOf(false) }
    val autoHide = remember { app.settings.resultAutoHide }
    val pendingRecycle = remember { mutableListOf<Bitmap>() }

    fun drainPending(current: Bitmap?) {
        val iterator = pendingRecycle.iterator()
        while (iterator.hasNext()) {
            val old = iterator.next()
            iterator.remove()
            if (old !== current && !old.isRecycled) runCatching { old.recycle() }
        }
    }

    // 初次加载 + 后台翻译/重试/补译每次落盘后，实时重新读取这一话的最新记录
    LaunchedEffect(chapterId) {
        manager.consumeReaderRequestForChapter(chapterId)
    }
    LaunchedEffect(chapterId, revision) {
        try {
            val loaded = withContext(Dispatchers.IO) { store.loadRecord(chapterId) }
            if (loaded != null && loaded.pages.isNotEmpty()) {
                record = loaded
                loadError = null
            } else if (record == null) {
                loadError = "这一话的记录已经失效（缓存被清理了），请重新翻译这个网页"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (record == null) loadError = t.friendlyMessage()
        }
    }

    // 阅读时隐藏悬浮球，离开后恢复
    LifecycleResumeEffect(Unit) {
        FloatingBallService.instance?.setOverlayVisible(false)
        onPauseOrDispose { FloatingBallService.instance?.setOverlayVisible(true) }
    }

    // 退出时释放位图
    DisposableEffect(Unit) {
        onDispose {
            rendered?.bitmap?.let { b -> if (!b.isRecycled) runCatching { b.recycle() } }
            pendingRecycle.forEach { b -> if (!b.isRecycled) runCatching { b.recycle() } }
            pendingRecycle.clear()
        }
    }

    val rec = record
    val page = rec?.pages?.getOrNull(pageIndex)
    val readyCount = rec?.pages?.count { ChapterResume.isDone(it) } ?: 0
    val failedCount = rec?.pages?.count { ChapterResume.isFailed(it) } ?: 0
    val incompleteCount = (rec?.pages?.size ?: 0) - readyCount
    val pageDone = page != null && ChapterResume.isDone(page)
    val pageBroken = page != null && ChapterResume.isFailed(page)
    val pageWaiting = page != null && !pageDone && !pageBroken
    val runningTask = tasks.firstOrNull { it.chapterId == chapterId && it.status == ChapterTaskStatus.RUNNING }
    val queuedTask = tasks.firstOrNull { it.chapterId == chapterId && it.status == ChapterTaskStatus.QUEUED }
    val activeTask: ChapterTask? = runningTask ?: queuedTask
    val lastFailedTask = tasks.lastOrNull { it.chapterId == chapterId && it.status == ChapterTaskStatus.FAILED }

    // 记录页数变少/恢复现场时越界的保护
    LaunchedEffect(rec?.pages?.size) {
        val size = rec?.pages?.size ?: 0
        if (size > 0 && pageIndex >= size) pageIndex = size - 1
    }

    // 加载当前页位图并在后台算好译文排版，再一起交给视图：不会先闪一下未翻译的原图；
    // 同一页的 blocks 更新（译好/重试/补译）时复用位图只重算排版，切页时才重新解码。
    LaunchedEffect(chapterId, pageIndex, rec?.chapterId, page?.status, page?.blocks) {
        val currentRec = record ?: return@LaunchedEffect
        val target = currentRec.pages.getOrNull(pageIndex) ?: return@LaunchedEffect
        val displayable = ChapterResume.isDone(target) || ChapterResume.isFailed(target)
        if (!displayable) {
            rendered?.let { old -> pendingRecycle.add(old.bitmap) }
            rendered = null
            pageLoading = false
            pageImageError = null
            retryError = null
            selecting = false
            return@LaunchedEffect
        }
        val existing = rendered
        if (existing != null && existing.pageIndex == pageIndex && !existing.bitmap.isRecycled) {
            val computed = withContext(Dispatchers.Default) {
                OverlayLayoutEngine.compute(existing.bitmap, target.blocks, app.settings.overlayStyle)
            }
            val latest = rendered
            if (latest != null && latest.bitmap === existing.bitmap && latest.pageIndex == pageIndex) {
                rendered = latest.copy(items = computed)
                if (selectedId != null && computed.none { it.id == selectedId }) selectedId = null
            }
            pageLoading = false
            return@LaunchedEffect
        }
        existing?.let { pendingRecycle.add(it.bitmap) }
        rendered = null
        pageLoading = true
        pageImageError = null
        selectedId = null
        retryError = null
        selecting = false
        uiVisible = true
        val prepared: Pair<Bitmap, List<OverlayItem>>? = try {
            withContext(Dispatchers.IO) {
                val bmp = store.loadPageBitmap(chapterId, target)
                if (bmp == null) {
                    null
                } else {
                    try {
                        val items = withContext(Dispatchers.Default) {
                            OverlayLayoutEngine.compute(bmp, target.blocks, app.settings.overlayStyle)
                        }
                        bmp to items
                    } catch (ce: CancellationException) {
                        runCatching { bmp.recycle() }
                        throw ce
                    } catch (t: Throwable) {
                        runCatching { bmp.recycle() }
                        throw t
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            null
        }
        if (prepared == null) {
            pageLoading = false
            pageImageError = "这一页的图片缓存丢失了，请重新翻译这个网页"
        } else {
            rendered = PageRender(pageIndex, prepared.first, prepared.second)
            pageLoading = false
        }
    }

    val selectedItem = rendered?.items?.firstOrNull { it.id == selectedId }

    BackHandler {
        when {
            selecting -> selecting = false
            selectedId != null -> selectedId = null
            else -> onClose()
        }
    }

    // 工具条自动隐藏（框选/补译/重试/等待页/错误/下载弹窗时不隐藏）
    LaunchedEffect(
        uiVisible, selectedId, selecting, supplementing, supplementMessage, retrying, showTranslations,
        autoHide, pageIndex, pageBroken, pageWaiting, retryError, pageLoading, pageImageError,
        showDownloadDialog, activeTask?.status,
    ) {
        if (autoHide && uiVisible && selectedId == null && !selecting && !supplementing && supplementMessage == null &&
            !retrying && !pageBroken && !pageWaiting && !showDownloadDialog && retryError == null &&
            !pageLoading && pageImageError == null
        ) {
            delay(4500)
            uiVisible = false
        }
    }
    // 重试/补译提示自动消失（错误原因仍由页面自己的 error 字段保留）
    LaunchedEffect(retryError) {
        if (retryError != null) {
            delay(5000)
            retryError = null
        }
    }
    LaunchedEffect(supplementMessage) {
        if (supplementMessage != null) {
            delay(5000)
            supplementMessage = null
        }
    }

    fun retryCurrentPage() {
        if (retrying) return
        val targetPage = pageIndex
        retrying = true
        retryError = null
        supplementMessage = null
        uiVisible = true
        scope.launch {
            try {
                val updated = manager.retryPage(chapterId, targetPage + 1)
                record = updated
                if (pageIndex == targetPage) {
                    showTranslations = true
                    selectedId = null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                retryError = t.friendlyMessage()
            } finally {
                retrying = false
                uiVisible = true
            }
        }
    }

    fun continueIncomplete() {
        uiVisible = true
        retryError = null
        supplementMessage = null
        if (app.settings.apiKey.isBlank()) {
            supplementMessage = "还没填 DeepSeek API Key，请先到设置里填好再来补翻"
            return
        }
        val added = manager.resumeChapter(chapterId)
        if (!added) {
            val alreadyActive = manager.tasks.value.any {
                it.chapterId == chapterId && (it.status == ChapterTaskStatus.QUEUED || it.status == ChapterTaskStatus.RUNNING)
            }
            if (!alreadyActive) {
                supplementMessage = "这一话暂时没法加入补翻，请返回整话页重新打开这个链接"
            }
        }
    }

    fun supplement(selection: RectF) {
        if (supplementing) return
        val targetPage = pageIndex
        selecting = false
        supplementing = true
        supplementMessage = null
        retryError = null
        uiVisible = true
        scope.launch {
            try {
                val updated = manager.supplementRegion(chapterId, targetPage + 1, selection)
                record = updated
                if (pageIndex == targetPage) {
                    showTranslations = true
                    selectedId = null
                }
                supplementMessage = "补译完成！已补到这一页的译文里"
                AppLog.i("Reader", "supplement ok chapter=$chapterId page=${targetPage + 1}")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AppLog.e("Reader", "supplement failed chapter=$chapterId page=${targetPage + 1}", t)
                supplementMessage = "补译失败：${t.friendlyMessage()}"
            } finally {
                supplementing = false
                uiVisible = true
            }
        }
    }

    when {
        loadError != null -> ReaderErrorState(loadError ?: "加载失败", onClose)
        rec == null -> ReaderLoadingState("正在加载整话…")
        else -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                AndroidView(
                    factory = { ctx ->
                        ResultOverlayView(ctx).apply {
                            onBlockTap = { item ->
                                if (item != null) {
                                    selectedId = item.id
                                    uiVisible = true
                                    retryError = null
                                    supplementMessage = null
                                } else {
                                    if (selectedId != null) selectedId = null else uiVisible = !uiVisible
                                }
                            }
                        }
                    },
                    update = { view ->
                        val r = rendered
                        view.setData(r?.bitmap, r?.items ?: emptyList(), selectedId)
                        view.showTranslations = showTranslations
                        view.selectionMode = selecting && !supplementing
                        view.onPageFlip = { forward ->
                            val current = rendered
                            if (current != null && current.pageIndex == pageIndex) {
                                if (forward) {
                                    if (pageIndex < rec.pages.size - 1) {
                                        pageIndex++
                                        uiVisible = true
                                    }
                                } else {
                                    if (pageIndex > 0) {
                                        pageIndex--
                                        uiVisible = true
                                    }
                                }
                            }
                        }
                        view.onSelectionFinished = { sel ->
                            if (selecting && !supplementing && rendered?.pageIndex == pageIndex) {
                                supplement(sel)
                            }
                        }
                        drainPending(r?.bitmap)
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                if (pageWaiting) {
                    val waitingTask = activeTask
                    ReaderWaitingPanel(
                        pageNumber = pageIndex + 1,
                        totalPages = rec.pages.size,
                        readyCount = readyCount,
                        activeTask = waitingTask,
                        lastError = lastFailedTask?.error,
                        actionMessage = supplementMessage,
                        onPrev = if (pageIndex > 0) {
                            { pageIndex--; uiVisible = true }
                        } else {
                            null
                        },
                        onClose = onClose,
                        onResume = { continueIncomplete() },
                    )
                } else if (rendered == null && pageImageError != null) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(28.dp),
                        ) {
                            Text(
                                text = pageImageError ?: "",
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(14.dp))
                            Button(onClick = onClose) { Text("返回") }
                        }
                    }
                } else if (rendered == null || pageLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = Color(0xFFFFB4A8))
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = "正在加载第 ${pageIndex + 1} / ${rec.pages.size} 页…",
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                // 顶部工具条
                if (uiVisible) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selecting) {
                            Surface(shape = RoundedCornerShape(22.dp), color = Color(0xCC1F2937)) {
                                Text(
                                    text = "拖动框选要补译的区域",
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            ReaderPill("取消框选") { selecting = false }
                        } else {
                            ReaderPill("← 返回", onClick = onClose)
                            Spacer(Modifier.weight(1f))
                            if (supplementing) {
                                Surface(shape = RoundedCornerShape(22.dp), color = Color(0xCC1F2937)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = Color(0xFFFFB4A8),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("补译中…", color = Color.White, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            } else {
                                val canToggle = rendered?.items?.isNotEmpty() == true && page != null &&
                                    page.status != RUN_STATUS_NO_TEXT && !pageWaiting
                                val canSupplement = rendered != null && page != null && !pageWaiting &&
                                    (page.status == RUN_STATUS_OK || page.status == RUN_STATUS_NO_TEXT)
                                if (canToggle) {
                                    ReaderPill(if (showTranslations) "看原文" else "看译文") {
                                        showTranslations = !showTranslations
                                        selectedId = null
                                        uiVisible = true
                                    }
                                }
                                if (canSupplement) {
                                    if (canToggle) Spacer(Modifier.width(6.dp))
                                    ReaderPill("补译") {
                                        selecting = true
                                        selectedId = null
                                        uiVisible = true
                                        supplementMessage = null
                                        retryError = null
                                        showTranslations = true
                                    }
                                }
                                if (readyCount > 0) {
                                    if (canToggle || canSupplement) Spacer(Modifier.width(6.dp))
                                    ReaderPill("下载") {
                                        showDownloadDialog = true
                                        uiVisible = true
                                        selectedId = null
                                        supplementMessage = null
                                        selecting = false
                                    }
                                } else if (!canToggle && !canSupplement) {
                                    Spacer(Modifier.width(56.dp))
                                }
                            }
                        }
                    }
                }

                // 底部信息区 / 翻页条（等待页由中央进度面板展示）
                if (uiVisible && !pageWaiting) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        when {
                            selecting -> {
                                Text(
                                    text = "在画面上拖出一个框，框住漏译或没认出的文字；松手后自动补译",
                                    color = Color(0xCCFFFFFF),
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            supplementing -> {
                                Text(
                                    text = "正在重新识别并翻译这块文字…只会补到当前页，不影响其它页",
                                    color = Color(0xCCFFFFFF),
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            supplementMessage != null -> {
                                val msg = supplementMessage ?: ""
                                val isError = msg.startsWith("补译失败")
                                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xF21F2937)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                    ) {
                                        Text(
                                            text = msg,
                                            color = if (isError) Color(0xFFFFDAD2) else Color.White,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(onClick = { supplementMessage = null }) { Text("好") }
                                    }
                                }
                            }

                            pageBroken -> {
                                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xF21F2937)) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            text = "这一页没有翻译成功：${retryError ?: page?.error ?: "未知错误"}",
                                            color = Color(0xFFFFDAD2),
                                            style = MaterialTheme.typography.bodyMedium,
                                            textAlign = TextAlign.Center,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Button(onClick = { retryCurrentPage() }, enabled = !retrying && rendered != null) {
                                                if (retrying) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(15.dp),
                                                        strokeWidth = 2.dp,
                                                        color = MaterialTheme.colorScheme.onPrimary,
                                                    )
                                                    Spacer(Modifier.width(8.dp))
                                                    Text("重试中…")
                                                } else {
                                                    Text("重试本页")
                                                }
                                            }
                                            TextButton(onClick = onClose) { Text("关闭") }
                                        }
                                        if (incompleteCount > 0) {
                                            Spacer(Modifier.height(4.dp))
                                            if (activeTask != null) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(13.dp),
                                                        strokeWidth = 2.dp,
                                                        color = Color(0xFFFFB4A8),
                                                    )
                                                    Spacer(Modifier.width(8.dp))
                                                    Text(
                                                        text = "后台补翻中：${activeTask.message}",
                                                        color = Color(0xFFD8DADF),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                            } else {
                                                OutlinedButton(
                                                    onClick = { continueIncomplete() },
                                                    enabled = !retrying,
                                                    modifier = Modifier.fillMaxWidth(),
                                                ) {
                                                    Text("补翻未完成页（还有 $incompleteCount 页）")
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "「重试本页」只重新处理这一页；「补翻未完成页」批量补齐失败的页，已译好的页不会重做。",
                                            color = Color(0x99FFFFFF),
                                            style = MaterialTheme.typography.labelSmall,
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                }
                            }

                            selectedItem != null -> {
                                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xF21F2937)) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Text("译文", color = Color(0xFFFFB4A8), style = MaterialTheme.typography.labelMedium)
                                        Text(selectedItem.translation, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                        Spacer(Modifier.height(8.dp))
                                        Text("原文", color = Color(0xFFFFB4A8), style = MaterialTheme.typography.labelMedium)
                                        Text(selectedItem.original, color = Color(0xFFD8DADF), style = MaterialTheme.typography.bodyMedium)
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(onClick = { selectedId = null }) { Text("收起") }
                                        }
                                    }
                                }
                            }

                            else -> {
                                if (activeTask != null) {
                                    val taskMessage = if (activeTask.status == ChapterTaskStatus.QUEUED) {
                                        "排队等待后台处理…"
                                    } else {
                                        activeTask.message
                                    }
                                    val fraction = if (activeTask.pageCount > 0) {
                                        (readyCount.toFloat() / activeTask.pageCount.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    Surface(shape = RoundedCornerShape(16.dp), color = Color(0xE61F2937)) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(13.dp),
                                                    strokeWidth = 2.dp,
                                                    color = Color(0xFFFFB4A8),
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    text = if (activeTask.pageCount > 0) {
                                                        "边译边看 · 已译好 $readyCount / ${activeTask.pageCount} 页"
                                                    } else {
                                                        "边译边看 · 正在准备…"
                                                    },
                                                    color = Color.White,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            }
                                            Spacer(Modifier.height(6.dp))
                                            LinearProgressIndicator(
                                                progress = { fraction },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(3.dp),
                                                color = Color(0xFFFFB4A8),
                                                trackColor = Color(0x33FFFFFF),
                                            )
                                            Spacer(Modifier.height(5.dp))
                                            Text(
                                                text = taskMessage,
                                                color = Color(0xCCFFFFFF),
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                } else if (incompleteCount > 0) {
                                    val lastErr = lastFailedTask?.error?.takeIf { it.isNotBlank() }
                                    Surface(shape = RoundedCornerShape(16.dp), color = Color(0xE61F2937)) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = if (lastErr != null) {
                                                    "还有 $incompleteCount 页没译好（上次中断：$lastErr）"
                                                } else {
                                                    "还有 $incompleteCount 页没译好，可以只补这些页"
                                                },
                                                color = Color(0xFFFFDAD2),
                                                style = MaterialTheme.typography.bodySmall,
                                                textAlign = TextAlign.Center,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            TextButton(onClick = { continueIncomplete() }) {
                                                Text("补翻未完成页（$incompleteCount 页）")
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }

                                if (page?.status == RUN_STATUS_NO_TEXT) {
                                    Surface(shape = RoundedCornerShape(18.dp), color = Color(0xCC1F2937)) {
                                        Text(
                                            text = "本页没有识别到文字（可能只有画面或字太小）；可点右上角「补译」框选漏掉的文字",
                                            color = Color(0xFFD8DADF),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }
                                retryError?.let { err ->
                                    Text(
                                        text = "重试失败：$err",
                                        color = Color(0xFFFFDAD2),
                                        style = MaterialTheme.typography.bodySmall,
                                        textAlign = TextAlign.Center,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                }
                                if (!notice.isNullOrBlank()) {
                                    Text(
                                        text = "提示：$notice",
                                        color = Color(0xFFFFDAD2),
                                        style = MaterialTheme.typography.bodySmall,
                                        textAlign = TextAlign.Center,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    ReaderPill("上一页", enabled = pageIndex > 0) {
                                        if (pageIndex > 0) {
                                            pageIndex--
                                            uiVisible = true
                                        }
                                    }
                                    Text(
                                        text = "第 ${pageIndex + 1} / ${rec.pages.size} 页",
                                        color = Color(0xCCFFFFFF),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    ReaderPill("下一页", enabled = pageIndex < rec.pages.size - 1) {
                                        if (pageIndex < rec.pages.size - 1) {
                                            pageIndex++
                                            uiVisible = true
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "${rec.title} · 点译文块看原文 · 左右快滑或点按钮翻页 · 双指缩放",
                                    color = Color(0x99FFFFFF),
                                    style = MaterialTheme.typography.labelSmall,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                }
            }

            if (showDownloadDialog) {
                ChapterDownloadDialog(
                    chapterId = chapterId,
                    record = rec,
                    activeTask = activeTask?.status,
                    onDismiss = { showDownloadDialog = false },
                )
            }
        }
    }
}

@Composable
private fun ReaderWaitingPanel(
    pageNumber: Int,
    totalPages: Int,
    readyCount: Int,
    activeTask: ChapterTask?,
    lastError: String?,
    actionMessage: String?,
    onPrev: (() -> Unit)?,
    onClose: () -> Unit,
    onResume: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 26.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xF21F2937),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (activeTask != null) {
                    CircularProgressIndicator(color = Color(0xFFFFB4A8))
                }
                Text(
                    text = "第 $pageNumber / $totalPages 页还在翻译中…",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                if (activeTask != null) {
                    val message = if (activeTask.status == ChapterTaskStatus.QUEUED) {
                        "排队等待后台处理，前面还有任务在忙…"
                    } else {
                        activeTask.message
                    }
                    Text(
                        text = message,
                        color = Color(0xD9FFFFFF),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (activeTask.pageCount > 0) {
                        val fraction = (readyCount.toFloat() / activeTask.pageCount.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp),
                            color = Color(0xFFFFB4A8),
                            trackColor = Color(0x33FFFFFF),
                        )
                        Text(
                            text = "已译好 $readyCount / ${activeTask.pageCount} 页",
                            color = Color(0xCCFFFFFF),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Text(
                        text = "译好后这一页会自动显示，不用手动刷新。可以退回前面读已译好的页，或直接退出让它在后台继续翻译。",
                        color = Color(0xBFFFFFFF),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Text(
                        text = if (!lastError.isNullOrBlank()) {
                            "后台任务中断了：$lastError\n已经取到/译好的进度都保留着，点下面按钮可以接着补翻。"
                        } else {
                            "这一页还没有译好，当前没有正在运行的翻译任务。点下面按钮会只处理未完成的页，已经译好的页和人工补译的内容都不会重做。"
                        },
                        color = Color(0xFFD8DADF),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = onResume) {
                        Text("继续补翻未完成页")
                    }
                    Text(
                        text = "需要先在设置里填好 DeepSeek API Key 才能继续翻译",
                        color = Color(0x99FFFFFF),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                    )
                }
                if (!actionMessage.isNullOrBlank()) {
                    Surface(shape = RoundedCornerShape(12.dp), color = Color(0x33FFFFFF)) {
                        Text(
                            text = actionMessage,
                            color = if (actionMessage.startsWith("补译失败")) Color(0xFFFFDAD2) else Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onPrev != null) {
                        ReaderPill("← 上一页", onClick = onPrev)
                    }
                    ReaderPill("关闭阅读", onClick = onClose)
                }
            }
        }
    }
}

@Composable
private fun ReaderPill(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = if (enabled) Color(0xCC1F2937) else Color(0x661F2937),
    ) {
        Text(
            text = text,
            color = if (enabled) Color.White else Color(0x66FFFFFF),
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun ReaderLoadingState(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Color(0xFFFFB4A8))
            Spacer(Modifier.height(12.dp))
            Text(text, color = Color.White)
        }
    }
}

@Composable
private fun ReaderErrorState(message: String, onClose: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(28.dp),
        ) {
            Text(message, color = Color.White, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onClose) { Text("返回") }
        }
    }
}

package com.xiaoqiu.mangatranslator.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.data.ChapterRecord
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_FAILED
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_TRANSLATION_FAILED
import com.xiaoqiu.mangatranslator.overlay.FloatingBallService
import com.xiaoqiu.mangatranslator.render.OverlayItem
import com.xiaoqiu.mangatranslator.render.OverlayLayoutEngine
import com.xiaoqiu.mangatranslator.ui.theme.MangaTransTheme
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 网页整话模式的阅读页：
 * - 永远从第 1 页打开，只加载当前这一页的位图，不会把后面还没读的原图提前展示出来；
 * - 复用单屏结果页的 [ResultOverlayView]：译文覆盖、看原文、双指缩放、点译文块看原文；
 * - 左右快滑或底部按钮翻页；译失败的页可单独「重试本页」（只重发那一页，或重新 OCR 那一页）。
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
    val scope = rememberCoroutineScope()
    val store = app.chapterStore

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

    LaunchedEffect(chapterId) {
        runCatching {
            withContext(Dispatchers.IO) { store.loadRecord(chapterId) }
        }.onSuccess { rec ->
            if (rec == null || rec.pages.isEmpty()) {
                loadError = "这一话的记录已经失效（缓存被清理了），请重新翻译这个网页"
            } else {
                record = rec
            }
        }.onFailure {
            loadError = it.friendlyMessage()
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

    // 加载当前页位图并在后台算好译文排版，再一起交给视图：不会先闪一下未翻译的原图
    LaunchedEffect(chapterId, pageIndex, record?.chapterId) {
        val rec = record ?: return@LaunchedEffect
        val page = rec.pages.getOrNull(pageIndex)
        if (page == null) {
            pageLoading = false
            retryError = "找不到第 ${pageIndex + 1} 页"
            return@LaunchedEffect
        }
        rendered?.bitmap?.let { pendingRecycle.add(it) }
        rendered = null
        pageLoading = true
        pageImageError = null
        selectedId = null
        retryError = null
        uiVisible = true
        val prepared: Pair<Bitmap, List<OverlayItem>>? = try {
            withContext(Dispatchers.IO) {
                val bmp = store.loadPageBitmap(chapterId, page)
                if (bmp == null) {
                    null
                } else {
                    try {
                        val items = withContext(Dispatchers.Default) {
                            OverlayLayoutEngine.compute(bmp, page.blocks, app.settings.overlayStyle)
                        }
                        bmp to items
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        runCatching { bmp.recycle() }
                        throw ce
                    } catch (t: Throwable) {
                        runCatching { bmp.recycle() }
                        throw t
                    }
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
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

    val rec = record
    val page = rec?.pages?.getOrNull(pageIndex)
    val selectedItem = rendered?.items?.firstOrNull { it.id == selectedId }
    val pageBroken = page != null && (page.status == RUN_STATUS_TRANSLATION_FAILED || page.status == PAGE_STATUS_FAILED)

    BackHandler {
        if (selectedId != null) selectedId = null else onClose()
    }

    // 工具条自动隐藏（出错页、选中译文块、重试中时不隐藏）
    LaunchedEffect(uiVisible, selectedId, retrying, showTranslations, autoHide, pageIndex, pageBroken, retryError, pageLoading, pageImageError) {
        if (autoHide && uiVisible && selectedId == null && !retrying && !pageBroken && retryError == null &&
            !pageLoading && pageImageError == null
        ) {
            delay(4500)
            uiVisible = false
        }
    }
    // 重试提示自动消失
    LaunchedEffect(retryError) {
        if (retryError != null) {
            delay(4500)
            retryError = null
        }
    }

    fun retryCurrentPage() {
        if (rendered == null) return
        if (retrying) return
        val targetPage = pageIndex
        retrying = true
        retryError = null
        uiVisible = true
        scope.launch {
            runCatching { app.chapterManager.retryPage(chapterId, pageIndex + 1) }
                .onSuccess { updated ->
                    record = updated
                    val currentRender = rendered
                    val newPage = updated.pages.getOrNull(targetPage)
                    if (pageIndex == targetPage && currentRender != null && currentRender.pageIndex == targetPage && newPage != null) {
                        val computed = withContext(Dispatchers.Default) {
                            OverlayLayoutEngine.compute(currentRender.bitmap, newPage.blocks, app.settings.overlayStyle)
                        }
                        // 重试期间用户可能已经翻走：只有仍停留在这一页且位图没换才应用排版结果
                        val latest = rendered
                        if (pageIndex == targetPage && latest != null && latest.pageIndex == targetPage && latest.bitmap === currentRender.bitmap) {
                            rendered = latest.copy(items = computed)
                            showTranslations = true
                            selectedId = null
                        }
                    }
                }
                .onFailure {
                    retryError = it.friendlyMessage()
                }
            retrying = false
            uiVisible = true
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
                        view.onPageFlip = { forward ->
                            val r = rendered
                            if (r != null && r.pageIndex == pageIndex) {
                                if (forward) {
                                    if (pageIndex < rec.pages.size - 1) pageIndex++
                                } else {
                                    if (pageIndex > 0) pageIndex--
                                }
                            }
                        }
                        drainPending(r?.bitmap)
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                if (rendered == null && pageImageError != null) {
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
                        ReaderPill("← 返回", onClick = onClose)
                        Spacer(Modifier.weight(1f))
                        Surface(shape = RoundedCornerShape(22.dp), color = Color(0xCC1F2937)) {
                            Text(
                                text = "第 ${pageIndex + 1} / ${rec.pages.size} 页",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (page != null && page.status != RUN_STATUS_NO_TEXT) {
                            ReaderPill(if (showTranslations) "看原文" else "看译文") {
                                showTranslations = !showTranslations
                                selectedId = null
                                uiVisible = true
                            }
                        } else {
                            Spacer(Modifier.width(56.dp))
                        }
                    }
                }

                // 底部信息区 / 翻页条
                if (uiVisible) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        when {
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

                            retrying -> {
                                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xF21F2937)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(15.dp),
                                            strokeWidth = 2.dp,
                                            color = Color(0xFFFFB4A8),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text("正在重试第 ${pageIndex + 1} 页…", color = Color.White, style = MaterialTheme.typography.bodySmall)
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
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Button(onClick = { retryCurrentPage() }, enabled = !retrying && rendered != null) {
                                                Text("重试本页")
                                            }
                                            TextButton(onClick = onClose) { Text("关闭") }
                                        }
                                        Text(
                                            text = "只会重新处理这一页，不影响已经译好的其他页。",
                                            color = Color(0x99FFFFFF),
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                }
                            }

                            else -> {
                                if (page?.status == RUN_STATUS_NO_TEXT) {
                                    Surface(shape = RoundedCornerShape(18.dp), color = Color(0xCC1F2937)) {
                                        Text(
                                            text = "本页没有识别到文字（可能只有画面或无字气泡）",
                                            color = Color(0xFFD8DADF),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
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
                                        if (pageIndex > 0) pageIndex--
                                    }
                                    Text(
                                        text = "第 ${pageIndex + 1} / ${rec.pages.size} 页",
                                        color = Color(0xCCFFFFFF),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    ReaderPill("下一页", enabled = pageIndex < rec.pages.size - 1) {
                                        if (pageIndex < rec.pages.size - 1) pageIndex++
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

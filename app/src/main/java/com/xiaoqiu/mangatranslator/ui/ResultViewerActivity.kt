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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_OK
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_TRANSLATION_FAILED
import com.xiaoqiu.mangatranslator.data.RunRecord
import com.xiaoqiu.mangatranslator.overlay.FloatingBallService
import com.xiaoqiu.mangatranslator.render.OverlayItem
import com.xiaoqiu.mangatranslator.render.OverlayLayoutEngine
import com.xiaoqiu.mangatranslator.ui.theme.MangaTransTheme
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.UserFacingException
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ResultViewerActivity : ComponentActivity() {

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
        val runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
        setContent {
            MangaTransTheme {
                ViewerScreen(runId = runId, onClose = { finish() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    companion object {
        private const val EXTRA_RUN_ID = "run_id"

        fun intent(context: Context, runId: String): Intent =
            Intent(context, ResultViewerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_RUN_ID, runId)
            }
    }
}

@Composable
private fun ViewerScreen(runId: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as MangaTransApp
    val scope = rememberCoroutineScope()

    var record by remember { mutableStateOf<RunRecord?>(null) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var showTranslations by remember { mutableStateOf(true) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var retrying by remember { mutableStateOf(false) }
    var retryError by remember { mutableStateOf<String?>(null) }
    var uiVisible by remember { mutableStateOf(true) }
    var selecting by remember { mutableStateOf(false) }
    var supplementing by remember { mutableStateOf(false) }
    var supplementMessage by remember { mutableStateOf<String?>(null) }
    val autoHide = remember { app.settings.resultAutoHide }

    LaunchedEffect(runId) {
        runCatching {
            withContext(Dispatchers.IO) {
                val rec = app.runStore.loadRecord(runId)
                    ?: throw UserFacingException("翻译结果已失效，请重新截屏翻译")
                val bmp = app.runStore.loadFrameBitmap(runId)
                    ?: throw UserFacingException("截图缓存已清理，请重新截屏翻译")
                rec to bmp
            }
        }.onSuccess { (rec, bmp) ->
            record = rec
            bitmap = bmp
        }.onFailure {
            loadError = it.friendlyMessage()
        }
    }

    // 结果页可见时隐藏悬浮球；页面切到后台/关闭时恢复显示
    LifecycleResumeEffect(Unit) {
        FloatingBallService.instance?.setOverlayVisible(false)
        onPauseOrDispose { FloatingBallService.instance?.setOverlayVisible(true) }
    }

    // 退出时释放截图 Bitmap
    DisposableEffect(Unit) {
        onDispose {
            bitmap?.let { runCatching { it.recycle() } }
        }
    }

    val currentRecord = record
    val currentBitmap = bitmap

    BackHandler {
        if (selecting) selecting = false else onClose()
    }

    var items by remember { mutableStateOf<List<OverlayItem>>(emptyList()) }
    LaunchedEffect(currentBitmap, currentRecord) {
        val bmp = currentBitmap
        val rec = currentRecord
        items = if (bmp != null && rec != null) {
            withContext(Dispatchers.Default) {
                OverlayLayoutEngine.compute(bmp, rec.blocks, app.settings.overlayStyle)
            }
        } else {
            emptyList()
        }
    }
    val selectedItem = items.firstOrNull { it.id == selectedId }

    // 自动隐藏按钮：正常结果页、没有选中/框选/补译时，4 秒后隐藏（点空白处可再显示）
    LaunchedEffect(uiVisible, selectedId, selecting, supplementing, showTranslations, autoHide, currentRecord) {
        if (autoHide && uiVisible && selectedId == null && !selecting && !supplementing &&
            currentRecord?.status == RUN_STATUS_OK
        ) {
            delay(4000)
            uiVisible = false
        }
    }
    // 补译提示自动消失
    LaunchedEffect(supplementMessage) {
        if (supplementMessage != null) {
            delay(3600)
            supplementMessage = null
        }
    }

    fun retry() {
        if (retrying) return
        retrying = true
        retryError = null
        scope.launch {
            runCatching { app.pipeline.retryTranslation(runId) }
                .onSuccess { updated ->
                    AppLog.i("Viewer", "retry ok run=$runId")
                    record = updated
                    selectedId = null
                }
                .onFailure {
                    AppLog.e("Viewer", "retry failed run=$runId", it)
                    retryError = it.friendlyMessage()
                }
            retrying = false
        }
    }

    fun supplement(selection: RectF) {
        val bmp = bitmap
        if (bmp == null || supplementing) return
        selecting = false
        supplementing = true
        supplementMessage = null
        uiVisible = true
        scope.launch {
            runCatching { app.pipeline.supplementRegion(runId, bmp, selection) }
                .onSuccess { updated ->
                    AppLog.i("Viewer", "supplement ok run=$runId")
                    record = updated
                    showTranslations = true
                    selectedId = null
                    supplementMessage = "补译完成！"
                }
                .onFailure {
                    AppLog.e("Viewer", "supplement failed run=$runId", it)
                    supplementMessage = "补译失败：${it.friendlyMessage()}"
                }
            supplementing = false
            uiVisible = true
        }
    }

    fun openSettings() {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_NAV, MainActivity.NAV_SETTINGS)
        }
        runCatching { context.startActivity(intent) }
        onClose()
    }

    when {
        loadError != null -> ErrorState(loadError ?: "加载失败", onClose)
        currentBitmap == null || currentRecord == null -> LoadingState()
        else -> {
            val rec = currentRecord!!
            val bmp = currentBitmap!!
            val isTall = bmp.height.toFloat() / bmp.width.toFloat() > 2.0f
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
                                    supplementMessage = null
                                } else {
                                    if (selectedId != null) selectedId = null else uiVisible = !uiVisible
                                }
                            }
                            onSelectionFinished = { sel ->
                                selecting = false
                                supplement(sel)
                            }
                        }
                    },
                    update = { view ->
                        view.setData(bmp, items, selectedId)
                        view.showTranslations = showTranslations
                        view.selectionMode = selecting
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                // 顶部工具条：默认 4 秒后自动隐藏，点空白处可显示/隐藏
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
                            PillButton("取消框选") { selecting = false }
                        } else {
                            PillButton("← 返回", onClose)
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
                                if (rec.status == RUN_STATUS_OK || rec.status == RUN_STATUS_NO_TEXT) {
                                    PillButton("补译") {
                                        selecting = true
                                        selectedId = null
                                        uiVisible = true
                                        supplementMessage = null
                                    }
                                }
                                if (rec.status != RUN_STATUS_NO_TEXT) {
                                    PillButton(if (showTranslations) "看原文" else "看译文") {
                                        showTranslations = !showTranslations
                                        selectedId = null
                                    }
                                }
                            }
                        }
                    }
                }

                // 底部信息区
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
                                    text = "正在重新识别并翻译这块文字…",
                                    color = Color(0xCCFFFFFF),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }

                            supplementMessage != null -> {
                                val msg = supplementMessage ?: ""
                                val keyIssue = msg.contains("API Key") || msg.contains("Key")
                                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xF21F2937)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                    ) {
                                        Text(
                                            text = msg,
                                            color = Color.White,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (keyIssue) {
                                            TextButton(onClick = { openSettings() }) { Text("去设置") }
                                        } else {
                                            TextButton(onClick = { supplementMessage = null }) { Text("好") }
                                        }
                                    }
                                }
                            }

                            rec.status == RUN_STATUS_TRANSLATION_FAILED -> {
                                val errorText = retryError ?: rec.errorMessage ?: "未知错误"
                                val keyIssue = errorText.contains("API Key") || errorText.contains("Key")
                                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xF21F2937)) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            "翻译没有成功：$errorText",
                                            color = Color(0xFFFFDAD2),
                                            style = MaterialTheme.typography.bodyMedium,
                                            textAlign = TextAlign.Center,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            if (keyIssue) {
                                                Button(onClick = { openSettings() }) { Text("去设置填 Key") }
                                            } else {
                                                Button(onClick = { retry() }, enabled = !retrying) {
                                                    if (retrying) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(16.dp),
                                                            strokeWidth = 2.dp,
                                                            color = MaterialTheme.colorScheme.onPrimary,
                                                        )
                                                        Spacer(Modifier.width(8.dp))
                                                        Text("翻译中…")
                                                    } else {
                                                        Text("重试")
                                                    }
                                                }
                                            }
                                            TextButton(onClick = onClose) { Text("关闭") }
                                        }
                                    }
                                }
                            }

                            rec.status == RUN_STATUS_NO_TEXT -> {
                                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xF21F2937)) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            "没有识别到文字。可能是这一页字太小、字体太花，或者页面被防截屏保护了。\n可以点右上角「补译」框选漏掉的文字，或换一张更清晰的图。",
                                            color = Color(0xFFFFDAD2),
                                            style = MaterialTheme.typography.bodyMedium,
                                            textAlign = TextAlign.Center,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        TextButton(onClick = onClose) { Text("关闭") }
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
                                Text(
                                    text = if (isTall) {
                                        "上下拖动浏览 · 双指缩放 · 点空白隐藏/显示按钮 · 点译文块看原文"
                                    } else {
                                        "双指缩放 · 拖动查看 · 点空白隐藏/显示按钮 · 点译文块看原文"
                                    },
                                    color = Color(0x99FFFFFF),
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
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
private fun PillButton(text: String, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = Color(0xCC1F2937)) {
        Text(
            text = text,
            color = Color.White,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun LoadingState() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = Color(0xFFFFB4A8))
            Spacer(Modifier.height(12.dp))
            Text("加载结果中…", color = Color.White)
        }
    }
}

@Composable
private fun ErrorState(message: String, onClose: () -> Unit) {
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

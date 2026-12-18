package com.xiaoqiu.mangatranslator.ui

import android.Manifest
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.data.PipelineStage
import com.xiaoqiu.mangatranslator.overlay.BallServiceState
import com.xiaoqiu.mangatranslator.overlay.FloatingBallService
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.ImageUtils
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import com.xiaoqiu.mangatranslator.web.ChapterExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AppRoot(
    navRequests: Flow<MainNav?>,
    onNavConsumed: () -> Unit,
    sharedImages: Flow<Uri?>,
    onSharedImageConsumed: () -> Unit,
    sharedTexts: Flow<String?>,
    onSharedTextConsumed: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MangaTransApp
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var screenName by rememberSaveable { mutableStateOf(MainNav.HOME.name) }
    val screen = MainNav.entries.firstOrNull { it.name == screenName } ?: MainNav.HOME
    var webPrefill by remember { mutableStateOf<String?>(null) }
    var webUrlDraft by rememberSaveable { mutableStateOf("") }

    var resumeTick by remember { mutableIntStateOf(0) }
    var permissionTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumeTick++
        onPauseOrDispose { }
    }
    val permissions = remember(resumeTick, permissionTick) { snapshotPermissions(context) }
    val apiKeyPresent = remember(resumeTick, permissionTick) { app.settings.apiKey.isNotBlank() }
    val ballRunning by BallServiceState.running.collectAsStateWithLifecycle()

    var processing by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showAboutDialog by remember { mutableStateOf(!app.settings.aboutAcknowledged) }
    var aboutEmailCopied by remember { mutableStateOf(false) }

    fun navigate(target: MainNav) {
        screenName = target.name
    }

    fun startTranslateUri(uri: Uri) {
        if (processing) return
        processing = true
        progressText = "正在读取图片…"
        scope.launch {
            var loaded: Bitmap? = null
            try {
                loaded = withContext(Dispatchers.IO) { ImageUtils.loadBitmapFromUri(context, uri) }
                val bmp = loaded
                val run = app.pipeline.process(
                    bmp,
                    onStage = { stage ->
                        mainHandler.post {
                            progressText = when (stage) {
                                PipelineStage.RECOGNIZING -> "正在识别文字…"
                                PipelineStage.TRANSLATING -> "正在翻译成中文…"
                            }
                        }
                    },
                    onStatus = { text ->
                        mainHandler.post { progressText = text }
                    },
                )
                processing = false
                context.startActivity(ResultViewerActivity.intent(context, run.runId))
            } catch (t: Throwable) {
                AppLog.e("Share", "translate image failed", t)
                processing = false
                errorMessage = t.friendlyMessage()
            } finally {
                loaded?.let { runCatching { it.recycle() } }
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        permissionTick++
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) startTranslateUri(uri)
    }

    LaunchedEffect(Unit) {
        navRequests.filterNotNull().collect { nav ->
            screenName = nav.name
            onNavConsumed()
        }
    }
    LaunchedEffect(Unit) {
        sharedImages.filterNotNull().collect { uri ->
            screenName = MainNav.HOME.name
            startTranslateUri(uri)
            onSharedImageConsumed()
        }
    }
    LaunchedEffect(Unit) {
        sharedTexts.filterNotNull().collect { text ->
            val normalized = ChapterExtractor.normalizeUserInput(text)
            if (normalized != null) {
                webUrlDraft = normalized
                webPrefill = normalized
                screenName = MainNav.WEB.name
            } else {
                errorMessage = "分享的文本里没有网页链接。要翻译图片请直接分享图片给译阅喵。"
            }
            onSharedTextConsumed()
        }
    }

    when (screen) {
        MainNav.HOME -> HomeScreen(
            permissions = permissions,
            apiKeyPresent = apiKeyPresent,
            ballRunning = ballRunning,
            onOpenOnboarding = { navigate(MainNav.ONBOARDING) },
            onOpenSettings = { navigate(MainNav.SETTINGS) },
            onOpenWebChapter = {
                navigate(MainNav.WEB)
            },
            onPickImage = {
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onStartBall = {
                if (!permissions.overlay) {
                    openOverlaySettings(context)
                    errorMessage = "请先允许「显示在其他应用上层」，回来后再启动悬浮球"
                } else {
                    runCatching { FloatingBallService.start(context) }
                        .onFailure { errorMessage = "启动悬浮球失败：${it.friendlyMessage()}" }
                }
            },
            onStopBall = {
                runCatching { FloatingBallService.stop(context) }
                    .onFailure { errorMessage = "停止悬浮球失败：${it.friendlyMessage()}" }
            },
        )

        MainNav.ONBOARDING -> OnboardingScreen(
            permissions = permissions,
            onBack = { navigate(MainNav.HOME) },
            onDone = {
                app.settings.onboardingDone = true
                navigate(MainNav.HOME)
            },
            onRequestNotification = {
                if (permissions.notifications) {
                    openNotificationSettings(context)
                } else {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
        )

        MainNav.SETTINGS -> SettingsScreen(onBack = { navigate(MainNav.HOME) })

        MainNav.WEB -> WebChapterScreen(
            initialUrl = webPrefill,
            urlDraft = webUrlDraft,
            onUrlDraftChange = { webUrlDraft = it },
            apiKeyPresent = apiKeyPresent,
            onPrefillConsumed = { webPrefill = null },
            onBack = { navigate(MainNav.HOME) },
            onOpenSettings = { navigate(MainNav.SETTINGS) },
            onOpenReader = { chapterId, notice ->
                runCatching { context.startActivity(ChapterReaderActivity.intent(context, chapterId, notice)) }
                    .onFailure { errorMessage = "打开阅读页失败：${it.friendlyMessage()}" }
            },
        )
    }

    if (processing) {
        ProcessingDialog(progressText)
    }

    errorMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text("出了点小问题") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { errorMessage = null }) { Text("知道了") }
            },
        )
    }

    // 首次启动（v1.1.0 起）的开发者/反倒卖声明，确认一次后不再打扰
    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = {
                app.settings.aboutAcknowledged = true
                showAboutDialog = false
            },
            title = { Text("关于「${AboutInfo.APP_NAME}」") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("开发者：${AboutInfo.AUTHOR}", style = MaterialTheme.typography.bodyMedium)
                    Text("AI 协作：${AboutInfo.AI_NAME}", style = MaterialTheme.typography.bodyMedium)
                    Text("联系邮箱：${AboutInfo.EMAIL}", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = AboutInfo.ANTI_RESALE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = AboutInfo.PRIVACY,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    app.settings.aboutAcknowledged = true
                    showAboutDialog = false
                }) { Text("我知道了") }
            },
            dismissButton = {
                TextButton(onClick = {
                    AboutInfo.copyEmail(context)
                    aboutEmailCopied = true
                }) { Text(if (aboutEmailCopied) "邮箱已复制" else "复制邮箱") }
            },
        )
    }
}

@Composable
private fun ProcessingDialog(text: String) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.padding(26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (text.isBlank()) "正在处理…" else "$text\n请稍候…",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

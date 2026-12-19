package com.xiaoqiu.mangatranslator.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.data.OverlayStyle
import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as MangaTransApp
    val scope = rememberCoroutineScope()

    var apiKey by remember { mutableStateOf(app.settings.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(app.settings.baseUrl) }
    var model by remember { mutableStateOf(app.settings.model) }
    var sourceLanguage by remember { mutableStateOf(app.settings.sourceLanguage) }
    var overlayStyle by remember { mutableStateOf(app.settings.overlayStyle) }
    var ocrHighQuality by remember { mutableStateOf(app.settings.ocrHighQuality) }
    var resultAutoHide by remember { mutableStateOf(app.settings.resultAutoHide) }
    var ballAutoFade by remember { mutableStateOf(app.settings.ballAutoFade) }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var emailCopied by remember { mutableStateOf(false) }

    fun persist(): Boolean = try {
        app.settings.apiKey = apiKey
        app.settings.baseUrl = baseUrl
        app.settings.model = model
        app.settings.sourceLanguage = sourceLanguage
        app.settings.overlayStyle = overlayStyle
        app.settings.ocrHighQuality = ocrHighQuality
        app.settings.resultAutoHide = resultAutoHide
        app.settings.ballAutoFade = ballAutoFade
        true
    } catch (t: Throwable) {
        message = "保存失败：${t.friendlyMessage()}"
        false
    }

    fun startTest() {
        if (testing) return
        if (!persist()) return
        if (apiKey.isBlank()) {
            message = "先填 API Key 再测试连接"
            return
        }
        testing = true
        message = null
        scope.launch {
            val result = runCatching { app.translator.testConnection() }
            testing = false
            message = result.fold(
                onSuccess = { "连接成功：「こんにちは」→「$it」" },
                onFailure = { "连接失败：${it.friendlyMessage()}" },
            )
        }
    }

    BackHandler { onBack() }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("← 返回") }
                Spacer(Modifier.width(2.dp))
                Text("设置", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }

            SectionCard("DeepSeek 翻译") {
                Text(
                    text = "填写你自己的 DeepSeek API Key。翻译时只有识别出的文字会发送到 DeepSeek，截图不会上传；Key 用系统密钥库加密保存在本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = {
                        apiKey = it
                        message = null
                    },
                    label = { Text("API Key") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { showKey = !showKey }) {
                    Text(if (showKey) "隐藏 Key" else "显示 Key")
                }
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = {
                        baseUrl = it
                        message = null
                    },
                    label = { Text("Base URL") },
                    singleLine = true,
                    supportingText = { Text("默认 https://api.deepseek.com，也支持其他 OpenAI 兼容地址") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = {
                        model = it
                        message = null
                    },
                    label = { Text("模型") },
                    singleLine = true,
                    supportingText = { Text("默认 deepseek-chat") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            if (persist()) message = "已保存"
                        },
                        enabled = !testing,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("保存")
                    }
                    OutlinedButton(
                        onClick = { startTest() },
                        enabled = !testing,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (testing) "测试中…" else "测试连接")
                    }
                }
            }

            SectionCard("识别与显示") {
                Text(
                    text = "漫画原文语言",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SourceLanguage.entries.forEach { lang ->
                        ChoiceChip(
                            label = lang.label,
                            selected = sourceLanguage == lang,
                            onClick = {
                                sourceLanguage = lang
                                message = null
                            },
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "译文覆盖样式",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OverlayStyle.entries.forEach { style ->
                        ChoiceChip(
                            label = style.label,
                            selected = overlayStyle == style,
                            onClick = {
                                overlayStyle = style
                                message = null
                            },
                        )
                    }
                }
                Text(
                    text = "OCR 在本机离线识别（日语 / 英语），只有翻译需要联网。改动会在下一次翻译时生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(2.dp))
                ToggleRow(
                    title = "精细识别（小字更准，长图更慢）",
                    subtitle = "识别前把画面放大 1.4 倍，长图自动分段识别；关掉会快一些",
                    checked = ocrHighQuality,
                    onCheckedChange = {
                        ocrHighQuality = it
                        app.settings.ocrHighQuality = it
                        message = "已保存"
                    },
                )
                ToggleRow(
                    title = "结果页按钮 4 秒自动隐藏",
                    subtitle = "挡住译文时点一下空白就会收起来，再点一下显示",
                    checked = resultAutoHide,
                    onCheckedChange = {
                        resultAutoHide = it
                        app.settings.resultAutoHide = it
                        message = "已保存"
                    },
                )
                ToggleRow(
                    title = "悬浮球闲置自动变淡",
                    subtitle = "3.5 秒不碰它变成半透明，点一下恢复；拖动位置不受影响",
                    checked = ballAutoFade,
                    onCheckedChange = {
                        ballAutoFade = it
                        app.settings.ballAutoFade = it
                        message = "已保存"
                    },
                )
                Text(
                    text = "长图：① 长按悬浮球，自动向下滚动采集并整张翻译（最多约 10 屏 / 14000px）；② 系统长截屏/长图从「相册/长图翻译」或分享给「译阅喵」进入。结果页可上下滑动查看。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard("缓存与隐私") {
                Text(
                    text = "截图与单屏翻译结果保存在应用缓存目录（最多保留最近 12 条）；网页整话的图片与进度保存在应用私有存储（不是系统缓存），已译完的整话保留最近 4 话，未完成的进度会保留到清空缓存，方便之后补翻；均不参与系统备份，清空后不影响设置与 Key，也不会删除已经下载到相册或 Download 的译文图片/ZIP。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            runCatching { app.chapterManager.cancel() }
                            withContext(Dispatchers.IO) {
                                runCatching { app.runStore.clear() }
                                runCatching { app.chapterStore.clear() }
                            }
                            message = "已清空截图、整话图片与结果缓存"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("清空截图、整话与结果缓存")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val text = withContext(Dispatchers.IO) { AppLog.tailLines(120) }
                            runCatching {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard?.setPrimaryClip(
                                    ClipData.newPlainText("译阅喵诊断日志", text.ifBlank { "（暂无日志）" }),
                                )
                            }
                            message = "已复制最近诊断日志，粘贴发给妹妹就能帮上忙啦"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("复制最近诊断日志")
                }
            }

            SectionCard("关于") {
                Text(
                    "${AboutInfo.APP_NAME}（${AboutInfo.APP_NAME_EN}）v${AboutInfo.VERSION}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "开发者：${AboutInfo.AUTHOR}\nAI 协作：${AboutInfo.AI_NAME}\n联系邮箱：${AboutInfo.EMAIL}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = AboutInfo.ANTI_RESALE,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFFDAD2),
                )
                Text(
                    text = "安卓屏幕悬浮漫画翻译工具：网页整话后台边译边看、补翻、下载译文（不剧透）/ 悬浮球截屏翻译 / 相册与长图整张翻译 / 框选补译 / 原文译文对照。\n" + AboutInfo.PRIVACY,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        AboutInfo.copyEmail(context)
                        emailCopied = true
                        message = "邮箱已复制：${AboutInfo.EMAIL}"
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (emailCopied) "邮箱已复制" else "复制联系邮箱")
                }
            }

            if (message != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = message ?: "",
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = label,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

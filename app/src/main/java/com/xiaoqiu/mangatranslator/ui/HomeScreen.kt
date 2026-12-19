package com.xiaoqiu.mangatranslator.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xiaoqiu.mangatranslator.R

@Composable
fun HomeScreen(
    permissions: PermissionSnapshot,
    apiKeyPresent: Boolean,
    ballRunning: Boolean,
    onOpenOnboarding: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWebChapter: () -> Unit,
    onPickImage: () -> Unit,
    onStartBall: () -> Unit,
    onStopBall: () -> Unit,
) {
    val missingCore = !permissions.overlay || !permissions.accessibility
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_brand_logo),
                    contentDescription = "译阅喵图标",
                    modifier = Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(18.dp)),
                )
                Column {
                    Text(
                        text = "译阅喵",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "MiaoTranslate",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Column {
                Text(
                    text = "网页整话后台边译边看、可补翻可下载；也可以点悬浮球翻当前屏、长按滚屏翻长图",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            // 网页整话模式（新）：贴链接后台取图，不先把原图滚给用户看
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "网页整话翻译 · 边译边看 · 后台翻译",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "贴入链接加入后台翻译队列：前几页译好就能从第 1 页开始看，切去做别的事也会继续；漏译可框选补译、失败页可批量补翻，译好可下载到相册或打包 ZIP。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Button(
                        onClick = onOpenWebChapter,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("打开网页整话模式")
                    }
                }
            }

            // 状态卡片
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (ballRunning) "悬浮球运行中" else "悬浮球还没启动",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (ballRunning) "切到漫画页面，点一下悬浮球就能翻译" else "开好权限后启动，它会一直浮在屏幕上",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (ballRunning) Color(0xFF6FCF97) else Color(0xFF8E9097)),
                        )
                    }
                    PermissionRow("悬浮窗权限", permissions.overlay)
                    PermissionRow("无障碍截屏", permissions.accessibility)
                    PermissionRow("通知权限", permissions.notifications)
                    when {
                        missingCore -> Button(onClick = onOpenOnboarding, modifier = Modifier.fillMaxWidth()) {
                            Text("去完成权限引导")
                        }

                        ballRunning -> OutlinedButton(onClick = onStopBall, modifier = Modifier.fillMaxWidth()) {
                            Text("停止悬浮球")
                        }

                        else -> Button(onClick = onStartBall, modifier = Modifier.fillMaxWidth()) {
                            Text("启动悬浮球")
                        }
                    }
                    TextButton(
                        onClick = onOpenOnboarding,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("查看权限引导与 vivo 后台保活设置 →")
                    }
                }
            }

            if (!apiKeyPresent) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "还没填 DeepSeek API Key，翻译前先填一下～",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenSettings) { Text("去设置") }
                    }
                }
            }

            // 次要入口
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(onClick = onPickImage, modifier = Modifier.weight(1f)) {
                    Text("相册/长图翻译")
                }
                OutlinedButton(onClick = onOpenSettings, modifier = Modifier.weight(1f)) {
                    Text("设置")
                }
            }

            // 使用说明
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
                        text = "怎么用",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    StepRow("1", "完成权限引导，点「启动悬浮球」")
                    StepRow("2", "打开漫画网页或漫画 App，翻到想看的这一页")
                    StepRow("3", "点一下悬浮球 → 等几秒 → 看译文盖在原文上的结果页")
                    StepRow("4", "看完点「返回」，回到原来的页面继续翻页")
                    StepRow("5", "长图·方式一：长按悬浮球 → 自动向下滚动采集并整张翻译（到页底/上限会自动停）")
                    StepRow("6", "长图·方式二：系统长截屏或保存长图 → 点「相册/长图翻译」或分享给「译阅喵」")
                    StepRow("7", "网页整话·不剧透：点上面「网页整话翻译」→ 贴章节链接加入后台翻译；前几页译好会自动打开阅读页边译边看，需要登录的网页用「用内置浏览器取图」")
                    Text(
                        text = "结果页按钮 4 秒后会自动隐藏（点空白处可显示/隐藏），不再挡住译文；点译文块可看原文；漏译的小字/艺术字可以点右上角「补译」框选。悬浮球闲置会变淡，点一下恢复。\n网页整话阅读页同样支持右上角「补译」框选、底部「补翻未完成页」批量补齐失败/未完成页、右上角「下载」保存译文图片或 ZIP；后台翻译时状态栏通知可看进度/暂停。\n遇到黑屏说明该页面禁止截屏，请改用浏览器网页版或相册/分享。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = "截图、网页整话取到的图片与翻译结果只保存在本机，不会上传；只有 OCR 识别出的文字会发给 DeepSeek 翻译。翻译结果仅供个人阅读，请支持正版。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "由 ${AboutInfo.AUTHOR} 与 ${AboutInfo.AI_NAME} 共同制作 · 免费分享，请勿倒卖\n联系：${AboutInfo.EMAIL}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (granted) Color(0xFF6FCF97) else Color(0xFFFFB4A8)),
        )
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            text = if (granted) "已开启" else "未开启",
            style = MaterialTheme.typography.labelMedium,
            color = if (granted) Color(0xFF6FCF97) else Color(0xFFFFB4A8),
        )
    }
}

@Composable
private fun StepRow(index: String, text: String) {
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

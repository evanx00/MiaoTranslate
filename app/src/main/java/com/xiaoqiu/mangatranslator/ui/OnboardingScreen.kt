package com.xiaoqiu.mangatranslator.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun OnboardingScreen(
    permissions: PermissionSnapshot,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onRequestNotification: () -> Unit,
) {
    val context = LocalContext.current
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
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDone) { Text("完成") }
            }

            Column {
                Text(
                    text = "权限引导",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "按顺序开好下面几项，悬浮球才能截屏并翻译。开完回到这个页面，状态会自动刷新。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            PermissionCard(
                number = "1",
                title = "悬浮窗权限",
                description = "让悬浮球能显示在其他 App 上面。",
                granted = permissions.overlay,
                actionLabel = "去开启悬浮窗权限",
                onAction = { openOverlaySettings(context) },
            )

            PermissionCard(
                number = "2",
                title = "无障碍截屏",
                description = "给译阅喵截取屏幕的能力。在系统无障碍设置里找到「译阅喵」并打开开关（vivo 一般在「已下载的服务」或「已安装的服务」里），弹出系统提示时点允许。",
                granted = permissions.accessibility,
                actionLabel = "去开启无障碍截屏",
                onAction = { openAccessibilitySettings(context) },
            )

            PermissionCard(
                number = "3",
                title = "通知权限",
                description = "显示「悬浮球运行中」的常驻通知，方便随时停止悬浮球。不开也不影响翻译，但建议开启。",
                granted = permissions.notifications,
                actionLabel = "开启通知",
                onAction = onRequestNotification,
            )

            // 第 4 步：vivo 后台保活引导（不是必须，但强烈建议）
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "4",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "后台保活（vivo / iQOO 建议做）",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "OriginOS 后台管理比较积极，建议顺手做这三步，悬浮球更不容易被系统清掉：\n" +
                            "① 设置 → 电池 → 后台耗电管理 → 找到「译阅喵」→ 允许后台高耗电\n" +
                            "② i管家 → 应用管理 → 自启动 → 允许「译阅喵」\n" +
                            "③ 多任务界面里给「译阅喵」的卡片加锁\n" +
                            "不做也不影响使用；如果悬浮球过一会儿消失了，回 App 重新点「启动悬浮球」即可。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { openAppDetailsSettings(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("打开「译阅喵」的应用详情")
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "隐私说明：截图、网页整话取到的图片与翻译结果只保存在本机，不会上传；只有 OCR 识别出的文字会发送到 DeepSeek 用于翻译。API Key 用系统密钥库加密保存在本机。翻译结果仅供个人阅读，请支持正版漫画。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            }

            Button(
                onClick = onDone,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text("完成，开始使用", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PermissionCard(
    number: String,
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = number,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (granted) "已开启 ✓" else "未开启",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (granted) Color(0xFF6FCF97) else Color(0xFFFFB4A8),
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!granted) {
                Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) {
                    Text(actionLabel)
                }
            }
        }
    }
}

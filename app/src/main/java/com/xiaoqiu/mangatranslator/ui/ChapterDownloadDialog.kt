package com.xiaoqiu.mangatranslator.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xiaoqiu.mangatranslator.MangaTransApp
import com.xiaoqiu.mangatranslator.data.ChapterRecord
import com.xiaoqiu.mangatranslator.export.ChapterExportResult
import com.xiaoqiu.mangatranslator.export.ExportKind
import com.xiaoqiu.mangatranslator.export.ExportNaming
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import com.xiaoqiu.mangatranslator.web.ChapterTaskStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 阅读页「下载」弹窗：把已译好的页离线合成为译文图片，保存到相册或打包 ZIP 到 Download。
 * 导出都是 MediaStore 写入（Android 10+ 无需存储权限），完成后显示保存位置；支持中途取消并清理不完整文件。
 */
@Composable
fun ChapterDownloadDialog(
    chapterId: String,
    record: ChapterRecord,
    activeTask: ChapterTaskStatus?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MangaTransApp
    val exporter = app.chapterExporter
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var busyKind by remember { mutableStateOf<ExportKind?>(null) }
    var progressDone by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<ChapterExportResult?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    val busy = busyKind != null

    DisposableEffect(Unit) {
        onDispose { exportJob?.cancel() }
    }

    val total = record.pages.size
    val readyCount = ExportNaming.readyForExport(record.pages).size
    val translating = activeTask == ChapterTaskStatus.RUNNING || activeTask == ChapterTaskStatus.QUEUED

    fun startExport(kind: ExportKind) {
        if (busyKind != null) return
        busyKind = kind
        result = null
        message = null
        progressDone = 0
        progressTotal = readyCount
        val job = scope.launch {
            try {
                val onProgress: (Int, Int) -> Unit = { done, count ->
                    mainHandler.post {
                        progressDone = done
                        progressTotal = count
                    }
                }
                val exported = if (kind == ExportKind.IMAGES) {
                    exporter.exportImages(chapterId, onProgress)
                } else {
                    exporter.exportZip(chapterId, onProgress)
                }
                result = exported
                message = null
            } catch (ce: CancellationException) {
                message = "已取消导出，没有留下不完整的文件"
            } catch (t: Throwable) {
                message = "下载失败：${t.friendlyMessage()}"
            } finally {
                busyKind = null
                exportJob = null
            }
        }
        exportJob = job
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = when {
                        result != null -> "下载完成"
                        busyKind != null -> if (busyKind == ExportKind.ZIP) "正在打包 ZIP…" else "正在保存译文图片…"
                        else -> "下载本话译文"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )

                val exported = result
                val kind = busyKind
                when {
                    exported != null -> {
                        Text(
                            text = if (exported.kind == ExportKind.IMAGES) {
                                "已把 ${exported.pageCount} 页译文图片保存到相册～"
                            } else {
                                "已把 ${exported.pageCount} 页译文打包成 ZIP 下载完成～"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "保存位置",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = exported.location,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = if (exported.kind == ExportKind.IMAGES) {
                                "可在系统相册或文件管理里查看；图片已合成为译文版本，原图不会被改动。重复下载会自动加序号，不覆盖旧文件。"
                            } else {
                                "可在系统「文件管理 → Download → 译阅喵」里找到；解压后是一话按页码排列的译文图片和说明。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { result = null; message = null }) { Text("再下载一份") }
                            Spacer(Modifier.height(1.dp))
                            Button(onClick = onDismiss) { Text("完成") }
                        }
                    }

                    kind != null -> {
                        val fraction = if (progressTotal > 0) {
                            (progressDone.toFloat() / progressTotal.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        if (progressTotal > 0) {
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                            Text(
                                text = "已导出 $progressDone / $progressTotal 页",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            text = if (kind == ExportKind.IMAGES) {
                                "正在把原页与译文离线合成全分辨率 JPG，逐页保存到相册 Pictures/译阅喵/…"
                            } else {
                                "正在逐页合成译文图片并写入 Download/译阅喵/…，页数多时请稍等片刻。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { exportJob?.cancel() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("取消导出")
                        }
                    }

                    else -> {
                        Text(
                            text = "本话共 $total 页，已译好 $readyCount 页。只导出已译好的页（含确认无字的页）；还没译好或失败的页不会下载，也不会用原文充数。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (readyCount < total) {
                            Text(
                                text = if (translating) {
                                    "还有 ${total - readyCount} 页正在后台翻译：可以先下载已译好的部分，全部译完后再来下载完整版。"
                                } else {
                                    "还有 ${total - readyCount} 页未译好：可以先下载已译好的部分，之后到本机整话里补翻，全部译完再下载完整版。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        message?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (msg.startsWith("下载失败")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                        }
                        Button(
                            onClick = { startExport(ExportKind.IMAGES) },
                            enabled = readyCount > 0,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("保存译文图片到相册")
                        }
                        Text(
                            text = "逐页 JPG 保存到 Pictures/译阅喵/${ExportNaming.safeTitle(record.title)}/，可在相册里直接看",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { startExport(ExportKind.ZIP) },
                            enabled = readyCount > 0,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("打包成 ZIP 下载")
                        }
                        Text(
                            text = "一个 ZIP 保存到 Download/译阅喵/，每个文件自动编号，解压后按页码阅读；方便传输、备份",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (readyCount == 0) {
                            Text(
                                text = "还没有译好的页：等第一页译好后再来下载（当前第 1 页还在处理中）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = onDismiss) { Text("关闭") }
                        }
                    }
                }
            }
        }
    }
}

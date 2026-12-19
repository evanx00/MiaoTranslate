package com.xiaoqiu.mangatranslator.web

import android.content.Context
import android.graphics.RectF
import com.xiaoqiu.mangatranslator.data.ChapterPage
import com.xiaoqiu.mangatranslator.data.ChapterRecord
import com.xiaoqiu.mangatranslator.data.ChapterStore
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_FAILED
import com.xiaoqiu.mangatranslator.data.PAGE_STATUS_PENDING
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_NO_TEXT
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_OK
import com.xiaoqiu.mangatranslator.data.RUN_STATUS_TRANSLATION_FAILED
import com.xiaoqiu.mangatranslator.data.RunBlock
import com.xiaoqiu.mangatranslator.data.SettingsStore
import com.xiaoqiu.mangatranslator.data.SourceLanguage
import com.xiaoqiu.mangatranslator.ocr.OcrEngine
import com.xiaoqiu.mangatranslator.ocr.TextBlock
import com.xiaoqiu.mangatranslator.pipeline.RegionSupplementer
import com.xiaoqiu.mangatranslator.translate.Translator
import com.xiaoqiu.mangatranslator.util.AppLog
import com.xiaoqiu.mangatranslator.util.MissingApiKeyException
import com.xiaoqiu.mangatranslator.util.UserFacingException
import com.xiaoqiu.mangatranslator.util.friendlyMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.Locale
import java.util.UUID

/** 单话最多页数：支持 200～300 页的长章节（含重试/续翻余量）。 */
const val MAX_CHAPTER_PAGES = 500
private const val MAX_CANDIDATE_SCAN = 1200
private const val KEEP_CHAPTERS = 4

sealed interface ChapterJobState {
    data object Idle : ChapterJobState
    data class Working(
        val message: String,
        val current: Int = 0,
        val total: Int = 0,
        val taskId: String? = null,
        val chapterId: String? = null,
        val title: String? = null,
        val readyPages: Int = 0,
        val pageCount: Int = 0,
        val queued: Int = 0,
    ) : ChapterJobState

    data class Done(
        val chapterId: String,
        val title: String,
        val pageCount: Int,
        val notice: String? = null,
        val taskId: String? = null,
        val readyPages: Int = pageCount,
        val failedPages: Int = 0,
    ) : ChapterJobState

    data class Error(
        val message: String,
        val taskId: String? = null,
        val chapterId: String? = null,
        val title: String? = null,
    ) : ChapterJobState
}

private data class ImportOutcome(
    val chapterId: String,
    val title: String,
    val pageCount: Int,
    val notice: String?,
    val readyPages: Int = pageCount,
    val failedPages: Int = 0,
)

private data class PageOcr(
    val blocks: List<TextBlock>? = null,
    val failure: String? = null,
)

/** 后台任务请求：保存在内存里，失败后可以原样重试（含内置浏览器取图的 Cookie/UA）。 */
private sealed interface ChapterRequest {
    data class FromUrl(val url: String) : ChapterRequest
    data class FromCandidates(
        val images: List<String>,
        val pageUrl: String,
        val title: String?,
        val cookies: Map<String, String?>,
        val userAgent: String?,
    ) : ChapterRequest

    data class Resume(val chapterId: String) : ChapterRequest
}

private data class QueuedWork(
    val taskId: String,
    val request: ChapterRequest,
    val titleHint: String = "",
    val sourceLabel: String = "",
)

/**
 * 网页整话模式的总调度（Application 级单例 + 前台服务保活）：
 *
 * 1. 可连续加入多话：单 worker 按加入顺序逐话处理，其余排队；切到别的 App / 回首页 / 锁屏都会继续；
 * 2. 同一链接如果本地已有记录就复用：已取好的图片不重下、已译好的页不重译，只补未完成的页；
 * 3. **流式管线**：逐张取图 → 立刻 OCR → 每满一小批（≤4 页/60 块/5000 字）就翻译并落盘；
 *    第一小批译好时发出 [readerRequest]，阅读页可以从第 1 页开始边译边看，后面的页译好会实时出现；
 * 4. 每条记录更新都走 [ChapterStore.updateRecord]（读最新→只改指定页→写回），
 *    阅读页同时「重试本页 / 框选补译」不会与后台翻译互相覆盖；
 * 5. 「补翻未完成页」= 对本地章节再跑一次同一条流式管线（只处理未完成/失败的页，不重新取图/不重译已完成页）。
 *
 * 阅读页只读取当前页的位图，绝不会提前把后面的原图展示出来。
 */
class ChapterManager(
    context: Context,
    private val settings: SettingsStore,
    private val store: ChapterStore,
    private val ocrEngine: OcrEngine,
    private val translator: Translator,
    private val scope: CoroutineScope,
) {

    private val appContext: Context = context.applicationContext
    private val fetcher = ChapterFetcher()

    private val _state = MutableStateFlow<ChapterJobState>(ChapterJobState.Idle)
    val state: StateFlow<ChapterJobState> = _state.asStateFlow()

    private val _tasks = MutableStateFlow<List<ChapterTask>>(emptyList())

    /** 本次运行期间的后台任务列表（排队/进行中/已完成/中断），供网页整话页展示与操作。 */
    val tasks: StateFlow<List<ChapterTask>> = _tasks.asStateFlow()

    private val _readerRequest = MutableStateFlow<ChapterReaderRequest?>(null)

    /** 「边译边看」请求：某话第一次有译好的页时发出一次，网页整话页消费后清空。 */
    val readerRequest: StateFlow<ChapterReaderRequest?> = _readerRequest.asStateFlow()

    private val _revision = MutableStateFlow(0)

    /** 本地整话记录每发生一次变化（新增页、OCR 完成、译完一批、重试/补译）就 +1，供页面实时刷新。 */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val queueLock = Any()
    private val taskLock = Any()
    private val pending = ArrayDeque<QueuedWork>()
    private var workerJob: Job? = null
    private var activeTaskId: String? = null
    private var activeJob: Job? = null
    private val requestByTask = HashMap<String, ChapterRequest>()
    private var idCounter = 0

    // ---------------------------------------------------------------------
    // 对外操作：加入队列 / 暂停 / 重试 / 阅读请求
    // ---------------------------------------------------------------------

    /** 直接贴网页链接：加入后台翻译队列（同一链接已在队列/进行中时返回 false）。 */
    fun startFromUrl(rawUrl: String): Boolean {
        val url = ChapterExtractor.normalizeUserInput(rawUrl)
        if (url == null) {
            failNow("链接格式不对，请贴完整的漫画章节网页链接（以 http:// 或 https:// 开头）")
            return false
        }
        if (isUrlActive(url)) return false
        return submit(ChapterRequest.FromUrl(url), sourceLabel = url)
    }

    /**
     * 内置浏览器取图：使用 WebView 当前登录态和提取到的图片地址列表。
     * cookieProvider 按每张图片自己的 URL 返回 Cookie（浏览器同源规则），不把章节页 Cookie 发给第三方图床。
     */
    fun startFromCandidates(
        images: List<String>,
        pageUrl: String,
        title: String?,
        cookieProvider: ((String) -> String?)?,
        userAgent: String?,
    ): Boolean {
        val base = pageUrl.trim()
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            failNow("网页地址无效，请重新用内置浏览器打开后再取图")
            return false
        }
        val clean = images.mapNotNull { ChapterExtractor.normalizeUrl(it, base) }.distinct()
        if (clean.isEmpty()) {
            failNow("没有提取到可用的图片链接，请回到内置浏览器重新提取")
            return false
        }
        if (isUrlActive(base)) return false
        val cleanTitle = title?.trim().orEmpty().take(80).ifBlank { hostOf(base) }
        val cookies = HashMap<String, String?>()
        for (image in clean) {
            cookies[image] = runCatching { cookieProvider?.invoke(image) }.getOrNull()
        }
        return submit(
            ChapterRequest.FromCandidates(clean, base, cleanTitle, cookies, userAgent),
            titleHint = cleanTitle,
            sourceLabel = base,
        )
    }

    /**
     * 补翻本地章节：只处理还没译好的页（待识别/待翻译/失败页），已译好的页不重发；
     * 不重新打开网页、也不重下已经保存好的页图。同一话已经在后台任务里时返回 false。
     */
    fun resumeChapter(chapterId: String): Boolean {
        if (_tasks.value.any { it.chapterId == chapterId && (it.status == ChapterTaskStatus.QUEUED || it.status == ChapterTaskStatus.RUNNING) }) {
            return false
        }
        val record = store.loadRecord(chapterId) ?: return false
        if (record.pages.isEmpty()) return false
        val title = record.title.ifBlank { hostOf(record.sourceUrl) }
        return submit(
            ChapterRequest.Resume(chapterId),
            titleHint = title,
            sourceLabel = record.requestedUrl ?: record.sourceUrl,
            chapterIdHint = chapterId,
        )
    }

    /** 暂停正在处理的这一条任务（进度保留）；若是排队中的任务则直接移出队列。 */
    fun pauseTask(taskId: String) {
        val jobToCancel: Job?
        synchronized(queueLock) {
            pending.removeAll { it.taskId == taskId }
            val wasActive = activeTaskId == taskId
            jobToCancel = if (wasActive) activeJob else null
            requestByTask.remove(taskId)
        }
        synchronized(taskLock) {
            _tasks.value = _tasks.value.filterNot { it.taskId == taskId }
        }
        if (jobToCancel != null) {
            _state.value = ChapterJobState.Idle
            jobToCancel.cancel()
        }
    }

    /** 暂停全部：取消当前任务并清空排队（所有已取到/识别/译好的进度都会保留，可在本地整话里补翻）。 */
    fun pauseAll() {
        val jobToCancel: Job?
        synchronized(queueLock) {
            pending.clear()
            jobToCancel = activeJob
            val keepIds = _tasks.value.filter { it.status == ChapterTaskStatus.DONE || it.status == ChapterTaskStatus.FAILED }
                .map { it.taskId }.toSet()
            requestByTask.keys.retainAll(keepIds)
        }
        synchronized(taskLock) {
            _tasks.value = _tasks.value.filter { it.status == ChapterTaskStatus.DONE || it.status == ChapterTaskStatus.FAILED }
        }
        _state.value = ChapterJobState.Idle
        jobToCancel?.cancel()
    }

    /** 兼容旧调用（清空缓存前取消整话任务）：等同暂停全部并保留已完成的列表行。 */
    fun cancel() = pauseAll()

    /** 重试一条失败的后台任务（沿用原来的请求：链接 / 内置浏览器候选与登录态 / 补翻章节）。 */
    fun retryTask(taskId: String): Boolean {
        val task = _tasks.value.firstOrNull { it.taskId == taskId && it.status == ChapterTaskStatus.FAILED } ?: return false
        val request = synchronized(queueLock) { requestByTask.remove(taskId) } ?: return false
        synchronized(taskLock) { _tasks.value = _tasks.value.filterNot { it.taskId == taskId } }
        val label = task.sourceLabel.ifBlank {
            when (request) {
                is ChapterRequest.FromUrl -> request.url
                is ChapterRequest.FromCandidates -> request.pageUrl
                is ChapterRequest.Resume -> ""
            }
        }
        val newTaskId = newTaskId()
        val work = QueuedWork(newTaskId, request, task.title, label)
        synchronized(queueLock) {
            pending.addLast(work)
            requestByTask[newTaskId] = request
        }
        addTaskRow(
            ChapterTask(
                taskId = newTaskId,
                chapterId = if (request is ChapterRequest.Resume) request.chapterId else task.chapterId,
                title = task.title,
                sourceLabel = label,
                status = ChapterTaskStatus.QUEUED,
                message = "排队等待中…",
            ),
        )
        ChapterTranslationService.start(appContext)
        ensureWorker()
        return true
    }

    /** 移除一条已完成/已中断的任务记录（不影响本机保存的整话）。 */
    fun dismissTask(taskId: String) {
        var removed = false
        synchronized(taskLock) {
            val current = _tasks.value
            val target = current.firstOrNull { it.taskId == taskId }
            if (target != null && target.status != ChapterTaskStatus.RUNNING && target.status != ChapterTaskStatus.QUEUED) {
                _tasks.value = current.filterNot { it.taskId == taskId }
                removed = true
            }
        }
        if (removed) {
            synchronized(queueLock) { requestByTask.remove(taskId) }
            if (_state.value is ChapterJobState.Done || _state.value is ChapterJobState.Error) {
                _state.value = ChapterJobState.Idle
            }
        }
    }

    /** 清除已完成/已中断的任务行；进行中与排队中的任务不受影响。 */
    fun clearFinished() {
        val removedIds: List<String>
        synchronized(taskLock) {
            val current = _tasks.value
            removedIds = current.filter { it.status == ChapterTaskStatus.DONE || it.status == ChapterTaskStatus.FAILED }.map { it.taskId }
            _tasks.value = current.filter { it.status == ChapterTaskStatus.QUEUED || it.status == ChapterTaskStatus.RUNNING }
        }
        if (removedIds.isNotEmpty()) {
            synchronized(queueLock) { removedIds.forEach { requestByTask.remove(it) } }
            if (_state.value is ChapterJobState.Done || _state.value is ChapterJobState.Error) {
                _state.value = ChapterJobState.Idle
            }
        }
    }

    /** 网页整话页已经打开过这次「边译边看」请求，消费掉避免返回时重复弹进阅读页。 */
    fun consumeReaderRequest(taskId: String) {
        _readerRequest.update { current -> if (current?.taskId == taskId) null else current }
    }

    /** 阅读页已经从通知/本机整话直接打开某一话时，把这一话还没消费的「边译边看」请求一并清掉，避免回整话页又弹一次。 */
    fun consumeReaderRequestForChapter(chapterId: String) {
        _readerRequest.update { current -> if (current?.chapterId == chapterId) null else current }
    }

    // ---------------------------------------------------------------------
    // 阅读页操作：重试本页 / 框选补译（与后台流式翻译并发安全，只更新指定页，不覆盖其它页）
    // ---------------------------------------------------------------------

    /**
     * 阅读页「重试本页」：
     * - 这一页之前译失败但识别结果还在 → 只重发这一页的翻译；
     * - 识别本身失败（没有文本块）→ 重新 OCR + 翻译这一页。
     */
    suspend fun retryPage(chapterId: String, pageNumber: Int): ChapterRecord = withContext(Dispatchers.IO) {
        val record = store.loadRecord(chapterId)
            ?: throw UserFacingException("这一话的记录已经失效，请重新翻译这个网页")
        val idx = record.pages.indexOfFirst { it.index == pageNumber }
        if (idx < 0) throw UserFacingException("找不到这一页，可能记录已更新")
        val page = record.pages[idx]
        val source = SourceLanguage.fromCode(record.sourceLanguage)
        val hadOriginal = page.blocks.any { it.original.isNotBlank() }
        val resultPage: ChapterPage = if (hadOriginal) {
            retryTranslatePage(page, source)
        } else {
            val ocr = loadAndOcr(chapterId, page, source, settings.ocrHighQuality)
            when {
                ocr.failure != null -> page.copy(
                    status = PAGE_STATUS_FAILED,
                    blocks = emptyList(),
                    error = ocr.failure,
                )

                ocr.blocks.isNullOrEmpty() -> page.copy(
                    status = RUN_STATUS_NO_TEXT,
                    blocks = emptyList(),
                    error = null,
                )

                else -> translateSinglePage(page, ocr.blocks!!, source)
            }
        }
        val updated = persistUpdate(chapterId) { latest ->
            latest.copy(
                pages = latest.pages.map { p ->
                    if (p.index != pageNumber) {
                        p
                    } else {
                        mergeRetriedPage(latest = p, result = resultPage, keepLatestOnFailure = hadOriginal)
                    }
                },
            )
        } ?: throw UserFacingException("这一话的记录已经失效，请重新翻译这个网页")
        val finalPage = updated.pages.firstOrNull { it.index == pageNumber }
        if (finalPage != null && ChapterResume.isFailed(finalPage)) {
            throw UserFacingException(finalPage.error ?: "这一页还是没翻译成功，请稍后再试")
        }
        AppLog.i("Chapter", "retry page ok chapter=$chapterId page=$pageNumber status=${finalPage?.status}")
        updated
    }

    /**
     * 整话阅读页「补译」：对当前页框选一块漏译/没认出的文字，放大重新 OCR + 翻译，
     * 追加到这一页的译文块里并落盘；已译好的其它块和其它页不受影响。
     */
    suspend fun supplementRegion(chapterId: String, pageNumber: Int, rawSelection: RectF): ChapterRecord =
        withContext(Dispatchers.IO) {
            val record = store.loadRecord(chapterId)
                ?: throw UserFacingException("这一话的记录已经失效，请重新翻译这个网页")
            val page = record.pages.firstOrNull { it.index == pageNumber }
                ?: throw UserFacingException("找不到这一页，可能记录已更新")
            if (page.status != RUN_STATUS_OK && page.status != RUN_STATUS_NO_TEXT) {
                throw UserFacingException(
                    if (ChapterResume.isFailed(page)) {
                        "这一页还没有翻译成功，请先点「重试本页」或「补翻未完成页」"
                    } else {
                        "这一页还在翻译中，等这一页译好后再用「补译」"
                    },
                )
            }
            val frame = store.loadPageBitmap(chapterId, page)
                ?: throw UserFacingException("这一页的图片缓存丢失了，无法补译")
            try {
                val source = SourceLanguage.fromCode(record.sourceLanguage)
                val newBlock = RegionSupplementer.supplement(
                    ocrEngine = ocrEngine,
                    translator = translator,
                    frame = frame,
                    rawSelection = rawSelection,
                    source = source,
                    existingIds = page.blocks.map { it.id }.toSet(),
                )
                val updated = persistUpdate(chapterId) { latest ->
                    val latestPage = latest.pages.firstOrNull { it.index == pageNumber }
                        ?: throw UserFacingException("找不到这一页，可能记录已更新")
                    if (latestPage.status != RUN_STATUS_OK && latestPage.status != RUN_STATUS_NO_TEXT) {
                        throw UserFacingException("这一页的状态刚刚发生变化，请稍后再试")
                    }
                    latest.copy(
                        pages = latest.pages.map { p ->
                            if (p.index == pageNumber) {
                                p.copy(
                                    status = RUN_STATUS_OK,
                                    blocks = p.blocks + newBlock,
                                    error = null,
                                )
                            } else {
                                p
                            }
                        },
                    )
                } ?: throw UserFacingException("这一话的记录已经失效，请重新翻译这个网页")
                val finalPage = updated.pages.firstOrNull { it.index == pageNumber }
                if (finalPage == null || finalPage.blocks.none { it.id == newBlock.id }) {
                    throw UserFacingException("补译没有保存成功，请重试")
                }
                AppLog.i("Chapter", "supplement ok chapter=$chapterId page=$pageNumber id=${newBlock.id} textLen=${newBlock.original.length}")
                updated
            } finally {
                runCatching { frame.recycle() }
            }
        }

    private fun mergeRetriedPage(latest: ChapterPage, result: ChapterPage, keepLatestOnFailure: Boolean): ChapterPage {
        if (result.status == RUN_STATUS_OK) {
            val resultIds = result.blocks.map { it.id }.toSet()
            // 以本次重试/重译的结果为准，同时保留之后通过「补译」加进来、本次结果里没有的块
            val mergedBlocks = result.blocks + latest.blocks.filter { it.id !in resultIds }
            return latest.copy(status = RUN_STATUS_OK, blocks = mergedBlocks, error = null)
        }
        if (result.status == RUN_STATUS_NO_TEXT) {
            return latest.copy(status = RUN_STATUS_NO_TEXT, blocks = emptyList(), error = null)
        }
        val blocks = if (keepLatestOnFailure || result.blocks.isEmpty()) latest.blocks else result.blocks
        return latest.copy(status = result.status, blocks = blocks, error = result.error)
    }

    // ---------------------------------------------------------------------
    // 队列与 worker
    // ---------------------------------------------------------------------

    private fun submit(
        request: ChapterRequest,
        titleHint: String = "",
        sourceLabel: String = "",
        chapterIdHint: String? = null,
    ): Boolean {
        val taskId = newTaskId()
        val work = QueuedWork(taskId, request, titleHint, sourceLabel)
        synchronized(queueLock) {
            pending.addLast(work)
            requestByTask[taskId] = request
        }
        addTaskRow(
            ChapterTask(
                taskId = taskId,
                chapterId = chapterIdHint,
                title = titleHint,
                sourceLabel = sourceLabel,
                status = ChapterTaskStatus.QUEUED,
                message = "排队等待中…",
            ),
        )
        ChapterTranslationService.start(appContext)
        ensureWorker()
        return true
    }

    private fun newTaskId(): String = synchronized(queueLock) {
        idCounter++
        "task_${System.currentTimeMillis().toString(36)}_$idCounter"
    }

    private fun addTaskRow(task: ChapterTask) {
        synchronized(taskLock) { _tasks.value = _tasks.value + task }
    }

    private fun updateTask(taskId: String, transform: (ChapterTask) -> ChapterTask): ChapterTask? = synchronized(taskLock) {
        val current = _tasks.value
        val idx = current.indexOfFirst { it.taskId == taskId }
        if (idx < 0) return null
        val updated = transform(current[idx]).copy(updatedAt = System.currentTimeMillis())
        _tasks.value = current.toMutableList().also { it[idx] = updated }
        updated
    }

    private fun queuedCount(): Int = _tasks.value.count { it.status == ChapterTaskStatus.QUEUED }

    private fun bumpRevision() {
        _revision.update { it + 1 }
    }

    private fun persistUpdate(chapterId: String, transform: (ChapterRecord) -> ChapterRecord): ChapterRecord? {
        val updated = store.updateRecord(chapterId, transform)
        if (updated != null) bumpRevision()
        return updated
    }

    private fun isUrlActive(url: String): Boolean {
        val canonical = ChapterExtractor.canonicalUrl(url)
        val active = _tasks.value.filter { it.status == ChapterTaskStatus.QUEUED || it.status == ChapterTaskStatus.RUNNING }
        if (active.any { it.sourceLabel.isNotBlank() && ChapterExtractor.canonicalUrl(it.sourceLabel) == canonical }) return true
        val record = runCatching { store.findRecordByUrl(url) }.getOrNull() ?: return false
        return active.any { it.chapterId == record.chapterId }
    }

    private fun failNow(message: String) {
        val hasActive = _tasks.value.any { it.status == ChapterTaskStatus.RUNNING || it.status == ChapterTaskStatus.QUEUED }
        if (!hasActive) _state.value = ChapterJobState.Error(message)
    }

    private fun ensureWorker() {
        synchronized(queueLock) {
            if (workerJob?.isActive == true) return
            workerJob = scope.launch { runQueue() }
        }
    }

    private suspend fun runQueue() {
        while (true) {
            val work = synchronized(queueLock) {
                val next = pending.removeFirstOrNull()
                if (next == null) {
                    workerJob = null
                } else {
                    activeTaskId = next.taskId
                }
                next
            } ?: break
            val taskJob = scope.launch { processWork(work) }
            synchronized(queueLock) { activeJob = taskJob }
            try {
                taskJob.join()
            } finally {
                synchronized(queueLock) {
                    if (activeJob === taskJob) activeJob = null
                    if (activeTaskId == work.taskId) activeTaskId = null
                }
            }
        }
    }

    private suspend fun processWork(work: QueuedWork) {
        val initialMessage = when (work.request) {
            is ChapterRequest.FromUrl -> "正在读取网页…"
            is ChapterRequest.FromCandidates -> "正在后台取图…"
            is ChapterRequest.Resume -> "正在读取本机进度…"
        }
        val started = updateTask(work.taskId) {
            it.copy(status = ChapterTaskStatus.RUNNING, message = initialMessage)
        } ?: return
        publishWorking(started, initialMessage)
        try {
            val outcome: ImportOutcome = when (val req = work.request) {
                is ChapterRequest.FromUrl -> importFromUrl(req.url, work)
                is ChapterRequest.FromCandidates -> {
                    val cleanTitle = req.title?.trim().orEmpty().take(80).ifBlank { hostOf(req.pageUrl) }
                    importCandidates(
                        candidates = req.images,
                        pageUrl = req.pageUrl,
                        title = cleanTitle,
                        cookies = req.cookies,
                        userAgent = req.userAgent,
                        work = work,
                        requestedUrl = req.pageUrl,
                    )
                }

                is ChapterRequest.Resume -> resumeExisting(req.chapterId, work)
            }
            finishSuccess(work, outcome)
        } catch (ce: CancellationException) {
            AppLog.i("Chapter", "task cancelled task=${work.taskId}")
            throw ce
        } catch (t: Throwable) {
            AppLog.e("Chapter", "task failed task=${work.taskId}: ${t.friendlyMessage()}")
            finishFailure(work, t)
        }
    }

    private fun publishWorking(task: ChapterTask, message: String = task.message) {
        if (task.status != ChapterTaskStatus.RUNNING) return
        _state.value = ChapterJobState.Working(
            message = message,
            current = task.current,
            total = task.total,
            taskId = task.taskId,
            chapterId = task.chapterId,
            title = task.title,
            readyPages = task.readyPages,
            pageCount = task.pageCount,
            queued = queuedCount(),
        )
    }

    /** 更新当前任务的消息/进度，并顺手同步已译好页数；任务被暂停移除后不再改动任何状态。 */
    private fun syncTask(
        work: QueuedWork,
        record: ChapterRecord?,
        message: String? = null,
        current: Int? = null,
        total: Int? = null,
        title: String? = null,
    ): ChapterTask? {
        val updated = updateTask(work.taskId) { t ->
            t.copy(
                chapterId = t.chapterId ?: record?.chapterId,
                title = t.title.ifBlank { title ?: record?.title.orEmpty() },
                sourceLabel = t.sourceLabel.ifBlank { record?.requestedUrl ?: record?.sourceUrl.orEmpty() },
                message = message ?: t.message,
                current = current ?: t.current,
                total = total ?: t.total,
                readyPages = record?.pages?.count { ChapterResume.isDone(it) } ?: t.readyPages,
                pageCount = record?.pages?.size ?: t.pageCount,
                failedPages = record?.pages?.count { ChapterResume.isFailed(it) } ?: t.failedPages,
            )
        }
        if (updated != null && updated.status == ChapterTaskStatus.RUNNING) {
            publishWorking(updated, message ?: updated.message)
            val chapterId = updated.chapterId
            if (work.request !is ChapterRequest.Resume && chapterId != null && updated.readyPages > 0) {
                maybeRequestReader(
                    taskId = work.taskId,
                    chapterId = chapterId,
                    title = updated.title.ifBlank { record?.title.orEmpty() },
                    readyPages = updated.readyPages,
                )
            }
        }
        return updated
    }

    private fun progress(work: QueuedWork, message: String, current: Int = 0, total: Int = 0) {
        val updated = updateTask(work.taskId) {
            it.copy(message = message, current = current, total = total)
        } ?: return
        publishWorking(updated, message)
    }

    private fun maybeRequestReader(taskId: String, chapterId: String, title: String, readyPages: Int) {
        if (readyPages <= 0) return
        _readerRequest.update { current ->
            when {
                current == null -> ChapterReaderRequest(taskId, chapterId, title.ifBlank { "网页漫画" }, null)
                current.taskId == taskId -> current.copy(
                    chapterId = chapterId,
                    title = title.ifBlank { current.title },
                )

                else -> current
            }
        }
    }

    private fun finishSuccess(work: QueuedWork, outcome: ImportOutcome) {
        val finalTask = updateTask(work.taskId) { t ->
            t.copy(
                status = ChapterTaskStatus.DONE,
                chapterId = outcome.chapterId,
                title = outcome.title,
                message = if (outcome.failedPages > 0) {
                    "已处理完，有 ${outcome.failedPages} 页没译好，可点「补翻」继续"
                } else {
                    "全部译好了"
                },
                readyPages = outcome.readyPages,
                pageCount = outcome.pageCount,
                failedPages = outcome.failedPages,
                notice = outcome.notice,
                error = null,
                current = outcome.readyPages,
                total = outcome.pageCount,
            )
        } ?: return
        _state.value = ChapterJobState.Done(
            chapterId = outcome.chapterId,
            title = outcome.title,
            pageCount = outcome.pageCount,
            notice = outcome.notice,
            taskId = work.taskId,
            readyPages = outcome.readyPages,
            failedPages = outcome.failedPages,
        )
        if (work.request !is ChapterRequest.Resume) {
            _readerRequest.update { current ->
                if (current != null && current.taskId == work.taskId) {
                    current.copy(chapterId = outcome.chapterId, title = outcome.title, notice = outcome.notice)
                } else {
                    current
                }
            }
        }
        ChapterNotifier.notifyOutcome(appContext, finalTask)
        synchronized(queueLock) { requestByTask.remove(work.taskId) }
    }

    private fun finishFailure(work: QueuedWork, t: Throwable) {
        val message = t.friendlyMessage()
        val existing = _tasks.value.firstOrNull { it.taskId == work.taskId } ?: return
        val latestRecord = existing.chapterId?.let { runCatching { store.loadRecord(it) }.getOrNull() }
        val finalTask = updateTask(work.taskId) { task ->
            task.copy(
                status = ChapterTaskStatus.FAILED,
                message = message,
                error = message,
                readyPages = latestRecord?.pages?.count { ChapterResume.isDone(it) } ?: task.readyPages,
                pageCount = latestRecord?.pages?.size ?: task.pageCount,
                failedPages = latestRecord?.pages?.count { ChapterResume.isFailed(it) } ?: task.failedPages,
            )
        } ?: return
        _state.value = ChapterJobState.Error(
            message = message,
            taskId = work.taskId,
            chapterId = finalTask.chapterId,
            title = finalTask.title,
        )
        ChapterNotifier.notifyOutcome(appContext, finalTask)
    }

    // ---------------------------------------------------------------------
    // 取图 / 流式 OCR+翻译
    // ---------------------------------------------------------------------

    private suspend fun importFromUrl(url: String, work: QueuedWork): ImportOutcome {
        ensureKey()
        progress(work, "正在读取网页…")
        val page = fetcher.fetchHtmlResilient(url)
        currentCoroutineContext().ensureActive()
        progress(work, "正在分析这一话的图片…")
        var extracted = ChapterExtractor.extract(page.html, page.finalUrl)
        // 新版 wnacg 阅读页（photos-slide-aid-xxx.html）正文由脚本渲染，HTML 里只有两份广告图；
        // 真正的整话图片列表在同域的 photos-item-aid-xxx.html（mReader.initData）。再取一次。
        val readerDataUrl = ChapterExtractor.readerDataUrl(page.html, page.finalUrl)
        if (readerDataUrl != null && extracted.images.size < 3) {
            progress(work, "正在读取这一话的图片列表…")
            try {
                val dataPage = fetcher.fetchHtml(readerDataUrl)
                val fromReader = ChapterExtractor.extract(dataPage.html, dataPage.finalUrl)
                val readerImages = ChapterExtractor.extractReaderDataImages(dataPage.html, dataPage.finalUrl)
                val bestImages = if (readerImages.size > fromReader.images.size) readerImages else fromReader.images
                if (bestImages.size > extracted.images.size) {
                    extracted = ExtractedChapter(
                        title = extracted.title ?: fromReader.title,
                        images = bestImages,
                    )
                }
                AppLog.i("Chapter", "reader data images=${bestImages.size} (dom=${fromReader.images.size}, rawJs=${readerImages.size})")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                AppLog.e("Chapter", "reader data fetch failed: ${t.friendlyMessage()}")
            }
        }
        currentCoroutineContext().ensureActive()
        AppLog.i("Chapter", "page host=${hostOf(page.finalUrl)} requestedHost=${hostOf(url)} images=${extracted.images.size}")
        val title = extracted.title?.trim().orEmpty().take(80).ifBlank { hostOf(page.finalUrl) }
        AppLog.i("Chapter", "html fetched images=${extracted.images.size}")
        if (extracted.images.isEmpty()) {
            // 网页这次没提取到图片（例如登录过期/网站改版），但本地已有这一话的进度：
            // 仍然用已有图片继续做没完成的页，或者直接打开已译好的缓存。
            val cached = store.findRecordByUrl(page.finalUrl, url)
            if (cached != null && cached.pages.isNotEmpty()) {
                AppLog.i("Chapter", "no images extracted; resume cached chapter=${cached.chapterId} pages=${cached.pages.size}")
                return importCandidates(
                    candidates = cached.pages.mapNotNull { it.imageUrl },
                    pageUrl = page.finalUrl,
                    title = cached.title.ifBlank { title },
                    cookies = emptyMap(),
                    userAgent = null,
                    work = work,
                    requestedUrl = url,
                )
            }
            throw UserFacingException(
                "这个网页里没找到漫画图片：可能需要登录、页面是脚本动态加载的，或图片被加密。" +
                    "可以改用「用内置浏览器取图」：在里面打开并登录后，再点「提取本话」。",
            )
        }
        return importCandidates(
            candidates = extracted.images,
            pageUrl = page.finalUrl,
            title = title,
            cookies = emptyMap(),
            userAgent = null,
            work = work,
            requestedUrl = url,
        )
    }

    private suspend fun resumeExisting(chapterId: String, work: QueuedWork): ImportOutcome {
        val record = store.loadRecord(chapterId)
            ?: throw UserFacingException("这一话的记录已经失效（缓存被清理了），请重新翻译这个网页")
        if (record.pages.isEmpty()) throw UserFacingException("这一话还没有取到任何页面，请重新翻译这个网页")
        val title = record.title.ifBlank { hostOf(record.sourceUrl.ifBlank { "网页漫画" }) }
        // 用已保存的页图地址作为候选：它们全部已在 knownImageKeys 里，不会重新下载；
        // 只对未完成/失败的页重新 OCR 或翻译（已有原文块但翻译失败的页只重发翻译）。
        return importCandidates(
            candidates = record.pages.mapNotNull { it.imageUrl },
            pageUrl = record.sourceUrl,
            title = title,
            cookies = emptyMap(),
            userAgent = null,
            work = work,
            requestedUrl = record.requestedUrl ?: record.sourceUrl,
            forcedChapterId = chapterId,
        )
    }

    /**
     * 流式处理一话：先处理已有记录里未完成的页（续翻优先），再逐张下载新候选图，
     * 每下载一页立刻 OCR 并放进翻译缓冲；缓冲满一小批就发给 DeepSeek 并落盘，前面的页立刻可读。
     */
    private suspend fun importCandidates(
        candidates: List<String>,
        pageUrl: String,
        title: String,
        cookies: Map<String, String?>,
        userAgent: String?,
        work: QueuedWork,
        requestedUrl: String?,
        forcedChapterId: String? = null,
    ): ImportOutcome {
        ensureKey()
        val requested = requestedUrl?.trim().takeIf { !it.isNullOrEmpty() } ?: pageUrl
        val existing = if (forcedChapterId != null) store.loadRecord(forcedChapterId) else store.findRecordByUrl(pageUrl, requested)
        val resumed = existing != null
        val chapterId = existing?.chapterId ?: forcedChapterId ?: UUID.randomUUID().toString().replace("-", "").take(12)
        var record: ChapterRecord = if (existing != null) {
            existing.copy(
                sourceUrl = if (existing.sourceUrl.isBlank()) pageUrl else existing.sourceUrl,
                requestedUrl = existing.requestedUrl ?: requested,
                title = existing.title.ifBlank { title },
            )
        } else {
            ChapterRecord(
                chapterId = chapterId,
                createdAt = System.currentTimeMillis(),
                title = title,
                sourceUrl = pageUrl,
                sourceLanguage = settings.sourceLanguage.code,
                pages = emptyList(),
                requestedUrl = requested,
            )
        }
        val source = SourceLanguage.fromCode(record.sourceLanguage)
        val highQuality = settings.ocrHighQuality
        val pagesBefore = record.pages.size
        val doneBefore = record.pages.count { ChapterResume.isDone(it) }
        try {
            store.prepare(chapterId)
            if (existing == null || record != existing) {
                store.saveRecord(record)
                bumpRevision()
            }
            val startMessage = if (resumed) {
                "已找到上次进度：共 $pagesBefore 页（已完成 $doneBefore 页），继续处理未完成的页…"
            } else {
                "正在后台取图，边取边译；前几页译好就能开始看…"
            }
            progress(work, startMessage)
            syncTask(work, record, message = startMessage)
            if (resumed) AppLog.i("Chapter", "resume chapter=$chapterId pages=$pagesBefore done=$doneBefore")

            val scanList = candidates.distinct().take(MAX_CANDIDATE_SCAN)
            val knownImageKeys = record.pages.mapNotNull { it.imageUrl }.map { ChapterResume.imageKey(it) }.toMutableSet()
            var truncated = false
            var consecutiveFailedPages = 0
            val batch = ArrayList<ChapterPage>()

            suspend fun flushBatch() {
                if (batch.isEmpty()) return
                val group = batch.toList()
                batch.clear()
                currentCoroutineContext().ensureActive()
                val first = group.first().index
                val last = group.last().index
                val totalPages = record.pages.size
                val stageLabel = if (first == last) {
                    "第 $first/$totalPages 页"
                } else {
                    "第 $first-$last 页（共 $totalPages 页）"
                }
                progress(work, "正在翻译$stageLabel…", last, totalPages)

                val combined = ArrayList<TextBlock>()
                for (p in group) {
                    val latestPage = record.pages.firstOrNull { it.index == p.index } ?: p
                    for (b in latestPage.blocks) {
                        if (b.original.isBlank()) continue
                        combined.add(
                            TextBlock(
                                id = pageBlockKey(p.index, b.id),
                                rect = RectF(b.left, b.top, b.right, b.bottom),
                                text = b.original,
                            ),
                        )
                    }
                }
                var translations: Map<String, String>? = null
                var errorMessage: String? = null
                try {
                    translations = translator.translate(combined, source) { done, total ->
                        if (total > 1) {
                            progress(work, "正在翻译$stageLabel（第 $done/$total 批）…", last, totalPages)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    errorMessage = t.friendlyMessage()
                    AppLog.e("Chapter", "translate group failed pages=$first-$last: $errorMessage")
                }
                currentCoroutineContext().ensureActive()
                val resultMap = translations
                val groupError = errorMessage
                var failedInGroup = 0
                val updatedRecord = persistUpdate(chapterId) { latest ->
                    latest.copy(
                        pages = latest.pages.map { p ->
                            if (group.none { it.index == p.index }) {
                                p
                            } else {
                                val updatedPage = if (resultMap == null) {
                                    p.copy(
                                        status = RUN_STATUS_TRANSLATION_FAILED,
                                        blocks = p.blocks,
                                        error = groupError ?: "翻译失败，请重试",
                                    )
                                } else {
                                    val runBlocks = p.blocks.map { b ->
                                        val zh = resultMap[pageBlockKey(p.index, b.id)]?.trim()?.ifEmpty { null }
                                        b.copy(translation = zh, failed = zh == null)
                                    }
                                    if (runBlocks.any { it.translation != null }) {
                                        p.copy(status = RUN_STATUS_OK, blocks = runBlocks, error = null)
                                    } else {
                                        p.copy(
                                            status = RUN_STATUS_TRANSLATION_FAILED,
                                            blocks = runBlocks,
                                            error = "翻译结果为空，请重试",
                                        )
                                    }
                                }
                                if (updatedPage.status != RUN_STATUS_OK) failedInGroup++
                                updatedPage
                            }
                        },
                    )
                } ?: throw UserFacingException("这一话的记录损坏了，请重新翻译这个网页")
                record = updatedRecord
                syncTask(
                    work,
                    updatedRecord,
                    message = "正在翻译$stageLabel…",
                    current = last,
                    total = totalPages,
                )
                if (failedInGroup > 0) {
                    consecutiveFailedPages += failedInGroup
                    val err = groupError ?: "翻译结果为空，请重试"
                    if (isFatalMessage(groupError.orEmpty())) throw UserFacingException(groupError!!)
                    if (consecutiveFailedPages >= 3) throw UserFacingException("连续几页都失败了：$err")
                } else {
                    consecutiveFailedPages = 0
                }
            }

            /**
             * 对某一页：需要 OCR 就先 OCR 并保存；有原文块且待翻译就放进缓冲区，
             * 缓冲区满一小批（或放不下下一张）时立即翻译，让前面的页尽快在阅读页出现。
             */
            suspend fun processForTranslation(pageIndex: Int, message: String, current: Int, total: Int) {
                currentCoroutineContext().ensureActive()
                val page = record.pages.firstOrNull { it.index == pageIndex } ?: return
                if (ChapterResume.needsOcr(page)) {
                    progress(work, message, current, total)
                    val ocr = loadAndOcr(chapterId, page, source, highQuality)
                    val processed = when {
                        ocr.failure != null -> page.copy(
                            status = PAGE_STATUS_FAILED,
                            blocks = emptyList(),
                            error = ocr.failure,
                        )

                        ocr.blocks.isNullOrEmpty() -> page.copy(
                            status = RUN_STATUS_NO_TEXT,
                            blocks = emptyList(),
                            error = null,
                        )

                        else -> page.copy(
                            status = PAGE_STATUS_PENDING,
                            blocks = toRunBlocks(ocr.blocks!!, emptyMap()),
                            error = null,
                        )
                    }
                    record = persistUpdate(chapterId) { latest ->
                        latest.copy(
                            pages = latest.pages.map { p ->
                                if (p.index == pageIndex) processed else p
                            },
                        )
                    } ?: return
                    syncTask(work, record, message = message, current = current, total = total)
                }
                val readyPage = record.pages.firstOrNull { it.index == pageIndex } ?: return
                if (!ChapterResume.needsTranslation(readyPage)) return
                if (batch.isNotEmpty() && !ChapterBatching.canAppend(batch, readyPage)) {
                    flushBatch()
                }
                val latestReady = record.pages.firstOrNull { it.index == pageIndex } ?: return
                if (!ChapterResume.needsTranslation(latestReady)) return
                batch.add(latestReady)
                if (ChapterBatching.isFull(batch)) {
                    flushBatch()
                }
            }

            // 1) 先把本地已有记录里没做完的页按顺序补完（续翻/补翻时前面已译好的页马上就能读）
            for (page in record.pages.toList()) {
                currentCoroutineContext().ensureActive()
                if (ChapterResume.isDone(page)) continue
                processForTranslation(
                    pageIndex = page.index,
                    message = "正在继续处理第 ${page.index}/${record.pages.size} 页…",
                    current = page.index,
                    total = record.pages.size,
                )
            }
            flushBatch()

            // 2) 逐张下载新页，每取到一页立刻 OCR 并按小批翻译；已存在的页图跳过不重下
            for ((ci, candidate) in scanList.withIndex()) {
                currentCoroutineContext().ensureActive()
                val key = ChapterResume.imageKey(candidate)
                if (key in knownImageKeys) continue
                if (record.pages.size >= MAX_CHAPTER_PAGES) {
                    truncated = true
                    break
                }
                val head = if (resumed) "已接着上次进度（已有 ${record.pages.size} 页）· " else ""
                progress(
                    work,
                    "${head}正在后台取图：已有 ${record.pages.size} 页（检查第 ${ci + 1}/${scanList.size} 张）…",
                    ci + 1,
                    scanList.size,
                )
                val bytes = try {
                    fetcher.downloadImage(
                        candidate,
                        referer = pageUrl,
                        cookie = cookies[candidate]?.takeIf { it.isNotBlank() },
                        userAgent = userAgent,
                    ).bytes
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    AppLog.i("Chapter", "skip image (${t.message})")
                    continue
                }
                val bmp = try {
                    ChapterImages.decodeNormalized(bytes)
                } catch (t: Throwable) {
                    null
                }
                if (bmp == null) {
                    AppLog.i("Chapter", "skip image: decode failed")
                    continue
                }
                val w = bmp.width
                val h = bmp.height
                if (!ChapterExtractor.isLikelyMangaPage(w, h)) {
                    bmp.recycle()
                    continue
                }
                val index = record.pages.size + 1
                val fileName = String.format(Locale.US, "page_%03d.jpg", index)
                try {
                    store.savePageJpeg(chapterId, fileName, bmp)
                } catch (t: Throwable) {
                    bmp.recycle()
                    throw UserFacingException("保存页面图片失败，请检查手机存储空间", t)
                }
                bmp.recycle()
                val newPage = ChapterPage(
                    index = index,
                    imageFile = "pages/$fileName",
                    width = w,
                    height = h,
                    status = PAGE_STATUS_PENDING,
                    imageUrl = candidate,
                )
                record = persistUpdate(chapterId) { latest ->
                    if (latest.pages.any { it.index == index }) {
                        latest
                    } else {
                        latest.copy(pages = latest.pages + newPage)
                    }
                } ?: throw UserFacingException("这一话的记录损坏了，请重新翻译这个网页")
                knownImageKeys.add(key)
                syncTask(
                    work,
                    record,
                    message = "已取到第 $index 页，正在识别文字…",
                    current = ci + 1,
                    total = scanList.size,
                )
                processForTranslation(
                    pageIndex = index,
                    message = "已取到第 $index 页，正在识别文字…",
                    current = ci + 1,
                    total = scanList.size,
                )
            }
            flushBatch()

            if (record.pages.isEmpty()) {
                throw UserFacingException(
                    "这个网页里没能取到可用的漫画图片（可能是登录墙、占位图或图片被加密）。" +
                        "可以改用「用内置浏览器取图」打开并登录后再提取。",
                )
            }

            val finalRecord = store.loadRecord(chapterId) ?: record
            val failedCount = finalRecord.pages.count { ChapterResume.isFailed(it) }
            val totalPages = finalRecord.pages.size
            val readyPages = finalRecord.pages.count { ChapterResume.isDone(it) }
            val allDoneBefore = existing != null && existing.pages.isNotEmpty() &&
                existing.pages.all { ChapterResume.isDone(it) } && totalPages == existing.pages.size
            val notices = ArrayList<String>()
            if (resumed) {
                notices.add(
                    if (allDoneBefore) "这一话之前已经译好，直接打开缓存，没有重复翻译"
                    else "已接着上次的进度完成",
                )
            }
            if (truncated) notices.add("图片较多，本次只取了前 $MAX_CHAPTER_PAGES 页")
            if (failedCount > 0) notices.add("有 $failedCount 页没翻译成功，可在阅读页点「重试本页」，或用「补翻未完成页」批量补齐")
            AppLog.i("Chapter", "import done chapter=$chapterId pages=$totalPages ready=$readyPages failed=$failedCount resumed=$resumed")
            store.cleanup(keep = KEEP_CHAPTERS, activeId = chapterId)
            bumpRevision()
            return ImportOutcome(
                chapterId = chapterId,
                title = finalRecord.title.ifBlank { title },
                pageCount = totalPages,
                notice = notices.joinToString("；").ifBlank { null },
                readyPages = readyPages,
                failedPages = failedCount,
            )
        } catch (t: Throwable) {
            // 只有一页都没取到的新章节才清理；已经取到/译好的进度必须保留，供之后补翻。
            val latest = runCatching { store.loadRecord(chapterId) }.getOrNull()
            if (latest == null || latest.pages.isEmpty()) {
                runCatching { store.delete(chapterId) }
                bumpRevision()
            }
            throw t
        }
    }

    private suspend fun loadAndOcr(
        chapterId: String,
        page: ChapterPage,
        source: SourceLanguage,
        highQuality: Boolean,
    ): PageOcr {
        val bmp = store.loadPageBitmap(chapterId, page)
            ?: return PageOcr(failure = "页面图片缓存丢失，请重新翻译这个网页")
        return try {
            PageOcr(blocks = ocrEngine.recognize(bmp, source, highQuality = highQuality))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLog.e("Chapter", "ocr failed page=${page.index}: ${t.friendlyMessage()}")
            PageOcr(failure = t.friendlyMessage())
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    /** 单页重试用：OCR 得到的 blocks 翻译后写回这一页。 */
    private suspend fun translateSinglePage(
        page: ChapterPage,
        blocks: List<TextBlock>,
        source: SourceLanguage,
    ): ChapterPage {
        val translations: Map<String, String> = try {
            translator.translate(blocks, source)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLog.e("Chapter", "translate failed page=${page.index}: ${t.friendlyMessage()}")
            return page.copy(
                status = RUN_STATUS_TRANSLATION_FAILED,
                blocks = toRunBlocks(blocks, emptyMap()),
                error = t.friendlyMessage(),
            )
        }
        val runBlocks = toRunBlocks(blocks, translations)
        if (runBlocks.none { it.translation != null }) {
            return page.copy(
                status = RUN_STATUS_TRANSLATION_FAILED,
                blocks = runBlocks,
                error = "翻译结果为空，请重试",
            )
        }
        return page.copy(status = RUN_STATUS_OK, blocks = runBlocks, error = null)
    }

    private suspend fun retryTranslatePage(page: ChapterPage, source: SourceLanguage): ChapterPage {
        val blocks = page.blocks.map {
            TextBlock(
                id = it.id,
                rect = RectF(it.left, it.top, it.right, it.bottom),
                text = it.original,
            )
        }
        return translateSinglePage(page, blocks, source)
    }

    private fun toRunBlocks(blocks: List<TextBlock>, translations: Map<String, String>): List<RunBlock> =
        blocks.map { block ->
            val zh = translations[block.id]?.trim()?.ifEmpty { null }
            RunBlock(
                id = block.id,
                left = block.rect.left,
                top = block.rect.top,
                right = block.rect.right,
                bottom = block.rect.bottom,
                original = block.text,
                translation = zh,
                failed = zh == null,
            )
        }

    private fun pageBlockKey(pageIndex: Int, blockId: String): String = "p${pageIndex}_$blockId"

    private fun ensureKey() {
        if (settings.apiKey.isBlank()) throw MissingApiKeyException()
    }

    private fun isFatalMessage(error: String): Boolean =
        error.contains("API Key") || error.contains("余额") || error.contains("接口地址") ||
            error.contains("HTTP 401") || error.contains("HTTP 402") || error.contains("HTTP 403")

    private fun hostOf(url: String): String = try {
        URI(url).host?.takeIf { it.isNotBlank() } ?: "网页漫画"
    } catch (t: Throwable) {
        "网页漫画"
    }
}

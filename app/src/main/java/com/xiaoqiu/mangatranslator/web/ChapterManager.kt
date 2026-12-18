package com.xiaoqiu.mangatranslator.web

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
    ) : ChapterJobState

    data class Done(
        val chapterId: String,
        val title: String,
        val pageCount: Int,
        val notice: String? = null,
    ) : ChapterJobState

    data class Error(val message: String) : ChapterJobState
}

private data class ImportOutcome(
    val chapterId: String,
    val title: String,
    val pageCount: Int,
    val notice: String?,
)

private data class PageOcr(
    val blocks: List<TextBlock>? = null,
    val failure: String? = null,
)

/**
 * 网页整话模式的总调度（Application 级单例，切换页面/转屏不丢任务）：
 *
 * 1. 后台读取网页并提取这一话的图片地址（不把原图显示给用户）；
 * 2. 同一个链接如果本地已有整话记录，就复用它：已取好的图片不重下、已译好的页不重译，
 *    只补新出现的图片页和未完成的页（暂停、中断、App 被系统回收后都能接着做）；
 * 3. 后台下载图片 → 逐张筛掉图标/广告 → 规范化存到应用私有存储；
 * 4. 逐页本地 OCR，每页识别完立刻落盘；
 * 5. 把相邻几页合并成小批次（≤4 页/60 块/5000 字）发给 DeepSeek，逐批写回落盘；
 * 6. 全部处理完进入 Done，UI 从阅读页第 1 页开始展示译文覆盖。
 *
 * 阅读页只读取当前页的位图，绝不会提前把后面的原图展示出来。
 */
class ChapterManager(
    private val settings: SettingsStore,
    private val store: ChapterStore,
    private val ocrEngine: OcrEngine,
    private val translator: Translator,
    private val scope: CoroutineScope,
) {

    private val fetcher = ChapterFetcher()
    private val _state = MutableStateFlow<ChapterJobState>(ChapterJobState.Idle)
    val state: StateFlow<ChapterJobState> = _state.asStateFlow()
    private var job: Job? = null
    private var generation = 0

    /** 直接贴网页链接：后台直接取图（无需打开网页、不剧透）；同一链接自动续翻。 */
    fun startFromUrl(rawUrl: String) {
        val url = ChapterExtractor.normalizeUserInput(rawUrl)
        if (url == null) {
            failNow("链接格式不对，请贴完整的漫画章节网页链接（以 http:// 或 https:// 开头）")
            return
        }
        launchImport("正在打开网页…") { gen -> importFromUrl(url, gen) }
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
    ) {
        val base = pageUrl.trim()
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            failNow("网页地址无效，请重新用内置浏览器打开后再取图")
            return
        }
        val clean = images.mapNotNull { ChapterExtractor.normalizeUrl(it, base) }.distinct()
        if (clean.isEmpty()) {
            failNow("没有提取到可用的图片链接，请回到内置浏览器重新提取")
            return
        }
        val cleanTitle = title?.trim().orEmpty().take(80).ifBlank { hostOf(base) }
        launchImport("正在后台取图…") { gen ->
            importCandidates(clean, base, cleanTitle, cookieProvider, userAgent, gen, requestedUrl = base)
        }
    }

    /** 暂停当前整话任务：已经取到/识别/译好的页都会保留，之后同一链接再开始会从断点继续。 */
    fun cancel() {
        generation++
        job?.cancel()
        job = null
        _state.value = ChapterJobState.Idle
    }

    /** 已完成/出错的提示消费掉，回到可输入新链接的状态；正在处理的任务不受影响。 */
    fun clearFinished() {
        if (_state.value !is ChapterJobState.Working) {
            _state.value = ChapterJobState.Idle
        }
    }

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
        val updatedPage = if (page.blocks.any { it.original.isNotBlank() }) {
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
        val updated = record.copy(pages = record.pages.toMutableList().also { it[idx] = updatedPage })
        if (updatedPage.status == PAGE_STATUS_FAILED || updatedPage.status == RUN_STATUS_TRANSLATION_FAILED) {
            store.saveRecord(updated)
            throw UserFacingException(updatedPage.error ?: "这一页还是没翻译成功，请稍后再试")
        }
        store.saveRecord(updated)
        AppLog.i("Chapter", "retry page ok chapter=$chapterId page=$pageNumber status=${updatedPage.status}")
        updated
    }

    private fun failNow(message: String) {
        generation++
        job?.cancel()
        job = null
        _state.value = ChapterJobState.Error(message)
    }

    private fun launchImport(initialMessage: String, block: suspend (Int) -> ImportOutcome) {
        generation++
        val gen = generation
        job?.cancel()
        _state.value = ChapterJobState.Working(initialMessage)
        job = scope.launch {
            try {
                val outcome = block(gen)
                if (gen == generation) {
                    _state.value = ChapterJobState.Done(
                        chapterId = outcome.chapterId,
                        title = outcome.title,
                        pageCount = outcome.pageCount,
                        notice = outcome.notice,
                    )
                }
            } catch (e: CancellationException) {
                if (gen == generation) _state.value = ChapterJobState.Idle
                throw e
            } catch (t: Throwable) {
                AppLog.e("Chapter", "import failed: ${t.friendlyMessage()}")
                if (gen == generation) _state.value = ChapterJobState.Error(t.friendlyMessage())
            }
        }
    }

    private suspend fun importFromUrl(url: String, gen: Int): ImportOutcome {
        ensureKey()
        progress(gen, "正在读取网页…")
        val page = fetcher.fetchHtmlResilient(url)
        currentCoroutineContext().ensureActive()
        progress(gen, "正在分析这一话的图片…")
        var extracted = ChapterExtractor.extract(page.html, page.finalUrl)
        // 新版 wnacg 阅读页（photos-slide-aid-xxx.html）正文由脚本渲染，HTML 里只有两份广告图；
        // 真正的整话图片列表在同域的 photos-item-aid-xxx.html（mReader.initData）。再取一次。
        val readerDataUrl = ChapterExtractor.readerDataUrl(page.html, page.finalUrl)
        if (readerDataUrl != null && extracted.images.size < 3) {
            progress(gen, "正在读取这一话的图片列表…")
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
                    cookieProvider = null,
                    userAgent = null,
                    gen = gen,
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
            cookieProvider = null,
            userAgent = null,
            gen = gen,
            requestedUrl = url,
        )
    }

    private suspend fun importCandidates(
        candidates: List<String>,
        pageUrl: String,
        title: String,
        cookieProvider: ((String) -> String?)?,
        userAgent: String?,
        gen: Int,
        requestedUrl: String?,
    ): ImportOutcome {
        ensureKey()
        val requested = requestedUrl?.trim().takeIf { !it.isNullOrEmpty() } ?: pageUrl
        val existing = store.findRecordByUrl(pageUrl, requested)
        val resumed = existing != null
        val chapterId = existing?.chapterId ?: UUID.randomUUID().toString().replace("-", "").take(12)
        var record: ChapterRecord = if (existing != null) {
            existing.copy(
                sourceUrl = pageUrl,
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
        if (resumed) {
            AppLog.i("Chapter", "resume chapter=$chapterId pages=$pagesBefore done=$doneBefore")
            progress(gen, "已找到上次进度：共 $pagesBefore 页（已完成 $doneBefore 页），正在检查新图片…")
        }

        val scanList = candidates.distinct().take(MAX_CANDIDATE_SCAN)
        // 按「域名 + 路径」匹配已保存的页图：CDN 链接的签名/时间戳查询参数变了也能认出是同一张
        val knownImageKeys = record.pages.mapNotNull { it.imageUrl }.map { ChapterResume.imageKey(it) }.toMutableSet()
        var truncated = false
        try {
            store.prepare(chapterId)
            if (existing != null && record != existing) {
                // 把最新的最终地址/最初链接写回，后续同样的链接能继续匹配
                store.saveRecord(record)
            }

            // 1) 后台下载新页：已经在记录里的图片地址直接跳过（续翻不重下）；每取到一页就落盘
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
                    gen,
                    "${head}正在后台取图：已有 ${record.pages.size} 页（检查第 ${ci + 1}/${scanList.size} 张）…",
                    ci + 1,
                    scanList.size,
                )
                val bytes = try {
                    fetcher.downloadImage(
                        candidate,
                        referer = pageUrl,
                        cookie = cookieProvider?.invoke(candidate),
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
                record = record.copy(
                    pages = record.pages + ChapterPage(
                        index = index,
                        imageFile = "pages/$fileName",
                        width = w,
                        height = h,
                        status = PAGE_STATUS_PENDING,
                        imageUrl = candidate,
                    ),
                )
                knownImageKeys.add(key)
                store.saveRecord(record)
            }

            if (record.pages.isEmpty()) {
                throw UserFacingException(
                    "这个网页里没能取到可用的漫画图片（可能是登录墙、占位图或图片被加密）。" +
                        "可以改用「用内置浏览器取图」打开并登录后再提取。",
                )
            }

            // 2) 逐页本地 OCR：已译好的页、已存过 OCR 文字块的页都跳过；每页做完立刻落盘
            val snapshot = record.pages.toList()
            for (page in snapshot) {
                currentCoroutineContext().ensureActive()
                if (!ChapterResume.needsOcr(page)) continue
                progress(gen, "正在识别第 ${page.index}/${record.pages.size} 页…", page.index, record.pages.size)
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
                record = record.copy(pages = record.pages.map { if (it.index == page.index) processed else it })
                store.saveRecord(record)
            }

            // 3) 只把还没译好的页合并成小批次翻译（≤4 页 / 60 块 / 5000 字），已译好的页不重发
            val pending = record.pages.filter { ChapterResume.needsTranslation(it) }
            val groups = ChapterBatching.plan(pending)
            var consecutiveFailedPages = 0
            for (group in groups) {
                currentCoroutineContext().ensureActive()
                val first = group.first().index
                val last = group.last().index
                val totalPages = record.pages.size
                val stageLabel = if (first == last) {
                    "第 $first/$totalPages 页"
                } else {
                    "第 $first-$last 页（共 $totalPages 页）"
                }
                progress(gen, "正在翻译$stageLabel…", last, totalPages)

                val combined = ArrayList<TextBlock>()
                for (p in group) {
                    for (b in p.blocks) {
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
                            progress(gen, "正在翻译$stageLabel（第 $done/$total 批）…", last, totalPages)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    errorMessage = t.friendlyMessage()
                    AppLog.e("Chapter", "translate group failed pages=$first-$last: $errorMessage")
                }

                var failedInGroup = 0
                for (p in group) {
                    val updatedPage = if (translations == null) {
                        p.copy(
                            status = RUN_STATUS_TRANSLATION_FAILED,
                            blocks = p.blocks,
                            error = errorMessage ?: "翻译失败，请重试",
                        )
                    } else {
                        val runBlocks = p.blocks.map { b ->
                            val zh = translations?.get(pageBlockKey(p.index, b.id))?.trim()?.ifEmpty { null }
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
                    record = record.copy(pages = record.pages.map { if (it.index == p.index) updatedPage else it })
                }
                store.saveRecord(record)

                if (failedInGroup > 0) {
                    consecutiveFailedPages += failedInGroup
                    val err = errorMessage ?: "翻译结果为空，请重试"
                    if (isFatalMessage(errorMessage.orEmpty())) throw UserFacingException(errorMessage!!)
                    if (consecutiveFailedPages >= 3) throw UserFacingException("连续几页都失败了：$err")
                } else {
                    consecutiveFailedPages = 0
                }
            }

            val failedCount = record.pages.count { ChapterResume.isFailed(it) }
            val totalPages = record.pages.size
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
            if (failedCount > 0) notices.add("有 $failedCount 页没翻译成功，可在阅读页点「重试本页」，或之后用同一链接继续")
            AppLog.i("Chapter", "import done chapter=$chapterId pages=$totalPages failed=$failedCount resumed=$resumed")
            store.cleanup(keep = KEEP_CHAPTERS, activeId = chapterId)
            return ImportOutcome(
                chapterId = chapterId,
                title = record.title.ifBlank { title },
                pageCount = totalPages,
                notice = notices.joinToString("；").ifBlank { null },
            )
        } catch (t: Throwable) {
            // 关键：只有一页都没取到的新章节才清理；已经取到/译好的进度必须保留，供同一链接续翻。
            if (record.pages.isEmpty()) runCatching { store.delete(chapterId) }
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

    private fun progress(gen: Int?, message: String, current: Int = 0, total: Int = 0) {
        if (gen != null && gen == generation) {
            _state.value = ChapterJobState.Working(message, current, total)
        }
    }

    private fun hostOf(url: String): String = try {
        URI(url).host?.takeIf { it.isNotBlank() } ?: "网页漫画"
    } catch (t: Throwable) {
        "网页漫画"
    }
}

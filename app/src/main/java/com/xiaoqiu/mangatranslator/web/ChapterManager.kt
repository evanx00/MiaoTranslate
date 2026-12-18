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

const val MAX_CHAPTER_PAGES = 80
private const val MAX_CANDIDATE_SCAN = 160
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
 * 2. 后台下载图片 → 逐张筛掉图标/广告 → 规范化存到本地缓存；
 * 3. 逐页本地 OCR，记下每页文字块并落盘；
 * 4. 把相邻几页的文字块合并成不超过单次上限的批次发给 DeepSeek（更省请求、上下文更连贯），
 *    逐页写回翻译结果并落盘；
 * 5. 全部处理完进入 Done，UI 从阅读页第 1 页开始展示译文覆盖。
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

    /** 直接贴网页链接：后台直接取图（无需打开网页、不剧透）。 */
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
            importCandidates(clean, base, cleanTitle, cookieProvider, userAgent, gen)
        }
    }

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
            ?: throw UserFacingException("这一话的缓存已经失效，请重新翻译这个网页")
        val idx = record.pages.indexOfFirst { it.index == pageNumber }
        if (idx < 0) throw UserFacingException("找不到这一页，可能缓存已更新")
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
        val page = fetcher.fetchHtml(url)
        currentCoroutineContext().ensureActive()
        progress(gen, "正在分析这一话的图片…")
        val extracted = ChapterExtractor.extract(page.html, page.finalUrl)
        val title = extracted.title?.trim().orEmpty().take(80).ifBlank { hostOf(page.finalUrl) }
        AppLog.i("Chapter", "html fetched images=${extracted.images.size}")
        if (extracted.images.isEmpty()) {
            throw UserFacingException(
                "这个网页里没找到漫画图片：可能需要登录、页面是脚本动态加载的，或图片被加密。" +
                    "可以改用「用内置浏览器取图」：在里面打开并登录后，再点「提取本话」。",
            )
        }
        return importCandidates(
            extracted.images,
            page.finalUrl,
            title,
            cookieProvider = null,
            userAgent = null,
            gen = gen,
        )
    }

    private suspend fun importCandidates(
        candidates: List<String>,
        pageUrl: String,
        title: String,
        cookieProvider: ((String) -> String?)?,
        userAgent: String?,
        gen: Int,
    ): ImportOutcome {
        ensureKey()
        val chapterId = UUID.randomUUID().toString().replace("-", "").take(12)
        val source = settings.sourceLanguage
        val highQuality = settings.ocrHighQuality
        store.prepare(chapterId)

        val scanList = candidates.distinct().take(MAX_CANDIDATE_SCAN)
        val pageMeta = ArrayList<ChapterPage>()
        var truncated = false
        try {
            // 1) 后台下载 + 筛选 + 规范化保存（不展示原图）
            for ((ci, candidate) in scanList.withIndex()) {
                if (pageMeta.size >= MAX_CHAPTER_PAGES) {
                    truncated = true
                    break
                }
                currentCoroutineContext().ensureActive()
                progress(
                    gen,
                    "正在后台取图：已取到 ${pageMeta.size} 页（检查第 ${ci + 1}/${scanList.size} 张）…",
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
                val index = pageMeta.size + 1
                val fileName = String.format(Locale.US, "page_%03d.jpg", index)
                try {
                    store.savePageJpeg(chapterId, fileName, bmp)
                } catch (t: Throwable) {
                    bmp.recycle()
                    throw UserFacingException("保存页面图片失败，请检查手机存储空间", t)
                }
                bmp.recycle()
                pageMeta.add(
                    ChapterPage(
                        index = index,
                        imageFile = "pages/$fileName",
                        width = w,
                        height = h,
                        status = PAGE_STATUS_PENDING,
                    ),
                )
            }

            if (pageMeta.isEmpty()) {
                throw UserFacingException(
                    "这个网页里没能取到可用的漫画图片（可能是登录墙、占位图或图片被加密）。" +
                        "可以改用「用内置浏览器取图」打开并登录后再提取。",
                )
            }

            var record = ChapterRecord(
                chapterId = chapterId,
                createdAt = System.currentTimeMillis(),
                title = title,
                sourceUrl = pageUrl,
                sourceLanguage = source.code,
                pages = pageMeta,
            )
            store.saveRecord(record)

            // 2) 逐页本地 OCR。识别结果（原文块与坐标）先写进记录，翻译阶段只再发文字。
            for (page in pageMeta) {
                currentCoroutineContext().ensureActive()
                progress(gen, "正在识别第 ${page.index}/${pageMeta.size} 页…", page.index, pageMeta.size)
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

            // 3) 把相邻页合并成小批次翻译：每批尽量不超过单次 60 块 / 5000 字，最多 4 页。
            val pending = record.pages.filter { it.status == PAGE_STATUS_PENDING && it.blocks.isNotEmpty() }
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

            val failedCount = record.pages.count {
                it.status == RUN_STATUS_TRANSLATION_FAILED || it.status == PAGE_STATUS_FAILED
            }
            val notices = ArrayList<String>()
            if (truncated) notices.add("图片较多，本次只取了前 $MAX_CHAPTER_PAGES 页")
            if (failedCount > 0) notices.add("有 $failedCount 页没翻译成功，可在阅读页点「重试本页」")
            AppLog.i("Chapter", "import done chapter=$chapterId pages=${record.pages.size} failed=$failedCount truncated=$truncated")
            store.cleanup(keep = KEEP_CHAPTERS, activeId = chapterId)
            return ImportOutcome(
                chapterId = chapterId,
                title = title,
                pageCount = record.pages.size,
                notice = notices.joinToString("；").ifBlank { null },
            )
        } catch (t: Throwable) {
            store.delete(chapterId)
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

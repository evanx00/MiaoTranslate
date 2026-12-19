package com.xiaoqiu.mangatranslator.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChapterStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun record(id: String = "chapter1"): ChapterRecord = ChapterRecord(
        chapterId = id,
        createdAt = 1000L,
        title = "测试话",
        sourceUrl = "https://example.com/ch/1",
        sourceLanguage = "ja",
        requestedUrl = "https://example.com/ch/1",
        pages = listOf(
            ChapterPage(index = 1, imageFile = "pages/page_001.jpg", width = 800, height = 1200, status = RUN_STATUS_OK, imageUrl = "https://img.example.com/1.jpg"),
            ChapterPage(index = 2, imageFile = "pages/page_002.jpg", width = 800, height = 1200, status = PAGE_STATUS_PENDING, imageUrl = "https://img.example.com/2.jpg"),
        ),
    )

    @Test
    fun updateRecord_mergesConcurrentStyleUpdatesWithoutLosingFields() {
        val store = ChapterStore(temp.root)
        store.saveRecord(record())

        // 后台任务先读到旧记录（模拟它手里握着一份内存快照）
        val staleSnapshot = store.loadRecord("chapter1")
        assertNotNull(staleSnapshot)

        // 阅读页在旧快照之后给第 1 页补译，追加了一个新块
        val afterSupplement = store.updateRecord("chapter1") { latest ->
            latest.copy(
                pages = latest.pages.map { p ->
                    if (p.index == 1) {
                        p.copy(
                            blocks = p.blocks + RunBlock(
                                id = "m1", left = 10f, top = 20f, right = 110f, bottom = 80f,
                                original = "こんにちは", translation = "你好", failed = false,
                            ),
                        )
                    } else {
                        p
                    }
                },
            )
        }
        assertNotNull(afterSupplement)

        // 后台任务只按页号更新第 2 页（不是把 staleSnapshot 整份写回）
        val afterWorker = store.updateRecord("chapter1") { latest ->
            latest.copy(
                pages = latest.pages.map { p ->
                    if (p.index == 2) {
                        p.copy(
                            status = RUN_STATUS_TRANSLATION_FAILED,
                            blocks = listOf(RunBlock(id = "b1", left = 1f, top = 2f, right = 3f, bottom = 4f, original = "テスト")),
                            error = "翻译失败",
                        )
                    } else {
                        p
                    }
                },
            )
        }

        val finalRecord = store.loadRecord("chapter1")
        assertEquals(finalRecord, afterWorker)
        val page1 = finalRecord!!.pages.first { it.index == 1 }
        val page2 = finalRecord.pages.first { it.index == 2 }
        assertEquals(1, page1.blocks.size)
        assertEquals("你好", page1.blocks.single().translation)
        assertEquals(RUN_STATUS_OK, page1.status)
        assertEquals(RUN_STATUS_TRANSLATION_FAILED, page2.status)
        assertEquals("翻译失败", page2.error)
    }

    @Test
    fun updateRecord_missingChapterReturnsNullAndDoesNotCreateFile() {
        val store = ChapterStore(temp.root)
        assertNull(store.updateRecord("missing") { it.copy(title = "x") })
        assertNull(store.loadRecord("missing"))
        assertTrue(!store.chapterDir("missing").exists())
    }

    @Test
    fun record_roundTripsNewSupplementBlocksAndOldFields() {
        val store = ChapterStore(temp.root)
        val original = record("chapter2").let { rec ->
            rec.copy(
                pages = listOf(
                    rec.pages[0].copy(
                        status = RUN_STATUS_NO_TEXT,
                        blocks = listOf(
                            RunBlock(id = "m1", left = 1f, top = 2f, right = 30f, bottom = 40f, original = "テスト", translation = "测试", failed = false),
                        ),
                    ),
                    rec.pages[1],
                ),
            )
        }
        store.saveRecord(original)
        val loaded = store.loadRecord("chapter2")
        assertEquals(original, loaded)
        assertEquals("测试", loaded!!.pages[0].blocks.single().translation)
        assertEquals("https://img.example.com/2.jpg", loaded.pages[1].imageUrl)
    }
}

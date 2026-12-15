package com.xiaoqiu.mangatranslator.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class ScrollMatcherTest {

    private val cols = 24

    private fun contentRow(index: Int): IntArray =
        IntArray(cols) { c -> Random(index.toLong() * 1_000_003L + c * 7919L).nextInt(180) + 20 }

    private fun headerRow(y: Int): IntArray = IntArray(cols) { c -> 230 - c - (y % 3) }

    private fun footerRow(y: Int): IntArray = IntArray(cols) { c -> 10 + c + (y % 2) }

    private fun buildScreen(height: Int, header: Int, footer: Int, contentOffset: Int): Array<IntArray> =
        Array(height) { y ->
            when {
                y < header -> headerRow(y)
                y >= height - footer -> footerRow(y)
                else -> contentRow(contentOffset + (y - header))
            }
        }

    @Test
    fun detectsStaticBandsAndScrollDelta() {
        val prev = buildScreen(400, 30, 20, 0)
        val next = buildScreen(400, 30, 20, 200)
        val bands = ScrollMatcher.detectStaticBands(prev, next)
        assertEquals(30, bands.top)
        assertEquals(20, bands.bottom)
        val match = ScrollMatcher.findScrollDelta(
            prev = prev,
            next = next,
            topSkip = bands.top + 2,
            bottomSkip = bands.bottom + 2,
            minDelta = 40,
            maxDelta = 340,
        )
        assertNotNull(match)
        assertEquals(200, match!!.delta)
        assertTrue("score=${match.score}", match.score < 2f)
    }

    @Test
    fun sameScreensMeanNoScroll() {
        val prev = buildScreen(400, 30, 20, 0)
        val next = buildScreen(400, 30, 20, 0)
        val match = ScrollMatcher.findScrollDelta(prev, next, 32, 22, 40, 340)
        assertNull(match)
    }

    @Test
    fun smallHeaderChangeIsTolerated() {
        val prev = buildScreen(400, 30, 20, 0)
        val next = buildScreen(400, 30, 20, 180).also { rows ->
            // 模拟状态栏时钟/图标变化：顶部有 5 行不同
            for (y in 4..8) rows[y] = IntArray(cols) { 60 + it }
        }
        val bands = ScrollMatcher.detectStaticBands(prev, next)
        assertEquals(30, bands.top)
        val match = ScrollMatcher.findScrollDelta(prev, next, bands.top + 2, bands.bottom + 2, 40, 340)
        assertNotNull(match)
        assertEquals(180, match!!.delta)
    }

    @Test
    fun worksWithoutChrome() {
        val prev = buildScreen(400, 0, 0, 0)
        val next = buildScreen(400, 0, 0, 150)
        val bands = ScrollMatcher.detectStaticBands(prev, next)
        assertEquals(0, bands.top)
        assertEquals(0, bands.bottom)
        val match = ScrollMatcher.findScrollDelta(prev, next, 2, 2, 40, 340)
        assertNotNull(match)
        assertEquals(150, match!!.delta)
    }

    @Test
    fun rowDiffBasic() {
        assertEquals(0f, ScrollMatcher.rowDiff(intArrayOf(1, 2, 3), intArrayOf(1, 2, 3)), 0.001f)
        assertEquals(5f, ScrollMatcher.rowDiff(intArrayOf(10, 20), intArrayOf(20, 20)), 0.001f)
    }

    @Test
    fun fullHeightBaseStripKeepsPreviousOwnedByStrips() {
        // 没有固定栏时 cropRows 会返回上一屏本身：它已经收进拼图条列表，不能再回收。
        val previousScreen = Any()
        val baseStrip = previousScreen
        assertFalse(ScrollCapture.shouldRecyclePrevious(baseStrip, previousScreen))
        // 裁过头尾时是新 Bitmap，上一屏用完即可回收。
        assertTrue(ScrollCapture.shouldRecyclePrevious(Any(), previousScreen))
        // 没有任何可保留的 base 时，上一屏也应由循环回收。
        assertTrue(ScrollCapture.shouldRecyclePrevious(null, previousScreen))
    }
}

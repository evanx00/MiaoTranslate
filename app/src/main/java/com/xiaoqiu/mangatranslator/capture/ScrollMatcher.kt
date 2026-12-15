package com.xiaoqiu.mangatranslator.capture

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 滚屏拼接的纯算法部分（不依赖 Android，可单元测试）：
 * - detectStaticBands：比较相邻两屏同一行，找出顶部/底部不动的固定栏（状态栏、标题栏、底部导航条等）
 * - findScrollDelta：在内容区域里搜索下一屏相对上一屏的滚动位移（重叠匹配）
 */
object ScrollMatcher {

    data class StaticBands(val top: Int, val bottom: Int)

    data class ScrollDelta(val delta: Int, val score: Float)

    fun detectStaticBands(
        prev: Array<IntArray>,
        next: Array<IntArray>,
        staticDiffThreshold: Float = 10f,
        maxGap: Int = 24,
        maxTopRatio: Float = 0.22f,
        maxBottomRatio: Float = 0.16f,
        maxTotalRatio: Float = 0.40f,
    ): StaticBands {
        val h = min(prev.size, next.size)
        if (h <= 0) return StaticBands(0, 0)
        fun diff(y: Int): Float = rowDiff(prev[y], next[y])

        var lastStatic = -1
        var gap = 0
        val topLimit = (h * maxTopRatio).toInt()
        var y = 0
        while (y < topLimit) {
            if (diff(y) <= staticDiffThreshold) {
                lastStatic = y
                gap = 0
            } else {
                gap++
                if (gap > maxGap) break
            }
            y++
        }
        var top = if (lastStatic >= 0) lastStatic + 1 else 0

        var bottomLastStatic = -1
        gap = 0
        val bottomLimit = (h * maxBottomRatio).toInt()
        y = h - 1
        var steps = 0
        while (steps < bottomLimit) {
            if (diff(y) <= staticDiffThreshold) {
                bottomLastStatic = y
                gap = 0
            } else {
                gap++
                if (gap > maxGap) break
            }
            y--
            steps++
        }
        var bottom = if (bottomLastStatic >= 0) h - bottomLastStatic else 0
        if (top + bottom > h * maxTotalRatio) bottom = 0
        if (top < 4) top = 0
        if (bottom < 4) bottom = 0
        return StaticBands(top, bottom)
    }

    fun findScrollDelta(
        prev: Array<IntArray>,
        next: Array<IntArray>,
        topSkip: Int,
        bottomSkip: Int,
        minDelta: Int,
        maxDelta: Int,
        scoreThreshold: Float = 16f,
        coarseStep: Int = 1,
    ): ScrollDelta? {
        val h = min(prev.size, next.size)
        if (h <= 0) return null
        val cols = min(prev[0].size, next[0].size)
        if (cols <= 0) return null
        val lo = max(1, minDelta)
        val hi = min(maxDelta, h - bottomSkip - topSkip - 8)
        if (hi < lo) return null

        fun scoreAt(dy: Int): Float {
            val y0 = max(topSkip, 0)
            val y1 = h - bottomSkip - dy - 1
            if (y1 - y0 < 20) return Float.MAX_VALUE
            val rows = y1 - y0 + 1
            val step = max(1, rows / 120)
            var sum = 0.0
            var count = 0
            var y = y0
            while (y <= y1) {
                val a = prev[y + dy]
                val b = next[y]
                for (c in 0 until cols) sum += abs(a[c] - b[c])
                count += cols
                y += step
            }
            return if (count == 0) Float.MAX_VALUE else (sum / count).toFloat()
        }

        var bestDy = -1
        var bestScore = Float.MAX_VALUE
        var dy = lo
        while (dy <= hi) {
            val s = scoreAt(dy)
            if (s < bestScore) {
                bestScore = s
                bestDy = dy
            }
            dy += coarseStep
        }
        if (bestDy < 0) return null
        val refineLo = max(lo, bestDy - coarseStep)
        val refineHi = min(hi, bestDy + coarseStep)
        for (d in refineLo..refineHi) {
            val s = scoreAt(d)
            if (s < bestScore) {
                bestScore = s
                bestDy = d
            }
        }
        return if (bestScore <= scoreThreshold) ScrollDelta(bestDy, bestScore) else null
    }

    fun rowDiff(a: IntArray, b: IntArray): Float {
        val n = min(a.size, b.size)
        if (n == 0) return 0f
        var sum = 0
        for (i in 0 until n) sum += abs(a[i] - b[i])
        return sum.toFloat() / n
    }
}

package com.xiaoqiu.mangatranslator.render

import android.graphics.RectF

data class OverlayItem(
    val id: String,
    val original: String,
    val translation: String,
    /** 底衬外框（位图坐标） */
    val box: RectF,
    /** 文字区域（位图坐标） */
    val inner: RectF,
    val background: Int,
    val foreground: Int,
    /** 位图坐标下的字号 */
    val fontSize: Float,
    /** 圆角半径（位图坐标） */
    val radius: Float,
    val vertical: Boolean,
    /** 横排：按行切好的文字 */
    val lines: List<String>,
    /** 竖排：从右到左每一列的文字 */
    val columns: List<String>,
)

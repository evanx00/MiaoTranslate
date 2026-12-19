package com.xiaoqiu.mangatranslator.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/** 应用内展示的开发者信息与反倒卖声明（请勿随意修改署名）。 */
object AboutInfo {
    const val APP_NAME = "译阅喵"
    const val APP_NAME_EN = "MiaoTranslate"
    const val VERSION = "1.5.0"
    const val AUTHOR = "雪澌"
    const val AI_NAME = "小依（AI）"
    const val EMAIL = "3091752783q@gmail.com"

    const val ANTI_RESALE =
        "本应用由雪澌与小依（AI）用心制作，免费分享给诸位同志使用。请勿倒卖、付费转售或二次打包牟利；" +
            "如果你是通过付费购买得到的，说明你被骗了，请发邮件联系作者。"

    const val PRIVACY =
        "截图、网页整话取到的图片与翻译结果只在本机处理/缓存，只有识别出的文字会发给 DeepSeek 翻译；翻译结果仅供个人阅读学习，请支持正版漫画。"

    fun copyEmail(context: Context): Boolean = runCatching {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("邮箱", EMAIL))
        true
    }.getOrDefault(false)
}

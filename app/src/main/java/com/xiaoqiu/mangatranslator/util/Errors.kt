package com.xiaoqiu.mangatranslator.util

open class UserFacingException(message: String, cause: Throwable? = null) : Exception(message, cause)

class MissingApiKeyException : UserFacingException("还没有填写 DeepSeek API Key，请先到「设置」里填好")

class TranslationException(message: String) : UserFacingException(message)

class OcrException(message: String) : UserFacingException(message)

fun Throwable.friendlyMessage(): String = when (this) {
    is UserFacingException -> message ?: "操作失败，请重试"
    is java.net.UnknownHostException -> "网络好像不通，请检查网络后重试"
    is java.net.SocketTimeoutException -> "请求超时了，请稍后重试"
    is java.io.IOException -> "网络请求失败，请检查网络后重试"
    else -> "出了点小问题：${message ?: this.javaClass.simpleName}"
}

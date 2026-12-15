package com.xiaoqiu.mangatranslator.data

import kotlinx.serialization.Serializable

enum class SourceLanguage(val code: String, val label: String) {
    JA("ja", "日语"),
    EN("en", "英语");

    companion object {
        fun fromCode(code: String?): SourceLanguage = entries.firstOrNull { it.code == code } ?: JA
    }
}

enum class OverlayStyle(val code: String, val label: String) {
    AUTO("auto", "自动取色"),
    WHITE("white", "白底黑字"),
    DARK("dark", "黑底白字");

    companion object {
        fun fromCode(code: String?): OverlayStyle = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class PipelineStage { RECOGNIZING, TRANSLATING }

const val RUN_STATUS_OK = "ok"
const val RUN_STATUS_NO_TEXT = "no_text"
const val RUN_STATUS_TRANSLATION_FAILED = "translation_failed"

@Serializable
data class RunRecord(
    val runId: String,
    val createdAt: Long,
    val frameWidth: Int,
    val frameHeight: Int,
    val sourceLanguage: String,
    val targetLanguage: String = "zh-Hans",
    val status: String = RUN_STATUS_OK,
    val errorMessage: String? = null,
    val blocks: List<RunBlock> = emptyList(),
)

@Serializable
data class RunBlock(
    val id: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val original: String,
    val translation: String? = null,
    val failed: Boolean = false,
)

data class ProcessedRun(
    val runId: String,
    val framePath: String,
    val record: RunRecord,
)

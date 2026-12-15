package com.xiaoqiu.mangatranslator.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.xiaoqiu.mangatranslator.util.UserFacingException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 用 Android Keystore 里的 AES-GCM 密钥加密保存 DeepSeek API Key。
 * 密钥只存在本机，不硬编码、不写日志、不随 APK 分发。
 */
class KeyVault {

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (t: Throwable) {
            throw UserFacingException("无法安全保存 API Key（系统密钥库异常）：${t.message ?: "未知错误"}")
        }
    }

    fun decrypt(encoded: String): String {
        if (encoded.isBlank()) return ""
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH) return ""
            val iv = combined.copyOfRange(0, IV_LENGTH)
            val encrypted = combined.copyOfRange(IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (t: Throwable) {
            ""
        }
    }

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "mangatrans_api_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
    }
}

class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("mangatrans_settings", Context.MODE_PRIVATE)
    private val vault = KeyVault()

    var apiKey: String
        get() = vault.decrypt(prefs.getString(KEY_API_KEY, "").orEmpty())
        set(value) {
            prefs.edit().putString(KEY_API_KEY, vault.encrypt(value.trim())).apply()
        }

    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL)?.ifBlank { DEFAULT_BASE_URL } ?: DEFAULT_BASE_URL
        set(value) {
            prefs.edit().putString(KEY_BASE_URL, value.trim().ifBlank { DEFAULT_BASE_URL }).apply()
        }

    var model: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL)?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL
        set(value) {
            prefs.edit().putString(KEY_MODEL, value.trim().ifBlank { DEFAULT_MODEL }).apply()
        }

    var sourceLanguage: SourceLanguage
        get() = SourceLanguage.fromCode(prefs.getString(KEY_SOURCE_LANGUAGE, SourceLanguage.JA.code))
        set(value) {
            prefs.edit().putString(KEY_SOURCE_LANGUAGE, value.code).apply()
        }

    var overlayStyle: OverlayStyle
        get() = OverlayStyle.fromCode(prefs.getString(KEY_OVERLAY_STYLE, OverlayStyle.AUTO.code))
        set(value) {
            prefs.edit().putString(KEY_OVERLAY_STYLE, value.code).apply()
        }

    var onboardingDone: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()
        }

    /** 精细识别：放大 1.4 倍分块 OCR，小字更准，长图更慢。 */
    var ocrHighQuality: Boolean
        get() = prefs.getBoolean(KEY_OCR_HIGH_QUALITY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OCR_HIGH_QUALITY, value).apply()
        }

    /** 悬浮球闲置 3.5 秒后变半透明，点一下恢复。 */
    var ballAutoFade: Boolean
        get() = prefs.getBoolean(KEY_BALL_AUTO_FADE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BALL_AUTO_FADE, value).apply()
        }

    /** 结果页按钮 4 秒后自动隐藏，点空白处显示/隐藏。 */
    var resultAutoHide: Boolean
        get() = prefs.getBoolean(KEY_RESULT_AUTO_HIDE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_RESULT_AUTO_HIDE, value).apply()
        }

    /** 首次启动的开发者/反倒卖声明是否已确认。 */
    var aboutAcknowledged: Boolean
        get() = prefs.getBoolean(KEY_ABOUT_ACK, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ABOUT_ACK, value).apply()
        }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com"
        const val DEFAULT_MODEL = "deepseek-chat"
        private const val KEY_API_KEY = "api_key_enc"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_SOURCE_LANGUAGE = "source_language"
        private const val KEY_OVERLAY_STYLE = "overlay_style"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_OCR_HIGH_QUALITY = "ocr_high_quality"
        private const val KEY_BALL_AUTO_FADE = "ball_auto_fade"
        private const val KEY_RESULT_AUTO_HIDE = "result_auto_hide"
        private const val KEY_ABOUT_ACK = "about_acknowledged"
    }
}

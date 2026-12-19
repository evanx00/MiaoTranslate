package com.xiaoqiu.mangatranslator.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.xiaoqiu.mangatranslator.ui.theme.MangaTransTheme
import kotlinx.coroutines.flow.MutableStateFlow

enum class MainNav { HOME, ONBOARDING, SETTINGS, WEB }

class MainActivity : ComponentActivity() {

    private val navRequests = MutableStateFlow<MainNav?>(null)
    private val sharedImages = MutableStateFlow<Uri?>(null)
    private val sharedTexts = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        handleIntent(intent)
        setContent {
            MangaTransTheme {
                AppRoot(
                    navRequests = navRequests,
                    onNavConsumed = { navRequests.value = null },
                    sharedImages = sharedImages,
                    onSharedImageConsumed = { sharedImages.value = null },
                    sharedTexts = sharedTexts,
                    onSharedTextConsumed = { sharedTexts.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND) {
            val type = intent.type.orEmpty()
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            val image = extractSharedImage(intent)
            if (type.startsWith("text/") || (image == null && !text.isNullOrBlank())) {
                if (!text.isNullOrBlank()) sharedTexts.value = text
            } else if (image != null) {
                sharedImages.value = image
            }
        }
        when (intent.getStringExtra(EXTRA_NAV)) {
            NAV_ONBOARDING -> navRequests.value = MainNav.ONBOARDING
            NAV_SETTINGS -> navRequests.value = MainNav.SETTINGS
            NAV_HOME -> navRequests.value = MainNav.HOME
            NAV_WEB -> navRequests.value = MainNav.WEB
        }
    }

    private fun extractSharedImage(intent: Intent): Uri? {
        val direct: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (direct != null) return direct
        val clip = intent.clipData
        if (clip != null && clip.itemCount > 0) return clip.getItemAt(0).uri
        return null
    }

    companion object {
        const val EXTRA_NAV = "nav"
        const val NAV_HOME = "home"
        const val NAV_ONBOARDING = "onboarding"
        const val NAV_SETTINGS = "settings"
        const val NAV_WEB = "web"
    }
}

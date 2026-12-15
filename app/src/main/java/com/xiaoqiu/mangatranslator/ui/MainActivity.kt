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

enum class MainNav { HOME, ONBOARDING, SETTINGS }

class MainActivity : ComponentActivity() {

    private val navRequests = MutableStateFlow<MainNav?>(null)
    private val sharedImages = MutableStateFlow<Uri?>(null)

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
            extractSharedImage(intent)?.let { sharedImages.value = it }
        }
        when (intent.getStringExtra(EXTRA_NAV)) {
            NAV_ONBOARDING -> navRequests.value = MainNav.ONBOARDING
            NAV_SETTINGS -> navRequests.value = MainNav.SETTINGS
            NAV_HOME -> navRequests.value = MainNav.HOME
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
    }
}

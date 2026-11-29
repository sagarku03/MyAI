package com.jarvisai.assistant.ui.bubble

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.MainActivity
import com.example.ui.theme.JarvisHudTheme
import com.jarvisai.assistant.ui.chat.JarvisViewModelHolder
import com.jarvisai.assistant.voice.agy.VoiceCallLauncher
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * Floating/freeform multitasking window sharing the process's live [com.jarvisai.assistant.viewmodel.JarvisViewModel]
 * so users can chat, browse, edit code, or inspect terminal output in a small window over other apps.
 */
class FloatingChatActivity : ComponentActivity() {

    private var appFontScale: Float = 1f

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        appFontScale = com.jarvisai.assistant.theme.AppFontScale.applyTo(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val metrics = resources.displayMetrics
        val dialogWidth = (metrics.widthPixels * 0.88f).toInt().coerceAtLeast(320)
        val dialogHeight = (metrics.heightPixels * 0.72f).toInt().coerceAtLeast(420)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setLayout(dialogWidth, dialogHeight)
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.attributes = window.attributes.apply { dimAmount = 0.25f }

        val vm = JarvisViewModelHolder.get()
        if (vm == null) {
            startActivity(openFullIntent(this))
            finish()
            return
        }

        setContent {
            val settings by vm.userSettings.collectAsStateWithLifecycle()
            androidx.compose.runtime.CompositionLocalProvider(
                com.jarvisai.assistant.theme.LocalAppFontScale provides appFontScale,
                com.jarvisai.assistant.i18n.LocalLanguageVersion provides com.jarvisai.assistant.i18n.LanguageManager.version
            ) {
                JarvisHudTheme(themeMode = settings.themeMode) {
                    Surface(modifier = Modifier.fillMaxSize(), color = ComposeColor.Transparent) {
                        FloatingBubbleContent(
                            viewModel = vm,
                            onOpenFull = {
                                startActivity(openFullIntent(this@FloatingChatActivity))
                                finish()
                            },
                            onClose = { finish() }
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        VoiceCallLauncher.setAppVisible(true)
    }

    override fun onStop() {
        super.onStop()
        VoiceCallLauncher.setAppVisible(false)
    }

    companion object {
        fun openIntent(context: Context): Intent =
            Intent(context, FloatingChatActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }

        fun openFullIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }

        fun launchFloatingWindow(context: Context) {
            val intent = openIntent(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val opts = runCatching {
                    val metrics = context.resources.displayMetrics
                    val w = (metrics.widthPixels * 0.75f).toInt()
                    val h = (metrics.heightPixels * 0.58f).toInt()
                    val left = (metrics.widthPixels - w) / 2
                    val top = (metrics.heightPixels - h) / 4
                    ActivityOptions.makeBasic().setLaunchBounds(Rect(left, top, left + w, top + h))
                }.getOrNull()
                if (opts != null) {
                    val launched = runCatching { context.startActivity(intent, opts.toBundle()) }.isSuccess
                    if (launched) return
                }
            }
            runCatching { context.startActivity(intent) }
        }
    }
}

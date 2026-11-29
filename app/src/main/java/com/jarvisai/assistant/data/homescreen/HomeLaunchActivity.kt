package com.jarvisai.assistant.data.homescreen

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.example.MainActivity
import com.jarvisai.assistant.data.security.AppIntentKey

/**
 * Lightweight trampoline Activity used by Glance home-screen widgets and pinned desktop
 * shortcuts. Validates the per-install [AppIntentKey] signature before dispatching headless
 * scripts, launching floating windows, or forwarding navigation to [MainActivity].
 */
class HomeLaunchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dispatch(intent)
        finish()
    }

    private fun dispatch(intent: Intent?) {
        if (intent == null || !AppIntentKey.verify(this, intent)) return

        val kind = intent.getStringExtra(HomeLaunchers.EXTRA_KIND)
        when (kind) {
            HomeLaunchers.KIND_ACTION -> {
                when (HomeActionId.fromId(intent.getStringExtra(HomeLaunchers.EXTRA_ACTION))) {
                    HomeActionId.FLOATING -> {
                        HomeLaunchers.openFloating(this)
                        return
                    }
                    HomeActionId.SCRIPT -> {
                        val path = intent.getStringExtra(HomeLaunchers.EXTRA_SCRIPT_PATH).orEmpty()
                        if (path.isNotBlank()) {
                            HomeScripts.runByPath(this, path, foregroundTerminal = false)
                        }
                        return
                    }
                    else -> Unit
                }
            }
            HomeLaunchers.KIND_SCRIPT -> {
                val path = intent.getStringExtra(HomeLaunchers.EXTRA_SCRIPT_PATH).orEmpty()
                val inTerminal = intent.getBooleanExtra(HomeLaunchers.EXTRA_SCRIPT_TERMINAL, false)
                if (path.isNotBlank() && !inTerminal) {
                    HomeScripts.runByPath(this, path, foregroundTerminal = false)
                    return
                }
            }
        }

        // Forward verified route directly to MainActivity via both HomeRouter and the Intent
        HomeRouter.handle(this, intent)
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            putExtras(intent)
        }
        runCatching { startActivity(mainIntent) }
    }
}

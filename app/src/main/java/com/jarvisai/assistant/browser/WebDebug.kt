package com.jarvisai.assistant.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.example.BuildConfig
import java.util.concurrent.ConcurrentHashMap

/**
 * WebView debugging (DevTools) only while something in Agentra uses it.
 * Holders: `"plugins"` (an enabled plugin), `"cdp"` (`browser_mcp` DevTools sessions), `"rea"` (REA's DevTools bridge).
 * Turns off [IDLE_OFF_MS] after the last holder drops. Debug builds keep it on.
 */
object WebDebug {
    private const val IDLE_OFF_MS = 120_000L
    private val holders = ConcurrentHashMap.newKeySet<String>()
    private val main = Handler(Looper.getMainLooper())
    private val off = Runnable { if (holders.isEmpty()) apply(false) }

    fun hold(who: String) {
        holders.add(who)
        main.removeCallbacks(off)
        apply(true)
    }

    fun drop(who: String) {
        holders.remove(who)
        if (holders.isEmpty()) {
            main.removeCallbacks(off)
            main.postDelayed(off, IDLE_OFF_MS)
        }
    }

    fun set(who: String, on: Boolean) = if (on) hold(who) else drop(who)

    fun isHeld(who: String): Boolean = holders.contains(who)

    fun sync() {
        apply(holders.isNotEmpty())
    }

    private fun apply(on: Boolean) {
        val want = on || BuildConfig.DEBUG
        val run = Runnable { runCatching { WebView.setWebContentsDebuggingEnabled(want) } }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.postAtFrontOfQueue(run)
    }
}

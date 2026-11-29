package com.jarvisai.assistant.data.security

import android.content.Context
import android.content.Intent
import java.security.SecureRandom

/**
 * Per-process secret attached to PendingIntents (home-screen widgets, pinned shortcuts,
 * Quick Settings controls, notifications) so external apps crafting intents targeting
 * exported/internal Agentra activities cannot forge arbitrary navigation or script runs.
 */
object AppIntentKey {
    private const val PREF_FILE = "app_intent_key"
    private const val KEY = "k"
    private const val EXTRA = "agentra.intent_key"
    private const val BYTES = 16

    @Volatile
    private var cached: String? = null
    private val lock = Any()

    fun token(context: Context): String {
        cached?.let { return it }
        synchronized(lock) {
            cached?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY, null)?.takeIf { it.length == BYTES * 2 }
            val value = existing ?: run {
                val raw = ByteArray(BYTES).also { SecureRandom().nextBytes(it) }
                raw.joinToString("") { "%02x".format(it) }.also { prefs.edit().putString(KEY, it).commit() }
            }
            cached = value
            return value
        }
    }

    fun sign(context: Context, intent: Intent): Intent = intent.putExtra(EXTRA, token(context))

    fun verify(context: Context, intent: Intent?): Boolean {
        val given = intent?.getStringExtra(EXTRA) ?: return false
        return constantTimeEquals(given, token(context))
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}

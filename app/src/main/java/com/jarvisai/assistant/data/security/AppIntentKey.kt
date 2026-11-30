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
    const val EXTRA_SIG = "ai.agentra.extra.SIG"
    const val JARVIS_TALK = "jarvis-talk"
    const val VOICE_CALL = "voice-call"
    const val OPEN_OWN_URI = "open-own-uri"
    fun miniAppNotification(appId: String, tag: String, action: String) = "miniapp-notif:$appId:$tag:$action"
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

    fun rotate(context: Context) {
        synchronized(lock) {
            val raw = ByteArray(BYTES).also { SecureRandom().nextBytes(it) }
            val next = raw.joinToString("") { "%02x".format(it) }
            context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .edit().putString(KEY, next).commit()
            cached = next
        }
    }

    fun signature(context: Context, purpose: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(token(context).toByteArray(), "HmacSHA256"))
        return mac.doFinal(purpose.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun sign(context: Context, intent: Intent): Intent = intent.putExtra(EXTRA, token(context))

    fun sign(context: Context, intent: Intent, purpose: String): Intent =
        intent.putExtra(EXTRA_SIG, signature(context, purpose))

    fun verify(context: Context, intent: Intent?): Boolean {
        val given = intent?.getStringExtra(EXTRA) ?: return false
        return constantTimeEquals(given, token(context))
    }

    fun isTrusted(context: Context, intent: Intent?, purpose: String): Boolean {
        val given = intent?.getStringExtra(EXTRA_SIG) ?: return false
        return java.security.MessageDigest.isEqual(given.toByteArray(), signature(context, purpose).toByteArray())
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}

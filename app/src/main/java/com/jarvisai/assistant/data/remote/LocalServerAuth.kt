package com.jarvisai.assistant.data.remote

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Manages the per-install X-Device-Id key used by local CLI tools (`rish`, `android-su`),
 * MCP servers, and extension host processes talking to Agentra's embedded local server.
 */
object LocalServerAuth {
    private const val PREFS = "local_server_auth"
    private const val KEY = "key"

    @Volatile
    private var cached: String? = null

    fun key(context: Context): String {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val key = prefs.getString(KEY, null)?.takeIf { it.isNotBlank() } ?: run {
                val legacy = if (isFreshInstall(context)) "" else androidId(context)
                legacy.takeIf { it.length > 5 } ?: randomKey()
            }.also { prefs.edit().putString(KEY, it).commit() }
            cached = key
            return key
        }
    }

    fun rotate(context: Context): String = synchronized(this) {
        val key = randomKey()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, key).commit()
        cached = key
        key
    }

    fun matches(context: Context, presented: String?): Boolean {
        if (presented.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            presented.toByteArray(Charsets.UTF_8),
            key(context).toByteArray(Charsets.UTF_8)
        )
    }

    private fun randomKey(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun isFreshInstall(context: Context): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.firstInstallTime == info.lastUpdateTime
    }.getOrDefault(false)

    private fun androidId(context: Context): String = runCatching {
        android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
    }.getOrNull().orEmpty()
}

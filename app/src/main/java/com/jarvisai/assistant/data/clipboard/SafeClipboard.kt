package com.jarvisai.assistant.data.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import android.widget.Toast
import java.text.NumberFormat

/**
 * Guards clipboard writes against Android's Binder 1 MB TransactionTooLargeException
 * and tags sensitive values cleanly on Android 13+.
 */
object SafeClipboard {
    private const val TAG = "SafeClipboard"

    /** At most 250k UTF-16 chars (~500 KB) per binder transaction. */
    const val MAX_CHARS = 250_000

    private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun fits(text: CharSequence): Boolean = text.length <= MAX_CHARS

    fun copy(context: Context, label: CharSequence, text: CharSequence, sensitive: Boolean = false): Boolean {
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) {
            clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
        }
        return copy(context, clip)
    }

    fun copy(context: Context, clip: ClipData): Boolean {
        val chars = charsOf(clip)
        if (chars > MAX_CHARS) {
            val format = NumberFormat.getIntegerInstance()
            showError(context, "Too large to copy (${format.format(chars)} chars; limit ${format.format(MAX_CHARS)})")
            return false
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            showError(context, "Clipboard unavailable")
            return false
        }
        return try {
            clipboard.setPrimaryClip(clip)
            true
        } catch (e: Exception) {
            Log.w(TAG, "setPrimaryClip failed for $chars chars", e)
            showError(context, "Could not copy to clipboard")
            false
        }
    }

    private fun charsOf(clip: ClipData): Int {
        var total = 0L
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            total += (item.text?.length ?: 0) + (item.htmlText?.length ?: 0)
        }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun showError(context: Context, message: String) {
        val app = context.applicationContext ?: context
        val show = Runnable { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        if (Looper.myLooper() == Looper.getMainLooper()) show.run() else main.post(show)
    }
}

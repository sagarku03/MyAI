package com.jarvisai.assistant.data.security

import android.content.ClipData
import android.content.Context
import android.os.PersistableBundle
import com.jarvisai.assistant.data.clipboard.SafeClipboard

/**
 * Copies secrets (tokens, pairing codes, keys) with Android's sensitive flag so previews and
 * keyboard history omit them.
 */
object SecretClipboard {
    private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    fun copy(context: Context, label: String, text: String): Boolean {
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
        return SafeClipboard.copy(context, clip)
    }
}

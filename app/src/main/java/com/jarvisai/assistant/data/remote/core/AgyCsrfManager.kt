package com.jarvisai.assistant.data.remote.core

import android.util.Log
import com.jarvisai.assistant.agent.core.AgyOkHttpClient
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Lightweight holder for the AGY CSRF authentication token.
 * Populated directly by the Go Hub Supervisor over WebSocket / status updates
 * and synchronized with [AgyOkHttpClient].
 */
class AgyCsrfManager {
    companion object {
        private const val TAG = "AgyCsrfManager"
        val instance by lazy { AgyCsrfManager() }
    }

    private val _token = MutableStateFlow("")

    val token: String
        get() = _token.value

    private val _csrfEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val csrfEvents: SharedFlow<String> = _csrfEvents.asSharedFlow()

    fun getCsrfToken(hubUrl: String = "", forceRefresh: Boolean = false): String =
        getCsrfTokenSync(hubUrl, forceRefresh)

    fun getCsrfTokenSync(hubUrl: String = "", forceRefresh: Boolean = false): String {
        val current = token
        if (!forceRefresh && current.isNotBlank()) return current

        val target = hubUrl.trim()
        if (target.isNotBlank()) {
            val normalized = if (!target.startsWith("http://") && !target.startsWith("https://")) {
                "http://$target"
            } else {
                target
            }
            val parsed = (normalized.trimEnd('/') + "/").toHttpUrlOrNull()
            if (parsed != null) {
                if (forceRefresh) {
                    AgyOkHttpClient.invalidateCsrf(parsed)
                }
                val fetched = AgyOkHttpClient.getOrFetchCsrfToken(parsed)
                if (fetched.isNotBlank()) {
                    return fetched
                }
            }
        }
        return token
    }

    fun setCachedToken(hubUrl: String = "", newToken: String) {
        if (newToken.isNotBlank()) {
            _token.value = newToken
            Log.d(TAG, "[AgyCsrfManager] CSRF token updated (${newToken.take(8)}...)")
        }
    }

    fun clearToken(hubUrl: String? = null) {
        _token.value = ""
        if (!hubUrl.isNullOrBlank()) {
            val target = hubUrl.trim()
            val normalized = if (!target.startsWith("http://") && !target.startsWith("https://")) {
                "http://$target"
            } else {
                target
            }
            (normalized.trimEnd('/') + "/").toHttpUrlOrNull()?.let { AgyOkHttpClient.invalidateCsrf(it) }
        } else {
            AgyOkHttpClient.clearCsrfCache()
        }
    }

    /** Waits up to [timeoutMs] for a token (the hub reports it shortly after it starts); "" if none came. */
    suspend fun awaitToken(timeoutMs: Long): String =
        token.ifBlank { withTimeoutOrNull(timeoutMs) { _token.first { it.isNotBlank() } } ?: "" }

    /**
     * A request was rejected for its CSRF token. [usedToken] is the token it was sent with (null = unknown): the
     * cached token is only dropped when it is still that one so an in-flight older request cannot wipe a newer token.
     */
    fun notifyCsrfExpired(hubUrl: String = "", endpoint: String = "", usedToken: String? = null) {
        val current = token
        if (usedToken != null && usedToken != current) {
            Log.d(TAG, "[AgyCsrfManager] stale CSRF rejection on $endpoint (sent before current token): kept")
            return
        }
        Log.w(TAG, "[AgyCsrfManager] CSRF token expired on $endpoint")
        _token.compareAndSet(current, "")
        _csrfEvents.tryEmit("CSRF token expired on $endpoint")
    }
}

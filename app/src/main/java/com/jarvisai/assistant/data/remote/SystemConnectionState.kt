package com.jarvisai.assistant.data.remote

import androidx.compose.ui.graphics.Color
import com.jarvisai.assistant.data.preferences.AuthPreferences

enum class BridgeConnectionState {
    CONNECTED_READY,
    STREAMING,
    SPAWNING_INSTANCE,
    CONNECTING,
    RECONNECTING,
    OFFLINE_ERROR
}

enum class SystemStatus(
    val label: String,
    val colorHex: Long,
    val canSend: Boolean
) {
    OFFLINE("Offline", 0xFF9CA3AF, false),
    STARTING("Starting", 0xFFF59E0B, false),
    ACQUIRING_CSRF("Acquiring token", 0xFF06B6D4, false),
    CHECKING_AUTH("Checking auth", 0xFF3B82F6, true),
    UNAUTHENTICATED("Sign in required", 0xFFA855F7, true),
    READY("Ready", 0xFF22C55E, true),
    ERROR("Error", 0xFFEF4444, false);

    val dotColor: Color
        get() = Color(colorHex)
}

sealed class SystemConnectionState {
    abstract val status: SystemStatus

    object Offline : SystemConnectionState() {
        override val status: SystemStatus get() = SystemStatus.OFFLINE
    }

    data class Connected(
        val hubStatus: String = "idle",
        val hubUrl: String = AuthPreferences.currentHubUrl,
        val bridgeUrl: String = AuthPreferences.currentBridgeHttpUrl,
        val error: String? = null,
        override val isAuth: Boolean = true,
        val isAuthChecking: Boolean = false,
        val hasCsrfToken: Boolean = false
    ) : SystemConnectionState() {
        override val status: SystemStatus
            get() = when {
                error != null || hubStatus == "error" -> SystemStatus.ERROR
                hubStatus == "stopped" -> SystemStatus.OFFLINE
                hubStatus == "starting" || hubStatus == "idle" -> SystemStatus.STARTING
                hubStatus == "online" -> when {
                    !hasCsrfToken -> SystemStatus.ACQUIRING_CSRF
                    isAuthChecking -> SystemStatus.CHECKING_AUTH
                    !isAuth -> SystemStatus.UNAUTHENTICATED
                    else -> SystemStatus.READY
                }
                else -> SystemStatus.STARTING
            }
    }

    data class Error(val message: String) : SystemConnectionState() {
        override val status: SystemStatus get() = SystemStatus.ERROR
    }

    val isBridgeOnline: Boolean
        get() = this is Connected

    val isHubOnline: Boolean
        get() = status == SystemStatus.READY ||
            status == SystemStatus.CHECKING_AUTH ||
            status == SystemStatus.UNAUTHENTICATED ||
            status == SystemStatus.ACQUIRING_CSRF

    val isReady: Boolean
        get() = status == SystemStatus.READY

    open val isAuth: Boolean
        get() = status != SystemStatus.UNAUTHENTICATED

    val canSend: Boolean
        get() = status.canSend

    val dotColor: Color
        get() = status.dotColor

    val label: String
        get() = status.label
}

package com.jarvisai.assistant.agent.claude

import androidx.compose.ui.graphics.Color

/**
 * Claude Code health as the UI shows it (status dot, accounts, empty chat).
 */
enum class ClaudeStatus(
    val label: String,
    val colorHex: Long
) {
    CHECKING("Checking…", 0xFF3B82F6),
    BRIDGE_OFFLINE("Bridge offline", 0xFF9CA3AF),
    BRIDGE_OUTDATED("Restart needed", 0xFFF97316),
    NOT_INSTALLED("Claude Code not found", 0xFFF97316),
    SIGNED_OUT("Sign in required", 0xFFA855F7),
    SIGNING_IN("Signing in…", 0xFF06B6D4),
    READY("Ready", 0xFF22C55E),
    ERROR("Error", 0xFFEF4444);

    val dotColor: Color
        get() = Color(colorHex)

    val canSend: Boolean
        get() = this == READY || this == CHECKING || this == ERROR

    val isBlocking: Boolean
        get() = this == BRIDGE_OFFLINE || this == BRIDGE_OUTDATED || this == NOT_INSTALLED
}

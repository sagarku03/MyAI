package com.jarvisai.assistant.data.homescreen

import androidx.annotation.DrawableRes
import com.example.R

/**
 * Resolves vector drawable icons for home-screen Glance widgets, pinned shortcuts,
 * and Android Device Controls.
 */
object HomeIcons {
    @DrawableRes
    fun drawableFor(key: String?): Int = when (key?.lowercase()) {
        "add" -> R.drawable.ic_home_add
        "add_chat" -> R.drawable.ic_home_add_chat
        "apps", "mini_apps" -> R.drawable.ic_home_apps
        "browser" -> R.drawable.ic_home_browser
        "chat" -> R.drawable.ic_home_chat
        "check" -> R.drawable.ic_home_check
        "circle" -> R.drawable.ic_home_circle
        "code", "ide" -> R.drawable.ic_home_code
        "float", "floating" -> R.drawable.ic_home_float
        "folder", "files" -> R.drawable.ic_home_folder
        "notes" -> R.drawable.ic_home_notes
        "pin" -> R.drawable.ic_home_pin
        "refresh" -> R.drawable.ic_home_refresh
        "run", "run_manager", "script" -> R.drawable.ic_home_run
        "settings" -> R.drawable.ic_home_settings
        "task", "agent_hub" -> R.drawable.ic_home_task
        "terminal" -> R.drawable.ic_home_terminal
        "window" -> R.drawable.ic_home_window
        "mic", "voice_call" -> R.drawable.ic_jarvis_mic
        else -> R.drawable.ic_home_chat
    }
}

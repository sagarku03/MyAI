package com.jarvisai.assistant.ui.chat

import com.jarvisai.assistant.viewmodel.JarvisViewModel
import java.lang.ref.WeakReference

/**
 * Holds a weak reference to the active process-wide [JarvisViewModel] so secondary surfaces
 * like [com.jarvisai.assistant.ui.bubble.FloatingChatActivity] can share live chat state without
 * leaking the main Activity.
 */
object JarvisViewModelHolder {
    @Volatile
    private var ref: WeakReference<JarvisViewModel>? = null

    fun register(vm: JarvisViewModel) {
        ref = WeakReference(vm)
    }

    fun get(): JarvisViewModel? = ref?.get()
}

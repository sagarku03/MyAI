package com.jarvisai.assistant.agent

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Notices when an agent conversation finishes a turn, triggers a subtle vibration when enabled,
 * and emits [events] for downstream listeners.
 */
object ChatCompletionMonitor {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var started = false
    private var prefs: android.content.SharedPreferences? = null
    private lateinit var app: Application

    private val _vibrate = MutableStateFlow(true)
    val vibrate: StateFlow<Boolean> = _vibrate.asStateFlow()

    private val _events = MutableSharedFlow<Conversation>(extraBufferCapacity = 8)
    val events: SharedFlow<Conversation> = _events.asSharedFlow()

    fun setVibrate(on: Boolean) {
        _vibrate.value = on
        prefs?.edit()?.putBoolean("vibrate_on_complete", on)?.apply()
    }

    @Synchronized
    fun start(
        application: Application,
        conversationsFlow: Flow<List<Conversation>>,
        hubOnlineFlow: Flow<Boolean>
    ) {
        if (started) return
        started = true
        app = application
        prefs = application.getSharedPreferences("chat_alerts", Context.MODE_PRIVATE)
        _vibrate.value = prefs?.getBoolean("vibrate_on_complete", true) ?: true
        scope.launch { loop(conversationsFlow, hubOnlineFlow) }
    }

    private fun settleMs(c: Conversation): Long = if (c.agentKind != AgentKind.AGY) 300L else 1200L

    private suspend fun loop(
        conversationsFlow: Flow<List<Conversation>>,
        hubOnlineFlow: Flow<Boolean>
    ) {
        val busyState = HashMap<String, Boolean>()
        val pending = HashMap<String, Job>()
        combine(conversationsFlow, hubOnlineFlow) { convs, hubOnline -> convs to hubOnline }
            .collect { (convs, hubOnline) ->
                val seen = HashSet<String>()
                for (c in convs) {
                    seen += c.id
                    val busy = c.isRunning && (hubOnline || c.agentKind != AgentKind.AGY)
                    when {
                        busy -> {
                            busyState[c.id] = true
                            pending.remove(c.id)?.cancel()
                        }
                        busyState[c.id] == true && pending[c.id] == null -> {
                            pending[c.id] = scope.launch {
                                delay(settleMs(c))
                                pending.remove(c.id)
                                busyState[c.id] = false
                                onFinished(c)
                            }
                        }
                        else -> busyState.putIfAbsent(c.id, false)
                    }
                }
                pending.keys.filter { it !in seen }.forEach { pending.remove(it)?.cancel() }
                busyState.keys.retainAll(seen)
            }
    }

    fun notifyTurnCompleted(conversation: Conversation) {
        if (!started) return
        onFinished(conversation)
    }

    private fun onFinished(c: Conversation) {
        if (_vibrate.value) buzz()
        _events.tryEmit(c)
    }

    @Suppress("DEPRECATION")
    private fun buzz() {
        runCatching {
            if (!::app.isInitialized) return
            val v = app.getSystemService(Vibrator::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(28, 60)) else v.vibrate(28)
        }
    }
}

package com.jarvisai.assistant.crash

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Circular in-memory ring buffer recording the last 15 screen/activity transitions and active
 * coding agent for crash diagnostic reports. Keeps only screen/agent labels (never user text or paths).
 */
object CrashBreadcrumbs {
    private const val SIZE = 15

    private val times = LongArray(SIZE)
    private val events = arrayOfNulls<String>(SIZE)
    private var next = 0
    private var count = 0

    @Volatile
    private var started = 0

    @Volatile
    var chatAgent: String? = null

    fun add(event: String) {
        val clean = event.replace('\n', ' ').trim()
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(this) {
            times[next] = now
            events[next] = clean
            next = (next + 1) % SIZE
            if (count < SIZE) count++
        }
    }

    val isInForeground: Boolean get() = started > 0

    fun lines(): List<String> {
        val copyTimes = LongArray(SIZE)
        val copyEvents = arrayOfNulls<String>(SIZE)
        val n: Int
        val start: Int
        synchronized(this) {
            times.copyInto(copyTimes)
            events.copyInto(copyEvents)
            n = count
            start = (next - count + SIZE) % SIZE
        }
        val format = SimpleDateFormat("HH:mm:ss", Locale.US)
        return (0 until n).map { i ->
            val at = (start + i) % SIZE
            "${format.format(Date(copyTimes[at]))}  ${copyEvents[at]}"
        }
    }

    val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            started++
        }

        override fun onActivityResumed(activity: Activity) {
            add("${activity.javaClass.simpleName} shown")
        }

        override fun onActivityStopped(activity: Activity) {
            started = maxOf(0, started - 1)
            if (started == 0 && !activity.isChangingConfigurations) {
                add("app in background")
            }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}

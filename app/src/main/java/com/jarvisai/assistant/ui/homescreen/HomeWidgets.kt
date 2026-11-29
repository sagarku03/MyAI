package com.jarvisai.assistant.ui.homescreen

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import com.example.BuildConfig
import com.jarvisai.assistant.data.homescreen.HomePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Coordinates Glance home-widget updates and Android 15+ dynamic widget picker previews.
 */
object HomeWidgets {
    private const val TAG = "HomeWidgets"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun updateAllAsync(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching { ActionsWidget().updateAll(app) }.onFailure { Log.w(TAG, "ActionsWidget update: ${it.message}") }
            runCatching { ChatsWidget().updateAll(app) }.onFailure { Log.w(TAG, "ChatsWidget update: ${it.message}") }
            runCatching { ScriptsWidget().updateAll(app) }.onFailure { Log.w(TAG, "ScriptsWidget update: ${it.message}") }
        }
    }

    suspend fun updateActions(context: Context) {
        runCatching { ActionsWidget().updateAll(context.applicationContext) }
    }

    suspend fun updateChats(context: Context) {
        runCatching { ChatsWidget().updateAll(context.applicationContext) }
    }

    suspend fun updateScripts(context: Context) {
        runCatching { ScriptsWidget().updateAll(context.applicationContext) }
    }

    fun redrawOncePerVersion(context: Context) {
        val app = context.applicationContext
        val ver = BuildConfig.VERSION_CODE
        if (HomePrefs.lastWidgetVersion(app) == ver) return
        HomePrefs.markWidgetVersion(app, ver)
        updateAllAsync(app)
        publishPreviews(app)
    }

    fun publishPreviews(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val app = context.applicationContext
        scope.launch {
            val mgr = GlanceAppWidgetManager(app)
            runCatching { mgr.setWidgetPreviews(ActionsWidgetReceiver::class) }
            runCatching { mgr.setWidgetPreviews(ChatsWidgetReceiver::class) }
            runCatching { mgr.setWidgetPreviews(ScriptsWidgetReceiver::class) }
        }
    }
}

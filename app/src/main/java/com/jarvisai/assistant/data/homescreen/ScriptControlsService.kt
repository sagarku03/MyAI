package com.jarvisai.assistant.data.homescreen

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.controls.Control
import android.service.controls.ControlsProviderService
import android.service.controls.DeviceTypes
import android.service.controls.actions.ControlAction
import android.service.controls.templates.ControlButton
import android.service.controls.templates.ToggleTemplate
import androidx.annotation.RequiresApi
import com.example.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.Flow
import java.util.concurrent.SubmissionPublisher
import java.util.function.Consumer

/**
 * Android Device Controls (Quick Settings panel, Android 11+) service exposing Agentra
 * `~/.shortcuts` scripts as tappable tiles so scripts can be triggered straight from the shade.
 */
@RequiresApi(Build.VERSION_CODES.R)
class ScriptControlsService : ControlsProviderService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun createPublisherForAllAvailable(): Flow.Publisher<Control> {
        val publisher = SubmissionPublisher<Control>()
        scope.launch {
            runCatching {
                val scripts = HomeScripts.refresh(applicationContext)
                scripts.forEach { s -> publisher.submit(buildStateless(s)) }
            }
            publisher.close()
        }
        return publisher
    }

    override fun createPublisherFor(controlIds: MutableList<String>): Flow.Publisher<Control> {
        val publisher = SubmissionPublisher<Control>()
        scope.launch {
            runCatching {
                val byId = HomeScripts.refresh(applicationContext).associateBy { controlIdFor(it) }
                controlIds.forEach { id ->
                    byId[id]?.let { script -> publisher.submit(buildStateful(script, active = false, statusText = "Ready")) }
                }
            }
            publisher.close()
        }
        return publisher
    }

    override fun performControlAction(
        controlId: String,
        action: ControlAction,
        consumer: Consumer<Int>
    ) {
        consumer.accept(ControlAction.RESPONSE_OK)
        scope.launch {
            val scripts = HomeScripts.refresh(applicationContext)
            val script = scripts.firstOrNull { controlIdFor(it) == controlId } ?: return@launch
            HomeScripts.runInBackground(applicationContext, script)
        }
    }

    private fun controlIdFor(script: ShortcutScript): String = "agentra_script_${script.id.hashCode()}"

    private fun appPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        return PendingIntent.getActivity(this, 101, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun buildStateless(script: ShortcutScript): Control =
        Control.StatelessBuilder(controlIdFor(script), appPendingIntent())
            .setTitle(script.name)
            .setSubtitle(if (script.inTasksDir) "Background task" else "Terminal script")
            .setDeviceType(DeviceTypes.TYPE_GENERIC_START_STOP)
            .build()

    private fun buildStateful(script: ShortcutScript, active: Boolean, statusText: String): Control =
        Control.StatefulBuilder(controlIdFor(script), appPendingIntent())
            .setTitle(script.name)
            .setSubtitle(statusText)
            .setDeviceType(DeviceTypes.TYPE_GENERIC_START_STOP)
            .setStatus(Control.STATUS_OK)
            .setControlTemplate(
                ToggleTemplate(
                    controlIdFor(script),
                    ControlButton(active, "Run ${script.name}")
                )
            )
            .build()
}

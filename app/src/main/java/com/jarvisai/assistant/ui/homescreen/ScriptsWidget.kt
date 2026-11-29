package com.jarvisai.assistant.ui.homescreen

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.example.R
import com.jarvisai.assistant.data.homescreen.HomeScripts
import com.jarvisai.assistant.data.homescreen.ShortcutScript

private val KEY_SCRIPT_PATH = ActionParameters.Key<String>("script_path")
private val KEY_SCRIPT_TERMINAL = ActionParameters.Key<Boolean>("script_terminal")

class ScriptsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ScriptsWidget()
}

class RefreshScriptsCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        HomeScripts.refresh(context)
        HomeWidgets.updateScripts(context)
    }
}

class RunScriptCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val path = parameters[KEY_SCRIPT_PATH] ?: return
        val inTerm = parameters[KEY_SCRIPT_TERMINAL] ?: false
        HomeScripts.runByPath(context, path, foregroundTerminal = inTerm)
    }
}

class ScriptsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val list = HomeScripts.listSync(context)
        provideContent {
            GlanceTheme {
                ScriptsContent(scripts = list, isPreview = false)
            }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val demo = listOf(
            ShortcutScript("1", "backup.sh", "~/.shortcuts/backup.sh", inTasksDir = true),
            ShortcutScript("2", "dev-server.sh", "~/.shortcuts/dev-server.sh", inTasksDir = false)
        )
        provideContent {
            GlanceTheme {
                ScriptsContent(scripts = demo, isPreview = true)
            }
        }
    }
}

@Composable
private fun ScriptsContent(scripts: List<ShortcutScript>, isPreview: Boolean) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(20.dp)
            .background(WidgetUi.bgOuter)
            .padding(12.dp)
    ) {
        WidgetUi.HeaderRow(
            title = "Scripts",
            iconRes = R.drawable.ic_home_run,
            trailingActionIcon = R.drawable.ic_home_refresh,
            trailingContentDesc = "Refresh scripts",
            onTrailingClick = if (isPreview) null else actionRunCallback<RefreshScriptsCallback>()
        )
        Spacer(GlanceModifier.height(8.dp))

        if (scripts.isEmpty()) {
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .cornerRadius(14.dp)
                    .background(WidgetUi.bgCard)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Add scripts to ~/.shortcuts (or ~/.shortcuts/tasks for background).",
                    style = TextStyle(color = WidgetUi.textSecondary, fontSize = 11.5.sp)
                )
            }
        } else {
            LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                items(scripts, itemId = { it.id.hashCode().toLong() }) { s ->
                    Column(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        val clickMod = if (isPreview) GlanceModifier else GlanceModifier.clickable(
                            actionRunCallback<RunScriptCallback>(
                                actionParametersOf(
                                    KEY_SCRIPT_PATH to s.path,
                                    KEY_SCRIPT_TERMINAL to !s.inTasksDir
                                )
                            )
                        )
                        Row(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .cornerRadius(12.dp)
                                .background(WidgetUi.bgCard)
                                .then(clickMod)
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            WidgetUi.TintedIcon(
                                resId = if (s.inTasksDir) R.drawable.ic_home_run else R.drawable.ic_home_terminal,
                                tint = WidgetUi.accentBlue,
                                size = 16.dp
                            )
                            Spacer(GlanceModifier.width(8.dp))
                            Column(modifier = GlanceModifier.defaultWeight()) {
                                Text(
                                    text = s.name,
                                    style = TextStyle(color = WidgetUi.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                                    maxLines = 1
                                )
                                Text(
                                    text = if (s.inTasksDir) "Background task" else "Terminal script",
                                    style = TextStyle(color = WidgetUi.textSecondary, fontSize = 10.5.sp),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

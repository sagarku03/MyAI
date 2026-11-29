package com.jarvisai.assistant.ui.homescreen

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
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
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.jarvisai.assistant.data.homescreen.HomeActionItem
import com.jarvisai.assistant.data.homescreen.HomeDefaultActions
import com.jarvisai.assistant.data.homescreen.HomeIcons
import com.jarvisai.assistant.data.homescreen.HomeLaunchers
import com.jarvisai.assistant.data.homescreen.HomePrefs

class ActionsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ActionsWidget()
}

class ActionsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val items = HomePrefs.quickActions(context)
        provideContent {
            GlanceTheme {
                ActionsContent(context = context, items = items, isPreview = false)
            }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        provideContent {
            GlanceTheme {
                ActionsContent(context = context, items = HomeDefaultActions.INITIAL.take(4), isPreview = true)
            }
        }
    }
}

@Composable
private fun ActionsContent(
    context: Context,
    items: List<HomeActionItem>,
    isPreview: Boolean
) {
    val rows = items.chunked(3)
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(18.dp)
            .background(WidgetUi.bgOuter)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        rows.forEachIndexed { rIdx, rowItems ->
            if (rIdx > 0) Spacer(GlanceModifier.height(6.dp))
            Row(
                modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rowItems.forEachIndexed { cIdx, item ->
                    if (cIdx > 0) Spacer(GlanceModifier.width(6.dp))
                    val clickMod = if (isPreview) {
                        GlanceModifier
                    } else {
                        GlanceModifier.clickable(actionStartActivity(HomeLaunchers.actionIntent(context, item)))
                    }
                    Column(
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxSize()
                            .cornerRadius(12.dp)
                            .background(WidgetUi.bgTile)
                            .then(clickMod)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        WidgetUi.TintedIcon(
                            resId = HomeIcons.drawableFor(item.iconKey),
                            tint = WidgetUi.accentBlue,
                            size = 20.dp,
                            desc = item.label
                        )
                        Spacer(GlanceModifier.height(3.dp))
                        Text(
                            text = item.label,
                            style = TextStyle(
                                color = WidgetUi.textPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

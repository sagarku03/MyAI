package com.jarvisai.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.i18n.L
import com.jarvisai.assistant.theme.ClaudeTerracotta
import com.jarvisai.assistant.ui.components.PageOverviewPillIcon
import com.jarvisai.assistant.ui.components.floatingSwitcherHandleIcon
import com.jarvisai.assistant.ui.components.mergedIntoRow
import com.jarvisai.assistant.ui.components.toggleRowSemantics
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val MIN_PILL_SCALE = 0.6f
private const val MAX_PILL_SCALE = 1.4f

@Composable
fun rememberPageOverviewMode(): String {
    val context = LocalContext.current
    val prefs = remember(context) { AuthPreferences(context) }
    val mode by prefs.pageOverviewMode.collectAsState(initial = prefs.getPageOverviewModeSync())
    return mode
}

/**
 * Floating Switcher & Workspace Overview settings card (Appearance).
 */
@Composable
fun SwitcherOverviewOptions(handleIcon: String) {
    val context = LocalContext.current
    val prefs = remember(context) { AuthPreferences(context) }
    val mode = rememberPageOverviewMode()
    val layout by prefs.pageOverviewLayout.collectAsState(initial = prefs.getPageOverviewLayoutSync())
    val keepScroll by prefs.pageOverviewKeepScroll.collectAsState(initial = prefs.getPageOverviewKeepScrollSync())
    val switcherScale by prefs.floatingSwitcherScale.collectAsState(initial = prefs.getFloatingSwitcherScaleSync())
    val overviewPillScale by prefs.overviewPillScale.collectAsState(initial = prefs.getOverviewPillScaleSync())
    val overviewOn = mode == "SWITCHER" || mode == "OWN_PILL"

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingSwitchRow(
            title = L.settings.switcherOverviewSettings.pageOverview,
            description = L.settings.switcherOverviewSettings.everyPageAsACardWith,
            checked = overviewOn,
            onCheckedChange = { on -> prefs.savePageOverviewMode(if (on) "SWITCHER" else "OFF") }
        )
        if (overviewOn) {
            Spacer(modifier = Modifier.height(12.dp))
            ChoiceRow(
                title = L.settings.switcherOverviewSettings.openItWith,
                options = listOf(
                    Triple(
                        "SWITCHER", L.settings.switcherOverviewSettings.theSwitcherPill,
                        L.settings.switcherOverviewSettings.aTapOnThePillOpens
                    ),
                    Triple(
                        "OWN_PILL", L.settings.switcherOverviewSettings.itsOwnPill,
                        L.settings.switcherOverviewSettings.aSecondPillOpensTheOverview
                    )
                ),
                selected = mode,
                onSelect = { prefs.savePageOverviewMode(it) }
            )
            Spacer(modifier = Modifier.height(12.dp))
            ChoiceRow(
                title = L.settings.switcherOverviewSettings.overviewLayout,
                options = listOf(
                    Triple("LARGE", L.settings.switcherOverviewSettings.largeCards, L.settings.switcherOverviewSettings.twoBigCardsARowScrolls),
                    Triple("COMPACT", L.settings.switcherOverviewSettings.fitScreen, L.settings.switcherOverviewSettings.everyPageAtOnceNoScrolling)
                ),
                selected = layout,
                onSelect = { prefs.savePageOverviewLayout(it) }
            )
            Spacer(modifier = Modifier.height(10.dp))
            SettingSwitchRow(
                title = L.settings.switcherOverviewSettings.keepScrollPosition,
                description = L.settings.switcherOverviewSettings.keepScrollPositionHint,
                checked = keepScroll,
                onCheckedChange = { on -> prefs.savePageOverviewKeepScroll(on) }
            )
            if (mode == "OWN_PILL") {
                Spacer(modifier = Modifier.height(12.dp))
                PillSizeSlider(
                    title = L.settings.switcherOverviewSettings.overviewPillSize,
                    icon = PageOverviewPillIcon,
                    saved = overviewPillScale,
                    onValueChange = { s -> prefs.saveOverviewPillScale(s) }
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
        Spacer(modifier = Modifier.height(12.dp))
        PillSizeSlider(
            title = L.settings.switcherOverviewSettings.switcherPillSize,
            icon = floatingSwitcherHandleIcon(handleIcon),
            saved = switcherScale,
            onValueChange = { s -> prefs.saveFloatingSwitcherScale(s) }
        )
    }
}

@Composable
private fun ChoiceRow(
    title: String,
    options: List<Triple<String, String, String>>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    Spacer(modifier = Modifier.height(6.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (id, label, hint) ->
            val active = selected == id
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(id) },
                shape = RoundedCornerShape(10.dp),
                color = if (active) ClaudeTerracotta.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, if (active) ClaudeTerracotta else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
                    Text(label, fontSize = 12.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold, color = if (active) ClaudeTerracotta else MaterialTheme.colorScheme.onSurface)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(hint, fontSize = 10.5.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
                }
            }
        }
    }
}

@Composable
private fun PillSizeSlider(
    title: String,
    icon: ImageVector,
    saved: Float,
    onValueChange: (Float) -> Unit
) {
    var draft by remember { mutableFloatStateOf(saved) }
    LaunchedEffect(saved) { draft = saved }
    LaunchedEffect(draft) {
        if ((draft - saved).let { kotlin.math.abs(it) > 0.005f }) {
            delay(120)
            onValueChange(draft)
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size((24f * draft).dp), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = ClaudeTerracotta, modifier = Modifier.size((18f * draft).dp))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text("${(draft * 100f).roundToInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = ClaudeTerracotta)
            }
        }
        Slider(
            value = draft,
            onValueChange = { draft = (it * 20f).roundToInt() / 20f },
            valueRange = MIN_PILL_SCALE..MAX_PILL_SCALE,
            colors = SliderDefaults.colors(thumbColor = ClaudeTerracotta, activeTrackColor = ClaudeTerracotta)
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleRowSemantics(checked, onCheckedChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(2.dp))
            Text(description, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.mergedIntoRow(),
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ClaudeTerracotta)
        )
    }
}

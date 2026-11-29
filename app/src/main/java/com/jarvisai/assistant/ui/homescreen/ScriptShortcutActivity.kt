package com.jarvisai.assistant.ui.homescreen

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.homescreen.HomeScripts
import com.jarvisai.assistant.data.homescreen.HomeShortcuts
import com.jarvisai.assistant.ui.settings.AgySettingsColors

/**
 * Android launcher "Add shortcut -> Agentra script" picker Activity (`ACTION_CREATE_SHORTCUT`).
 */
class ScriptShortcutActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            val scripts by HomeScripts.scripts.collectAsState()
            var inTerminal by remember { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                HomeScripts.refresh(this@ScriptShortcutActivity)
            }

            Scaffold(
                containerColor = AgySettingsColors.BgCanvas,
                modifier = Modifier.fillMaxSize().safeDrawingPadding(),
                topBar = {
                    TopAppBar(
                        title = { Text("Pick a ~/.shortcuts script", color = AgySettingsColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
                        navigationIcon = {
                            IconButton(onClick = { setResult(Activity.RESULT_CANCELED); finish() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancel", tint = AgySettingsColors.TextPrimary)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = AgySettingsColors.BgCanvas)
                    )
                }
            ) { inner ->
                Column(modifier = Modifier.fillMaxSize().padding(inner).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { inTerminal = !inTerminal },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = inTerminal, onCheckedChange = { inTerminal = it })
                        Text("Open script inside Terminal instead of background", color = AgySettingsColors.TextPrimary, fontSize = 13.sp)
                    }

                    if (scripts.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = AgySettingsColors.CardBg,
                            border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "No scripts found in ~/.shortcuts or ~/.shortcuts/tasks yet.",
                                color = AgySettingsColors.TextSecondary,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(scripts, key = { it.id }) { s ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = AgySettingsColors.CardBg,
                                    border = BorderStroke(1.dp, AgySettingsColors.CardBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val result = HomeShortcuts.scriptShortcutIntent(
                                                this@ScriptShortcutActivity,
                                                s,
                                                inTerminal = inTerminal || !s.inTasksDir
                                            )
                                            setResult(Activity.RESULT_OK, result)
                                            finish()
                                        }
                                ) {
                                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            if (s.inTasksDir) Icons.Outlined.PlayArrow else Icons.Outlined.Terminal,
                                            contentDescription = null,
                                            tint = AgySettingsColors.GeminiBlue,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(s.name, color = AgySettingsColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                            Text(s.path, color = AgySettingsColors.TextSecondary, fontSize = 11.5.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

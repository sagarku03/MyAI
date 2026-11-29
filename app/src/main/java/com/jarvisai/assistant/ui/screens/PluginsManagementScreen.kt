package com.jarvisai.assistant.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jarvisai.assistant.browser.BrowserDataStore
import com.jarvisai.assistant.extension.BrowserExtension
import com.jarvisai.assistant.extension.BrowserExtensionManager
import com.jarvisai.assistant.ui.screens.browser.DeveloperExtensionsScreen
import com.jarvisai.assistant.ui.screens.browser.ExtensionDetailsDialog
import com.jarvisai.assistant.ui.screens.browser.ExtensionPopupSheet
import com.jarvisai.assistant.ui.screens.browser.ExtensionWorkerInspectorDialog
import com.jarvisai.assistant.ui.settings.WebViewExtensionsScreen

@Composable
fun PluginsManagementScreen(onNavigateBack: () -> Unit = {}) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        BrowserDataStore.init(context)
        BrowserExtensionManager.init(context)
    }

    val extensions by BrowserExtensionManager.extensions.collectAsState()
    var activeTab by remember { mutableIntStateOf(0) } // 0 = CRX & Workers, 1 = ZIP & SDK Repositories
    var inspectTarget by remember { mutableStateOf<BrowserExtension?>(null) }
    var detailsTarget by remember { mutableStateOf<BrowserExtension?>(null) }
    var popupTarget by remember { mutableStateOf<BrowserExtension?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            IconButton(onClick = onNavigateBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "WebView Plugins & Extensions",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        TabRow(selectedTabIndex = activeTab) {
            Tab(
                selected = activeTab == 0,
                onClick = { activeTab = 0 },
                text = { Text("Extensions & Workers") }
            )
            Tab(
                selected = activeTab == 1,
                onClick = { activeTab = 1 },
                text = { Text("ZIP & SDK Repos") }
            )
        }

        if (activeTab == 0) {
            DeveloperExtensionsScreen(
                extensions = extensions,
                onBack = onNavigateBack,
                onInspectWorker = { inspectTarget = it },
                onShowDetails = { detailsTarget = it },
                onOpenPopup = { ext ->
                    BrowserExtensionManager.dispatchActionClickedToWorker(ext.id)
                    popupTarget = ext
                }
            )
        } else {
            WebViewExtensionsScreen(onChanged = {
                BrowserExtensionManager.reloadExtensions()
            })
        }
    }

    popupTarget?.let { ext ->
        ExtensionPopupSheet(
            extension = ext,
            activeTabId = "default",
            onDismiss = { popupTarget = null }
        )
    }

    inspectTarget?.let { ext ->
        ExtensionWorkerInspectorDialog(
            extension = ext,
            onDismiss = { inspectTarget = null }
        )
    }

    detailsTarget?.let { ext ->
        ExtensionDetailsDialog(
            extension = ext,
            onDismiss = { detailsTarget = null }
        )
    }
}

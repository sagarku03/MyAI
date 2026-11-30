package com.jarvisai.assistant.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.browser.BrowserSessionManager
import com.jarvisai.assistant.data.daemon.IdeDaemonManager
import com.jarvisai.assistant.data.netcap.NetcapManager
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.privatespace.PrivateSpace
import com.jarvisai.assistant.data.privatespace.SpaceStatus
import com.jarvisai.assistant.data.run.RunManager
import com.jarvisai.assistant.data.run.RunStatus
import com.jarvisai.assistant.mcp.bridges.NotesMcpBridge
import com.jarvisai.assistant.terminal.LocalTerminalManager
import com.jarvisai.assistant.theme.AppColors
import com.jarvisai.assistant.theme.ClaudeTerracotta

private data class OverviewPageCard(
    val route: String,
    val title: String,
    val status: String,
    val icon: ImageVector,
    val accent: Color
)

/**
 * Full-screen card overview switcher for Agentra's multitasking workspaces (including Netcap & Private Space).
 */
@Composable
fun PageOverviewOverlay(
    visible: Boolean,
    activeScreen: String,
    chatWorking: Boolean = false,
    onSelectScreen: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        BackHandler(enabled = visible) { onDismiss() }

        val context = LocalContext.current
        val prefs = remember(context) { AuthPreferences(context) }
        val layout by prefs.pageOverviewLayout.collectAsState(initial = prefs.getPageOverviewLayoutSync())
        val compact = layout == "COMPACT"

        val tabPath by IdeDaemonManager.activeTabPath.collectAsState()
        val project by IdeDaemonManager.activeProject.collectAsState()
        val sessions by LocalTerminalManager.sessions.collectAsState()
        val notes by NotesMcpBridge.notes.collectAsState()
        val runs by RunManager.runs.collectAsState()
        val netcapActive by com.jarvisai.assistant.data.netcap.NetcapFeature.active.collectAsState()
        val netcapState by NetcapManager.state.collectAsState()
        val spaceStatus by PrivateSpace.status.collectAsState()
        val browserTabs by BrowserSessionManager.instance.tabsState.collectAsState()

        val activeRuns = runs.count { it.status == RunStatus.RUNNING }
        val cards = listOfNotNull(
            OverviewPageCard(
                route = "home",
                title = "AI Chat",
                status = if (chatWorking) "Generating reply…" else "Ready",
                icon = Icons.AutoMirrored.Filled.Chat,
                accent = AppColors.primary
            ),
            OverviewPageCard(
                route = "ide",
                title = "Sora IDE",
                status = tabPath?.substringAfterLast('/') ?: project?.name ?: "Code Editor",
                icon = Icons.Outlined.Code,
                accent = AppColors.accentTeal
            ),
            OverviewPageCard(
                route = "terminal",
                title = "Terminal",
                status = if (sessions.isEmpty()) "New shell" else "${sessions.size} session(s)",
                icon = Icons.Outlined.Terminal,
                accent = AppColors.accentIndigo
            ),
            OverviewPageCard(
                route = "files",
                title = "Files",
                status = "Workspace explorer",
                icon = Icons.Outlined.FolderOpen,
                accent = ClaudeTerracotta
            ),
            OverviewPageCard(
                route = "browser",
                title = "Browser",
                status = "${browserTabs.size.coerceAtLeast(1)} tab(s)",
                icon = Icons.Outlined.Language,
                accent = AppColors.info
            ),
            if (netcapActive) OverviewPageCard(
                route = "network",
                title = "Network Interceptor",
                status = if (netcapState.capturing) "Capturing · ${netcapState.flows} flows" else "${netcapState.flows} recorded",
                icon = Icons.Outlined.NetworkCheck,
                accent = AppColors.success
            ) else null,
            OverviewPageCard(
                route = "private_space",
                title = "Private Space",
                status = when (spaceStatus) {
                    SpaceStatus.UNLOCKED -> "Unlocked vault"
                    SpaceStatus.LOCKED -> "Locked vault"
                    SpaceStatus.NOT_SET_UP -> "Encrypted vault"
                },
                icon = Icons.Outlined.Shield,
                accent = ClaudeTerracotta
            ),
            OverviewPageCard(
                route = "notes",
                title = "Notes",
                status = "${notes.size} note(s)",
                icon = Icons.Outlined.EditNote,
                accent = AppColors.warning
            ),
            OverviewPageCard(
                route = "run_manager",
                title = "Runs",
                status = if (activeRuns > 0) "$activeRuns running" else "${runs.size} total",
                icon = Icons.Outlined.PlayCircle,
                accent = AppColors.success
            ),
            OverviewPageCard(
                route = "voice",
                title = "Voice",
                status = "Hands-free assistant",
                icon = Icons.Outlined.Mic,
                accent = AppColors.accentPink
            )
        )

        val gridState = rememberLazyGridState()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.86f))
                .statusBarsPadding()
                .navigationBarsPadding()
                .clickable(onClick = onDismiss)
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Workspaces & Screens", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text("Tap a card to jump directly", fontSize = 12.sp, color = Color.White.copy(alpha = 0.65f))
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close", tint = Color.White)
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (compact) 2 else 1),
                    state = gridState,
                    contentPadding = PaddingValues(bottom = 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(cards, key = { it.route }) { card ->
                        val active = card.route == activeScreen
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    onDismiss()
                                    onSelectScreen(card.route)
                                },
                            shape = RoundedCornerShape(16.dp),
                            color = if (active) Color(0xFF1D2434) else AppColors.card,
                            border = BorderStroke(
                                width = if (active) 1.5.dp else 1.dp,
                                color = if (active) card.accent else AppColors.border
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(if (compact) 12.dp else 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(if (compact) 36.dp else 44.dp)
                                        .clip(CircleShape)
                                        .background(card.accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(card.icon, contentDescription = card.title, tint = card.accent, modifier = Modifier.size(if (compact) 18.dp else 22.dp))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = card.title,
                                        color = AppColors.onBackground,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = if (compact) 13.sp else 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = card.status,
                                        color = if (active) card.accent else AppColors.textSecondary,
                                        fontSize = if (compact) 11.sp else 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dedicated floating pill shown when Page Overview mode is set to "OWN_PILL".
 */
@Composable
fun PageOverviewFloatingPill(
    scale: Float = 1f,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color(0xFF0A0F1D).copy(alpha = 0.92f),
        border = BorderStroke(1.dp, ClaudeTerracotta.copy(alpha = 0.65f)),
        shadowElevation = 10.dp,
        modifier = modifier.size((44f * scale.coerceIn(0.6f, 1.4f)).dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = PageOverviewPillIcon,
                contentDescription = "Workspaces Overview",
                tint = ClaudeTerracotta,
                modifier = Modifier.size((20f * scale.coerceIn(0.6f, 1.4f)).dp)
            )
        }
    }
}

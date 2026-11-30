package com.jarvisai.assistant.ui.agents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.data.agent.CodingAgentBackends
import com.jarvisai.assistant.data.agent.claude.ClaudeStatus
import com.jarvisai.assistant.data.agent.codex.CodexState
import com.jarvisai.assistant.data.agent.opencode.OpenCodeState
import com.jarvisai.assistant.data.daemon.IdeDaemonManager
import com.jarvisai.assistant.data.local.LocalServerManager
import com.jarvisai.assistant.data.local.LocalServerStatus
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.domain.model.AgentKind
import com.jarvisai.assistant.domain.model.ChatMessage
import com.jarvisai.assistant.domain.model.Conversation
import com.jarvisai.assistant.domain.model.ToolType
import com.jarvisai.assistant.i18n.L
import com.jarvisai.assistant.theme.AppColors
import com.jarvisai.assistant.theme.isAppInDarkTheme
import com.jarvisai.assistant.ui.chat.ChatFeedCache
import com.jarvisai.assistant.ui.chat.ChatFeedItem
import com.jarvisai.assistant.ui.chat.StepGroupPill
import com.jarvisai.assistant.ui.chat.StepGroups
import com.jarvisai.assistant.ui.claude.ClaudeControlsStrip
import com.jarvisai.assistant.ui.claude.ClaudeContextDialog
import com.jarvisai.assistant.ui.claude.ClaudeLoginDialog
import com.jarvisai.assistant.ui.claude.ClaudeModelSheet
import com.jarvisai.assistant.ui.claude.ClaudeProviderSwitchDialog
import com.jarvisai.assistant.ui.claude.ClaudeStartupNotice
import com.jarvisai.assistant.ui.claude.ClaudeStatusBanner
import com.jarvisai.assistant.ui.claude.ClaudeStatusPrompt
import com.jarvisai.assistant.ui.claude.ClaudeUsageDialog
import com.jarvisai.assistant.ui.claude.claudeApprovalItems
import com.jarvisai.assistant.ui.codex.CodexControlsStrip
import com.jarvisai.assistant.ui.codex.CodexModelSheet
import com.jarvisai.assistant.ui.codex.codexApprovalItems
import com.jarvisai.assistant.ui.components.AgentWorkingSpinner
import com.jarvisai.assistant.ui.components.AppToastHelper
import com.jarvisai.assistant.ui.components.ChatToastType
import com.jarvisai.assistant.ui.components.ClaudeAccent
import com.jarvisai.assistant.ui.components.CodexAccent
import com.jarvisai.assistant.ui.components.FullPromptDialog
import com.jarvisai.assistant.ui.components.MarkdownBlock
import com.jarvisai.assistant.ui.components.MarkdownBlockView
import com.jarvisai.assistant.ui.components.OpenCodeAccent
import com.jarvisai.assistant.ui.components.QueuedMessagesCard
import com.jarvisai.assistant.ui.components.SelectTextSheet
import com.jarvisai.assistant.ui.components.ThinkingAccordion
import com.jarvisai.assistant.ui.components.fullPromptOf
import com.jarvisai.assistant.ui.components.accent
import com.jarvisai.assistant.ui.components.label
import com.jarvisai.assistant.ui.opencode.OpenCodeControlsStrip
import com.jarvisai.assistant.ui.opencode.OpenCodeModelSheet
import com.jarvisai.assistant.ui.opencode.openCodeApprovalItems
import com.jarvisai.assistant.ui.settings.SettingsSection

/**
 * Embedded native workspace/session pane for Claude Code, Codex, and OpenCode chats.
 * Renders the full live transcript, thinking blocks, interactive tool cards, permission
 * approval panels, questionnaire sheets, queued prompts, and agent control strips.
 */
@Composable
fun CodingAgentChatPane(
    agent: AgentKind,
    onPrefillPrompt: (String) -> Unit,
    onOpenSettingsSection: (SettingsSection) -> Unit,
    onOpenLocalServerLogs: () -> Unit,
    onOpenWorkspaceSelector: () -> Unit,
    showModelSheet: Boolean,
    onDismissModelSheet: () -> Unit,
    onOpenModelSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val ready = remember(context) { CodingAgentBackends.init(context) }
    if (!ready) return

    LaunchedEffect(agent) {
        CodingAgentBackends.ensureStarted()
    }

    val claudeBackend = CodingAgentBackends.claudeBackend
    val claudeAccount = CodingAgentBackends.claudeAccount
    val claudePrefs = CodingAgentBackends.claudePrefs
    val codexBackend = CodingAgentBackends.codexBackend
    val openCodeBackend = CodingAgentBackends.openCodeBackend

    val serverStatus by LocalServerManager.status.collectAsState()
    val serverRestarting = serverStatus is LocalServerStatus.Starting ||
        serverStatus is LocalServerStatus.Stopping

    val activeProj by IdeDaemonManager.activeProject.collectAsState()

    val currentConv by CodingAgentBackends.store.currentConversation.collectAsState()

    val claudeMsgs by claudeBackend.messages.collectAsState()
    val claudeConvs by claudeBackend.conversations.collectAsState()
    val claudeErr by claudeBackend.conversationError.collectAsState()
    val claudeStreaming by claudeBackend.isStreaming.collectAsState()
    val claudeLoading by claudeBackend.isLoadingConversation.collectAsState()
    val claudeStartup by claudeBackend.startupStatus.collectAsState()
    val claudeCompacting by claudeBackend.isCompacting.collectAsState()
    val claudeModelId by claudeBackend.selectedModelId.collectAsState()
    val claudePending by claudeBackend.pendingPermissions.collectAsState()
    val claudeQueued by claudeBackend.queuedMessages.collectAsState()
    val claudeNeedsLogin by claudeBackend.needsLogin.collectAsState()
    val claudeState by claudeAccount.state.collectAsState()
    val claudeStatusError by claudeAccount.statusError.collectAsState()

    val codexMsgs by codexBackend.messages.collectAsState()
    val codexConvs by codexBackend.conversations.collectAsState()
    val codexErr by codexBackend.conversationError.collectAsState()
    val codexStreaming by codexBackend.isStreaming.collectAsState()
    val codexLoading by codexBackend.isLoadingConversation.collectAsState()
    val codexModelId by codexBackend.selectedModelId.collectAsState()
    val codexPending by codexBackend.pendingApprovals.collectAsState()
    val codexQueued by codexBackend.queuedMessages.collectAsState()
    val codexState by codexBackend.state.collectAsState()
    val codexStatus by codexBackend.status.collectAsState()
    val codexAccount by codexBackend.account.collectAsState()

    val openCodeMsgs by openCodeBackend.messages.collectAsState()
    val openCodeConvs by openCodeBackend.conversations.collectAsState()
    val openCodeErr by openCodeBackend.conversationError.collectAsState()
    val openCodeStreaming by openCodeBackend.isStreaming.collectAsState()
    val openCodeLoading by openCodeBackend.isLoadingConversation.collectAsState()
    val openCodeModelId by openCodeBackend.selectedModelId.collectAsState()
    val openCodePending by openCodeBackend.pendingPermissions.collectAsState()
    val openCodeState by openCodeBackend.state.collectAsState()
    val openCodeStatus by openCodeBackend.status.collectAsState()

    var showClaudeLogin by remember { mutableStateOf(false) }
    var showClaudeContext by remember { mutableStateOf(false) }
    var showClaudeUsage by remember { mutableStateOf(false) }
    var showSessionMenu by remember { mutableStateOf(false) }
    var fullPromptToView by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var selectTextContent by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        CodingAgentBackends.uiCommandEvents.collect { evt ->
            when (evt) {
                "context" -> showClaudeContext = true
                "usage" -> showClaudeUsage = true
            }
        }
    }

    LaunchedEffect(claudeNeedsLogin, claudeState, agent) {
        if (agent == AgentKind.CLAUDE && claudeNeedsLogin && claudeState == ClaudeStatus.SIGNED_OUT) {
            showClaudeLogin = true
        }
    }

    val isClaude = agent == AgentKind.CLAUDE
    val isCodex = agent == AgentKind.CODEX
    val isOpenCode = agent == AgentKind.OPENCODE

    val messages = when (agent) {
        AgentKind.CLAUDE -> claudeMsgs
        AgentKind.CODEX -> codexMsgs
        AgentKind.OPENCODE -> openCodeMsgs
        AgentKind.AGY -> emptyList()
    }
    val conversations = when (agent) {
        AgentKind.CLAUDE -> claudeConvs
        AgentKind.CODEX -> codexConvs
        AgentKind.OPENCODE -> openCodeConvs
        AgentKind.AGY -> emptyList()
    }
    val conversationError = when (agent) {
        AgentKind.CLAUDE -> claudeErr
        AgentKind.CODEX -> codexErr
        AgentKind.OPENCODE -> openCodeErr
        AgentKind.AGY -> null
    }
    val isStreaming = when (agent) {
        AgentKind.CLAUDE -> claudeStreaming
        AgentKind.CODEX -> codexStreaming
        AgentKind.OPENCODE -> openCodeStreaming
        AgentKind.AGY -> false
    }
    val isLoading = when (agent) {
        AgentKind.CLAUDE -> claudeLoading
        AgentKind.CODEX -> codexLoading
        AgentKind.OPENCODE -> openCodeLoading
        AgentKind.AGY -> false
    }
    val selectedModelId = when (agent) {
        AgentKind.CLAUDE -> claudeModelId
        AgentKind.CODEX -> codexModelId
        AgentKind.OPENCODE -> openCodeModelId
        AgentKind.AGY -> ""
    }

    val approvalItems = remember(agent, claudePending, codexPending, codexMsgs, openCodePending) {
        when (agent) {
            AgentKind.CLAUDE -> claudeApprovalItems(claudePending, claudeBackend)
            AgentKind.CODEX -> codexApprovalItems(codexPending, codexBackend, codexMsgs)
            AgentKind.OPENCODE -> openCodeApprovalItems(openCodePending, openCodeBackend)
            AgentKind.AGY -> emptyList()
        }
    }
    val pendingQuestion = remember(agent, messages) {
        findPendingQuestion(agent, messages)
    }
    val queuedMessages = when (agent) {
        AgentKind.CLAUDE -> claudeQueued
        AgentKind.CODEX -> codexQueued
        else -> emptyList()
    }

    val openCodeEntry = remember(openCodeState, openCodeStatus, serverRestarting) {
        openCodeStatusEntry(
            state = openCodeState,
            status = openCodeStatus,
            serverRestarting = serverRestarting,
            onSetup = {
                openCodeBackend.startCliJob("install")
                onOpenSettingsSection(SettingsSection.OPENCODE)
            },
            onRestartServer = { LocalServerManager.restartServer(context) },
            onRetry = { openCodeBackend.retryConnections() }
        )
    }
    val codexEntry = remember(codexState, codexStatus, codexAccount, serverRestarting) {
        codexStatusEntry(
            state = codexState,
            status = codexStatus,
            account = codexAccount,
            serverRestarting = serverRestarting,
            onSetup = {
                codexBackend.startCliJob("install")
                onOpenSettingsSection(SettingsSection.CODEX)
            },
            onSignIn = {
                codexBackend.startLogin(deviceCode = AuthPreferences.currentRemoteMode)
                onOpenSettingsSection(SettingsSection.CODEX)
            },
            onRestartServer = { LocalServerManager.restartServer(context) },
            onRetry = { codexBackend.retryConnections() }
        )
    }

    val openStepGroups = remember(currentConv?.id, agent) { mutableStateMapOf<String, Boolean>() }
    val feedItems = remember(messages, selectedModelId, openStepGroups.keys.toList()) {
        StepGroups.apply(
            items = ChatFeedCache.buildFeedItems(messages, selectedModelId),
            enabled = true,
            minSteps = 2,
            expandedKeys = openStepGroups.keys,
            messages = messages
        )
    }

    val listState = rememberLazyListState()
    val lastMsgTail = messages.lastOrNull()?.let { it.content.length + (it.thoughtText?.length ?: 0) + it.toolCalls.size } ?: 0
    LaunchedEffect(currentConv?.id, feedItems.size, lastMsgTail, isStreaming) {
        if (feedItems.isNotEmpty()) {
            val lastIdx = (feedItems.size - 1).coerceAtLeast(0)
            runCatching { listState.scrollToItem(lastIdx) }
        }
    }

    val workspaceLabel = remember(currentConv?.workspaceUri, activeProj?.path) {
        val raw = currentConv?.workspaceUri?.removePrefix("file://").orEmpty()
            .ifBlank { activeProj?.path?.removePrefix("file://").orEmpty() }
        raw.trimEnd('/').substringAfterLast('/').ifBlank { "Workspace" }
    }

    val accent = agent.accent()
    val isDark = isAppInDarkTheme()

    Column(modifier = modifier.fillMaxSize()) {
        // Compact native header bar: session switcher, model selector, workspace & agent settings
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box {
                    val statusColor = when (agent) {
                        AgentKind.CLAUDE -> claudeState.dotColor
                        AgentKind.CODEX -> codexEntry.color
                        AgentKind.OPENCODE -> openCodeEntry.color
                        AgentKind.AGY -> accent
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = accent.copy(alpha = 0.14f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showSessionMenu = true }
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AgentStatusDot(color = statusColor, size = 8.dp)
                            Spacer(Modifier.width(7.dp))
                            val convTitle = currentConv?.takeIf { it.agent == agent }?.title
                                ?.takeIf { it.isNotBlank() } ?: "New ${agent.label()}"
                            Text(
                                convTitle,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 150.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Outlined.KeyboardArrowDown, null, tint = accent, modifier = Modifier.size(16.dp))
                        }
                    }
                    DropdownMenu(
                        expanded = showSessionMenu,
                        onDismissRequest = { showSessionMenu = false }
                    ) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.Add, null, tint = accent) },
                            text = { Text("New ${agent.label()} chat", fontWeight = FontWeight.SemiBold) },
                            onClick = {
                                showSessionMenu = false
                                CodingAgentBackends.selectAgentBackend(agent, forceNewChat = true)
                            }
                        )
                        val visibleConvs = conversations.filter { it.parentConversationId == null }.take(15)
                        if (visibleConvs.isNotEmpty()) {
                            HorizontalDivider()
                            visibleConvs.forEach { conv ->
                                val active = currentConv?.id == conv.id
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.History,
                                            null,
                                            tint = if (active) accent else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    text = {
                                        Text(
                                            conv.title.ifBlank { "Untitled session" },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        showSessionMenu = false
                                        CodingAgentBackends.selectConversation(conv.id, agent)
                                    }
                                )
                            }
                        }
                    }
                }

                // Model selector pill
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenModelSheet() }
                ) {
                    val modelText = when {
                        isClaude && selectedModelId.isNotBlank() -> claudeBackend.modelLabel(selectedModelId)
                        selectedModelId.isNotBlank() -> selectedModelId.substringAfter('/')
                        else -> L.common.selectModel
                    }
                    Text(
                        text = modelText,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = 150.dp)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                // Workspace selector pill
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenWorkspaceSelector() }
                ) {
                    Row(
                        Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.FolderOpen, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(5.dp))
                        Text(workspaceLabel, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 110.dp))
                    }
                }

                // Settings shortcut pill
                IconButton(
                    onClick = {
                        when (agent) {
                            AgentKind.CLAUDE -> onOpenSettingsSection(SettingsSection.CLAUDE)
                            AgentKind.CODEX -> onOpenSettingsSection(SettingsSection.CODEX)
                            AgentKind.OPENCODE -> onOpenSettingsSection(SettingsSection.OPENCODE)
                            AgentKind.AGY -> onOpenSettingsSection(SettingsSection.ANTIGRAVITY)
                        }
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = "Agent Settings", modifier = Modifier.size(17.dp))
                }
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = accent
            )
        }

        // Main chat feed or empty status prompt
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty() && !isStreaming) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(bottom = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        isClaude && claudeState != ClaudeStatus.READY -> {
                            ClaudeStatusPrompt(
                                state = claudeState,
                                error = claudeStatusError,
                                onSignIn = { showClaudeLogin = true },
                                onSetup = { onOpenSettingsSection(SettingsSection.CLAUDE) },
                                onRestartServer = { LocalServerManager.restartServer(context) },
                                onRetry = { claudeAccount.refreshStatus() },
                                onServerLogs = onOpenLocalServerLogs,
                                serverStarting = serverRestarting
                            )
                        }
                        isOpenCode && openCodeState != OpenCodeState.READY -> {
                            AgentSetupPrompt(
                                agent = AgentKind.OPENCODE,
                                title = when (openCodeState) {
                                    OpenCodeState.CHECKING -> L.chat.screen.startingOpencode
                                    OpenCodeState.NOT_INSTALLED -> L.chat.screen.opencodeIsNotInstalled
                                    else -> L.chat.screen.opencodeIsUnavailable
                                },
                                message = if (openCodeState == OpenCodeState.CHECKING) L.chat.screen.waitingForTheServerToCome
                                else openCodeEntry.detail ?: openCodeState.label,
                                statusColor = openCodeEntry.color,
                                actionLabel = openCodeEntry.action?.label,
                                onAction = { openCodeEntry.action?.onClick?.invoke() },
                                secondaryLabel = if (openCodeState == OpenCodeState.CHECKING) null else L.common.serverLogs,
                                onSecondary = onOpenLocalServerLogs
                            )
                        }
                        isCodex && codexState != CodexState.READY -> {
                            AgentSetupPrompt(
                                agent = AgentKind.CODEX,
                                title = when (codexState) {
                                    CodexState.CHECKING -> L.chat.screen.startingCodex
                                    CodexState.NOT_INSTALLED -> L.chat.screen.codexIsNotInstalled
                                    CodexState.SIGNED_OUT -> L.chat.screen.signInToCodex
                                    else -> L.chat.screen.codexIsUnavailable
                                },
                                message = if (codexState == CodexState.CHECKING) L.chat.screen.waitingForTheServerToCome
                                else codexEntry.detail ?: codexState.label,
                                statusColor = codexEntry.color,
                                actionLabel = codexEntry.action?.label,
                                onAction = { codexEntry.action?.onClick?.invoke() },
                                secondaryLabel = if (codexState == CodexState.CHECKING) null else L.common.serverLogs,
                                onSecondary = onOpenLocalServerLogs
                            )
                        }
                        else -> {
                            AgentSetupPrompt(
                                agent = agent,
                                title = "${agent.label()} Ready",
                                message = "Workspace: $workspaceLabel\nType a message below or pick a session above to begin.",
                                statusColor = accent
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(feedItems, key = { it.key }, contentType = { it.contentType }) { feedItem ->
                        when (feedItem) {
                            is ChatFeedItem.Summary -> {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = accent.copy(alpha = 0.08f),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        feedItem.message.content,
                                        fontSize = 12.5.sp,
                                        modifier = Modifier.padding(12.dp),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                            is ChatFeedItem.Divider -> {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                                    Text(
                                        feedItem.label,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    )
                                    HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                                }
                            }
                            is ChatFeedItem.User -> {
                                CodingAgentUserBubble(
                                    message = feedItem.message,
                                    accent = accent,
                                    isDark = isDark,
                                    onEdit = { msg ->
                                        when (agent) {
                                            AgentKind.CLAUDE -> claudeBackend.editMessage(msg.id, restoreCode = false, onRestored = onPrefillPrompt)
                                            AgentKind.CODEX -> codexBackend.editMessage(msg.id, onRestored = onPrefillPrompt)
                                            AgentKind.OPENCODE -> openCodeBackend.editMessage(msg.id, restoreFiles = false, onRestored = onPrefillPrompt)
                                            AgentKind.AGY -> Unit
                                        }
                                    },
                                    onViewFullPrompt = {
                                        fullPromptToView = fullPromptOf(feedItem.message) to feedItem.message.attachments.size
                                    }
                                )
                            }
                            is ChatFeedItem.AssistantThinking -> {
                                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                                    ThinkingAccordion(
                                        thoughtText = feedItem.thoughtText,
                                        durationMs = feedItem.durationMs,
                                        isStreaming = feedItem.isStreaming
                                    )
                                }
                            }
                            is ChatFeedItem.AssistantBlock -> {
                                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                                    val isTool = feedItem.block is MarkdownBlock.AgentTool
                                    val blockView: @Composable () -> Unit = {
                                        MarkdownBlockView(
                                            block = feedItem.block,
                                            onApproveTool = if (isTool) { tc ->
                                                when (agent) {
                                                    AgentKind.CLAUDE -> claudeBackend.approveTool(tc)
                                                    AgentKind.CODEX -> codexBackend.approveTool(tc)
                                                    AgentKind.OPENCODE -> openCodeBackend.approveTool(tc)
                                                    AgentKind.AGY -> Unit
                                                }
                                            } else null,
                                            onRejectTool = if (isTool) { tc ->
                                                if (tc.toolType == ToolType.ASK_CHOICE) {
                                                    when (agent) {
                                                        AgentKind.CLAUDE -> claudeBackend.cancelChoices(tc)
                                                        AgentKind.CODEX -> codexBackend.cancelChoices(tc)
                                                        AgentKind.OPENCODE -> openCodeBackend.cancelChoices(tc)
                                                        AgentKind.AGY -> Unit
                                                    }
                                                } else {
                                                    when (agent) {
                                                        AgentKind.CLAUDE -> claudeBackend.rejectTool(tc)
                                                        AgentKind.CODEX -> codexBackend.rejectTool(tc, null)
                                                        AgentKind.OPENCODE -> openCodeBackend.rejectTool(tc, null)
                                                        AgentKind.AGY -> Unit
                                                    }
                                                }
                                            } else null,
                                            onTerminateTool = if (isTool) { _ ->
                                                CodingAgentBackends.stopStreaming(agent)
                                            } else null,
                                            onSubmitChoices = if (isTool) { tc, responses, summary ->
                                                when (agent) {
                                                    AgentKind.CLAUDE -> claudeBackend.submitChoices(tc, responses, summary)
                                                    AgentKind.CODEX -> codexBackend.submitChoices(tc, responses)
                                                    AgentKind.OPENCODE -> openCodeBackend.submitChoices(tc, responses)
                                                    AgentKind.AGY -> Unit
                                                }
                                            } else null,
                                            onSkipChoices = if (isTool) { tc, _ ->
                                                when (agent) {
                                                    AgentKind.CLAUDE -> claudeBackend.skipChoices(tc)
                                                    AgentKind.CODEX -> codexBackend.cancelChoices(tc)
                                                    AgentKind.OPENCODE -> openCodeBackend.cancelChoices(tc)
                                                    AgentKind.AGY -> Unit
                                                }
                                            } else null
                                        )
                                    }
                                    val selectable = when (feedItem.block) {
                                        is MarkdownBlock.Paragraph, is MarkdownBlock.Header,
                                        is MarkdownBlock.Bullet, is MarkdownBlock.Numbered,
                                        is MarkdownBlock.Task, is MarkdownBlock.Blockquote,
                                        is MarkdownBlock.Alert, is MarkdownBlock.Table -> true
                                        else -> false
                                    }
                                    if (selectable) SelectionContainer { blockView() } else blockView()
                                }
                            }
                            is ChatFeedItem.StepGroup -> {
                                StepGroupPill(
                                    group = feedItem,
                                    onToggle = {
                                        if (openStepGroups.remove(feedItem.key) == null) {
                                            openStepGroups[feedItem.key] = true
                                        }
                                    },
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                            is ChatFeedItem.AssistantFooter -> {
                                CodingAgentAssistantFooter(
                                    message = feedItem.message,
                                    onSelectText = {
                                        if (feedItem.message.content.isNotBlank()) {
                                            selectTextContent = feedItem.message.content
                                        }
                                    },
                                    onRegenerate = { msgId ->
                                        when (agent) {
                                            AgentKind.CLAUDE -> claudeBackend.regenerate(msgId)
                                            AgentKind.CODEX -> codexBackend.regenerate(msgId)
                                            AgentKind.OPENCODE -> openCodeBackend.regenerate(msgId)
                                            AgentKind.AGY -> Unit
                                        }
                                    }
                                )
                            }
                            is ChatFeedItem.StreamingMessage -> {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                                    feedItem.message.thoughtText?.takeIf { it.isNotBlank() }?.let { t ->
                                        ThinkingAccordion(
                                            thoughtText = t,
                                            durationMs = feedItem.message.thoughtDurationMs,
                                            isStreaming = true
                                        )
                                        Spacer(Modifier.height(4.dp))
                                    }
                                    com.jarvisai.assistant.ui.components.MarkdownContent(
                                        content = feedItem.message.content,
                                        textColor = MaterialTheme.colorScheme.onSurface,
                                        toolCalls = feedItem.message.toolCalls
                                    )
                                }
                            }
                            is ChatFeedItem.AssistantTyping,
                            is ChatFeedItem.JarvisEvent,
                            is ChatFeedItem.VoiceCall -> Unit
                        }
                    }

                    if (isStreaming) {
                        item(key = "coding_agent_working") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val workingLabel = when {
                                    isClaude && claudeCompacting -> "Compacting context…"
                                    isClaude -> "Clauding…"
                                    isCodex -> "Codex working…"
                                    else -> "Working…"
                                }
                                AgentWorkingSpinner(
                                    size = 22.dp,
                                    label = workingLabel,
                                    primaryColor = accent
                                )
                            }
                        }
                    }
                    item(key = "coding_agent_bottom_spacer") {
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }

        // Conversation error strip
        conversationError?.takeIf { it.isNotBlank() }?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        err,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { CodingAgentBackends.retryConnections(agent) }) {
                        Text(L.common.retry, fontSize = 11.5.sp)
                    }
                }
            }
        }

        // Queued prompts (Claude / Codex)
        if (queuedMessages.isNotEmpty()) {
            QueuedMessagesCard(
                messages = queuedMessages,
                onSendNow = { id ->
                    when (agent) {
                        AgentKind.CLAUDE -> claudeBackend.sendQueuedNow(id)
                        AgentKind.CODEX -> codexBackend.sendQueuedNow(id)
                        else -> Unit
                    }
                },
                onDelete = { id ->
                    if (agent == AgentKind.CODEX) codexBackend.deleteQueued(id)
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
        }

        // Interactive tool/command approvals & ExitPlanMode review
        if (approvalItems.isNotEmpty()) {
            AgentApprovalPanel(
                items = approvalItems,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        // Interactive AskUserQuestion / requestUserInput form
        if (pendingQuestion != null) {
            AgentQuestionPanel(
                question = pendingQuestion,
                onSubmit = { responses, summary ->
                    when (agent) {
                        AgentKind.CLAUDE -> claudeBackend.submitChoices(pendingQuestion.toolCall, responses, summary)
                        AgentKind.CODEX -> codexBackend.submitChoices(pendingQuestion.toolCall, responses)
                        AgentKind.OPENCODE -> openCodeBackend.submitChoices(pendingQuestion.toolCall, responses)
                        AgentKind.AGY -> Unit
                    }
                },
                onSkip = { _ ->
                    when (agent) {
                        AgentKind.CLAUDE -> claudeBackend.skipChoices(pendingQuestion.toolCall)
                        AgentKind.CODEX -> codexBackend.cancelChoices(pendingQuestion.toolCall)
                        AgentKind.OPENCODE -> openCodeBackend.cancelChoices(pendingQuestion.toolCall)
                        AgentKind.AGY -> Unit
                    }
                },
                onCancel = {
                    when (agent) {
                        AgentKind.CLAUDE -> claudeBackend.cancelChoices(pendingQuestion.toolCall)
                        AgentKind.CODEX -> codexBackend.cancelChoices(pendingQuestion.toolCall)
                        AgentKind.OPENCODE -> openCodeBackend.cancelChoices(pendingQuestion.toolCall)
                        AgentKind.AGY -> Unit
                    }
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        // Claude status / boot notice when transcript already has messages
        if (isClaude) {
            claudeStartup?.takeIf { it.isNotBlank() }?.let {
                ClaudeStartupNotice(it)
            }
            if (messages.isNotEmpty() && claudeState != ClaudeStatus.READY && !serverRestarting) {
                ClaudeStatusBanner(
                    state = claudeState,
                    onSignIn = { showClaudeLogin = true },
                    onSetup = { onOpenSettingsSection(SettingsSection.CLAUDE) },
                    onRestartServer = { LocalServerManager.restartServer(context) },
                    onRetry = { claudeAccount.refreshStatus() }
                )
            }
        }

        // Per-agent controls strip (permission mode, effort, thinking, cache/context/usage, plan mode)
        when (agent) {
            AgentKind.CLAUDE -> {
                val activeId = currentConv?.id
                val subagents = remember(claudeConvs, activeId) {
                    if (activeId == null) emptyList()
                    else claudeConvs.filter { it.parentConversationId == activeId }
                }
                ClaudeControlsStrip(
                    backend = claudeBackend,
                    prefs = claudePrefs,
                    subagents = subagents,
                    onOpenSubagent = { claudeBackend.selectConversation(it) }
                )
            }
            AgentKind.OPENCODE -> OpenCodeControlsStrip(openCodeBackend)
            AgentKind.CODEX -> CodexControlsStrip(codexBackend)
            AgentKind.AGY -> Unit
        }
    }

    // Dialogs & Sheets
    if (isClaude) {
        ClaudeProviderSwitchDialog(claudeBackend)
    }
    if (showClaudeLogin) {
        ClaudeLoginDialog(claudeAccount) { showClaudeLogin = false }
    }
    if (showClaudeContext) {
        ClaudeContextDialog(claudeBackend) { showClaudeContext = false }
    }
    if (showClaudeUsage) {
        ClaudeUsageDialog(claudeAccount, claudeBackend) { showClaudeUsage = false }
    }
    if (showModelSheet) {
        when (agent) {
            AgentKind.CLAUDE -> ClaudeModelSheet(claudeBackend, claudeAccount, onDismissModelSheet)
            AgentKind.CODEX -> CodexModelSheet(
                backend = codexBackend,
                onOpenSettings = {
                    onDismissModelSheet()
                    onOpenSettingsSection(SettingsSection.CODEX)
                },
                onDismiss = onDismissModelSheet
            )
            AgentKind.OPENCODE -> OpenCodeModelSheet(
                backend = openCodeBackend,
                onOpenSettings = {
                    onDismissModelSheet()
                    onOpenSettingsSection(SettingsSection.OPENCODE)
                },
                onDismiss = onDismissModelSheet
            )
            AgentKind.AGY -> Unit
        }
    }
    fullPromptToView?.let { (fullText, attachmentCount) ->
        FullPromptDialog(
            prompt = fullText,
            attachmentCount = attachmentCount,
            onDismiss = { fullPromptToView = null }
        )
    }
    selectTextContent?.let { content ->
        SelectTextSheet(
            content = content,
            onDismiss = { selectTextContent = null }
        )
    }
}

@Composable
private fun CodingAgentUserBubble(
    message: ChatMessage,
    accent: Color,
    isDark: Boolean,
    onEdit: (ChatMessage) -> Unit,
    onViewFullPrompt: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val bubbleBg = if (isDark) AppColors.ClaudeUserBubbleDark else AppColors.ClaudeUserBubbleLight
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.End
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp),
            color = bubbleBg,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                if (message.attachments.isNotEmpty()) {
                    Row(
                        Modifier.padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        message.attachments.forEach { att ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = accent.copy(alpha = 0.14f)
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.AttachFile, null, tint = accent, modifier = Modifier.size(12.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(att.name.ifBlank { "attachment" }, fontSize = 11.sp, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                SelectionContainer {
                    Text(
                        text = message.content,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 2.dp, end = 4.dp)
        ) {
            message.sentContent?.takeIf { it != message.content }?.let {
                Text(
                    "View full",
                    fontSize = 11.sp,
                    color = accent,
                    modifier = Modifier.clickable { onViewFullPrompt() }.padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(message.sentContent ?: message.content))
                    AppToastHelper.showToast("Copied", ChatToastType.SUCCESS)
                },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(Icons.Outlined.ContentCopy, "Copy", modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(
                onClick = { onEdit(message) },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(Icons.Outlined.Edit, "Edit", modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CodingAgentAssistantFooter(
    message: ChatMessage,
    onSelectText: () -> Unit,
    onRegenerate: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = {
                clipboard.setText(AnnotatedString(message.content))
                AppToastHelper.showToast("Copied response", ChatToastType.SUCCESS)
            },
            modifier = Modifier.size(24.dp)
        ) {
            Icon(Icons.Outlined.ContentCopy, "Copy response", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(
            onClick = onSelectText,
            modifier = Modifier.size(24.dp)
        ) {
            Icon(Icons.Outlined.SelectAll, "Select text", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(
            onClick = { onRegenerate(message.id) },
            modifier = Modifier.size(24.dp)
        ) {
            Icon(Icons.Outlined.Refresh, "Regenerate", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        message.tokenUsage?.let { usage ->
            val total = usage.totalTokens
            if (total > 0) {
                Text(
                    "${total} tok",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }
        message.modelId?.takeIf { it.isNotBlank() }?.let { model ->
            Text(
                model.substringAfter('/'),
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

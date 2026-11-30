package com.jarvisai.assistant.data.agent

import android.app.Application
import android.content.Context
import com.jarvisai.assistant.data.agent.claude.ClaudeAccountManager
import com.jarvisai.assistant.data.agent.claude.ClaudeAppCommand
import com.jarvisai.assistant.data.agent.claude.ClaudeBridgeClient
import com.jarvisai.assistant.data.agent.claude.ClaudeChatBackend
import com.jarvisai.assistant.data.agent.claude.ClaudeConfigManager
import com.jarvisai.assistant.data.agent.claude.ClaudePreferences
import com.jarvisai.assistant.data.agent.claude.ClaudeStatus
import com.jarvisai.assistant.data.agent.claude.ClaudeVoiceTranscriber
import com.jarvisai.assistant.data.agent.codex.CodexChatBackend
import com.jarvisai.assistant.data.agent.codex.CodexPreferences
import com.jarvisai.assistant.data.agent.opencode.OpenCodeChatBackend
import com.jarvisai.assistant.data.agent.opencode.OpenCodePreferences
import com.jarvisai.assistant.domain.model.AgentKind
import com.jarvisai.assistant.domain.model.ChatAttachment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared runtime holder for Claude Code, Codex, and OpenCode backends.
 * Lets both the Settings screens (Claude/Codex/OpenCode) and the chat pane share one set of
 * live WebSocket/RPC backends, accounts, configs, and active session store.
 */
object CodingAgentBackends {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val store = ChatSessionStore()
    private val claudeClient = ClaudeBridgeClient()

    @Volatile
    private var initialized = false

    @Volatile
    private var started = false

    private val _activeKind = MutableStateFlow(AgentKind.AGY)
    val activeKind: StateFlow<AgentKind> = _activeKind.asStateFlow()

    private val _uiCommandEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiCommandEvents: SharedFlow<String> = _uiCommandEvents

    enum class ComposerSlashAction {
        HANDLED,
        OPEN_MODEL_SHEET,
        OPEN_CLAUDE_SETTINGS,
        OPEN_CODEX_SETTINGS,
        OPEN_OPENCODE_SETTINGS
    }

    lateinit var claudePrefs: ClaudePreferences
        private set
    lateinit var claudeBackend: ClaudeChatBackend
        private set
    lateinit var claudeAccount: ClaudeAccountManager
        private set
    lateinit var claudeConfig: ClaudeConfigManager
        private set
    lateinit var claudeVoice: ClaudeVoiceTranscriber
        private set

    lateinit var openCodePrefs: OpenCodePreferences
        private set
    lateinit var openCodeBackend: OpenCodeChatBackend
        private set

    lateinit var codexPrefs: CodexPreferences
        private set
    lateinit var codexBackend: CodexChatBackend
        private set

    lateinit var agentPrefs: AgentPreferences
        private set

    fun isInitialized(): Boolean = initialized

    @Synchronized
    fun init(context: Context): Boolean {
        if (initialized) return true
        val app = (context.applicationContext as? Application) ?: (context as? Application) ?: return false
        agentPrefs = AgentPreferences(app)
        claudePrefs = ClaudePreferences(app)
        claudeBackend = ClaudeChatBackend(app, scope, store, claudePrefs, claudeClient)
        claudeAccount = ClaudeAccountManager(scope, claudeClient)
        claudeConfig = ClaudeConfigManager(scope, claudeClient)
        claudeVoice = ClaudeVoiceTranscriber(claudeClient) { claudePrefs.voiceLanguage.value }

        openCodePrefs = OpenCodePreferences(app)
        openCodeBackend = OpenCodeChatBackend(app, scope, store, openCodePrefs)

        codexPrefs = CodexPreferences(app)
        codexBackend = CodexChatBackend(app, scope, store, codexPrefs)
        initialized = true
        return true
    }

    @Synchronized
    fun ensureStarted() {
        if (!initialized || started) return
        started = true
        claudeBackend.start()
        claudeAccount.refreshStatus()
        openCodeBackend.start()
        codexBackend.start()
    }

    /**
     * Switches the active chat agent backend.
     * When [kind] is [AgentKind.AGY], detaches all coding agent sessions so AGY / Gemini / Cactus
     * can handle prompts normally.
     */
    fun selectAgentBackend(
        kind: AgentKind,
        workspacePath: String? = null,
        forceNewChat: Boolean = false
    ) {
        if (!initialized) return
        _activeKind.value = kind
        if (kind == AgentKind.AGY) {
            claudeBackend.detach()
            openCodeBackend.detach()
            codexBackend.detach()
            if (store.currentConversation.value != null) {
                store.currentConversation.value = null
            }
            return
        }
        ensureStarted()
        when (kind) {
            AgentKind.CLAUDE -> {
                openCodeBackend.detach()
                codexBackend.detach()
                if (forceNewChat || store.currentConversation.value?.agent != AgentKind.CLAUDE) {
                    claudeBackend.startNewChat()
                }
                claudeAccount.refreshStatus()
                workspacePath?.takeIf { it.isNotBlank() }?.let { claudeBackend.setWorkspaceOfNewChat(it) }
            }
            AgentKind.CODEX -> {
                claudeBackend.detach()
                openCodeBackend.detach()
                if (forceNewChat || store.currentConversation.value?.agent != AgentKind.CODEX) {
                    codexBackend.startNewChat()
                }
                workspacePath?.takeIf { it.isNotBlank() }?.let { codexBackend.setWorkspaceOfNewChat(it) }
            }
            AgentKind.OPENCODE -> {
                claudeBackend.detach()
                codexBackend.detach()
                if (forceNewChat || store.currentConversation.value?.agent != AgentKind.OPENCODE) {
                    openCodeBackend.startNewChat()
                }
                workspacePath?.takeIf { it.isNotBlank() }?.let { openCodeBackend.setWorkspaceOfNewChat(it) }
            }
            AgentKind.AGY -> Unit
        }
    }

    fun selectConversation(id: String, kind: AgentKind) {
        if (!initialized) return
        _activeKind.value = kind
        if (kind == AgentKind.AGY) {
            claudeBackend.detach()
            openCodeBackend.detach()
            codexBackend.detach()
            return
        }
        ensureStarted()
        when (kind) {
            AgentKind.CLAUDE -> {
                openCodeBackend.detach()
                codexBackend.detach()
                claudeBackend.selectConversation(id)
            }
            AgentKind.CODEX -> {
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.selectConversation(id)
            }
            AgentKind.OPENCODE -> {
                claudeBackend.detach()
                codexBackend.detach()
                openCodeBackend.selectConversation(id)
            }
            AgentKind.AGY -> Unit
        }
    }

    fun setWorkspacePath(kind: AgentKind, path: String) {
        if (!initialized || path.isBlank()) return
        when (kind) {
            AgentKind.CLAUDE -> claudeBackend.setWorkspaceOfNewChat(path)
            AgentKind.CODEX -> codexBackend.setWorkspaceOfNewChat(path)
            AgentKind.OPENCODE -> openCodeBackend.setWorkspaceOfNewChat(path)
            AgentKind.AGY -> Unit
        }
    }

    fun sendMessage(kind: AgentKind, content: String, attachments: List<ChatAttachment> = emptyList()) {
        if (!initialized) return
        ensureStarted()
        if (store.currentConversation.value?.agent != kind) {
            selectAgentBackend(kind)
        }
        store.attachments.value = attachments
        when (kind) {
            AgentKind.CLAUDE -> claudeBackend.sendMessage(content)
            AgentKind.CODEX -> codexBackend.sendMessage(content)
            AgentKind.OPENCODE -> openCodeBackend.sendMessage(content)
            AgentKind.AGY -> Unit
        }
    }

    fun stopStreaming(kind: AgentKind) {
        if (!initialized) return
        when (kind) {
            AgentKind.CLAUDE -> claudeBackend.stopStreaming()
            AgentKind.CODEX -> codexBackend.stopStreaming()
            AgentKind.OPENCODE -> openCodeBackend.stopStreaming()
            AgentKind.AGY -> Unit
        }
    }

    fun isStreaming(kind: AgentKind): Boolean {
        if (!initialized) return false
        return when (kind) {
            AgentKind.CLAUDE -> claudeBackend.isStreaming.value
            AgentKind.CODEX -> codexBackend.isStreaming.value
            AgentKind.OPENCODE -> openCodeBackend.isStreaming.value
            AgentKind.AGY -> false
        }
    }

    fun retryConnections(kind: AgentKind) {
        if (!initialized) return
        ensureStarted()
        when (kind) {
            AgentKind.CLAUDE -> {
                claudeBackend.retryConnections()
                claudeAccount.refreshStatus()
            }
            AgentKind.CODEX -> codexBackend.retryConnections()
            AgentKind.OPENCODE -> openCodeBackend.retryConnections()
            AgentKind.AGY -> Unit
        }
    }

    fun onAppForegrounded() {
        if (!initialized || !started) return
        claudeBackend.onAppForegrounded()
        if (claudeAccount.state.value != ClaudeStatus.READY) {
            claudeAccount.refreshStatus()
        }
        codexBackend.onAppForegrounded()
        openCodeBackend.onAppForegrounded()
    }

    /**
     * Routes a composer submit cleanly for Claude Code, Codex, or OpenCode without
     * falling through into Gemini / AGY generation.
     */
    fun dispatchComposerInput(
        kind: AgentKind,
        cleanPrompt: String,
        attachments: List<ChatAttachment>,
        onToast: (String) -> Unit = {}
    ): ComposerSlashAction {
        if (!initialized) return ComposerSlashAction.HANDLED
        ensureStarted()
        if (attachments.isEmpty()) {
            val lower = cleanPrompt.trim().lowercase()
            when {
                lower == "/clear" || lower == "/new" -> {
                    selectAgentBackend(kind, forceNewChat = true)
                    return ComposerSlashAction.HANDLED
                }
                lower == "/model" || lower == "/models" -> {
                    return ComposerSlashAction.OPEN_MODEL_SHEET
                }
                kind == AgentKind.CODEX && (lower == "/compact" || lower == "/review" || lower.startsWith("/review ")) -> {
                    if (lower == "/compact") {
                        codexBackend.compact()
                    } else {
                        codexBackend.startReview(cleanPrompt.trim().substringAfter(" ", "").trim().ifBlank { null })
                    }
                    return ComposerSlashAction.HANDLED
                }
            }
            when (kind) {
                AgentKind.CLAUDE -> {
                    when (val cmd = claudeBackend.appCommand(cleanPrompt)) {
                        is ClaudeAppCommand.Usage -> {
                            _uiCommandEvents.tryEmit("usage")
                            return ComposerSlashAction.HANDLED
                        }
                        is ClaudeAppCommand.Context -> {
                            _uiCommandEvents.tryEmit("context")
                            return ComposerSlashAction.HANDLED
                        }
                        is ClaudeAppCommand.Mcp, is ClaudeAppCommand.Settings -> {
                            return ComposerSlashAction.OPEN_CLAUDE_SETTINGS
                        }
                        is ClaudeAppCommand.NewChat -> {
                            selectAgentBackend(AgentKind.CLAUDE, forceNewChat = true)
                            return ComposerSlashAction.HANDLED
                        }
                        is ClaudeAppCommand.ModelPicker -> {
                            return ComposerSlashAction.OPEN_MODEL_SHEET
                        }
                        is ClaudeAppCommand.Done -> {
                            onToast(cmd.message)
                            return ComposerSlashAction.HANDLED
                        }
                        null -> Unit
                    }
                }
                AgentKind.CODEX -> {
                    when (codexBackend.appCommand(cleanPrompt)) {
                        CodexChatBackend.AppCommand.MODEL_PICKER -> return ComposerSlashAction.OPEN_MODEL_SHEET
                        CodexChatBackend.AppCommand.SETTINGS, CodexChatBackend.AppCommand.MCP -> return ComposerSlashAction.OPEN_CODEX_SETTINGS
                        CodexChatBackend.AppCommand.NEW_CHAT -> {
                            selectAgentBackend(AgentKind.CODEX, forceNewChat = true)
                            return ComposerSlashAction.HANDLED
                        }
                        null -> Unit
                    }
                }
                AgentKind.OPENCODE -> {
                    if (lower == "/mcp" || lower == "/config") return ComposerSlashAction.OPEN_OPENCODE_SETTINGS
                }
                AgentKind.AGY -> Unit
            }
        }
        sendMessage(kind, cleanPrompt, attachments)
        return ComposerSlashAction.HANDLED
    }
}

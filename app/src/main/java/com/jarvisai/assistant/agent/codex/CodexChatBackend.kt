package com.jarvisai.assistant.agent.codex

import android.content.Context
import com.jarvisai.assistant.agent.AgentApprovalRequest
import com.jarvisai.assistant.agent.AgentChatBackend
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.agent.ChatMessage
import com.jarvisai.assistant.agent.ChatSessionStore
import com.jarvisai.assistant.agent.Conversation
import com.jarvisai.assistant.model.ToolCall
import com.jarvisai.assistant.model.ToolCallStatus
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.LocalTerminalBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/**
 * Phase 3: OpenAI Codex CLI Backend implementing [AgentChatBackend] backed by [ChatSessionStore].
 */
class CodexChatBackend(
    private val context: Context,
    private val store: ChatSessionStore = ChatSessionStore(
        agentKind = AgentKind.CODEX,
        defaultWorkingDir = LocalEnvironmentManager.getHomeDir(context).absolutePath
    )
) : AgentChatBackend {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    val preferences = CodexPreferences(context)
    val bridgeClient = CodexBridgeClient()

    override val kind: AgentKind = AgentKind.CODEX
    override val conversations: StateFlow<List<Conversation>> = store.conversations
    override val currentConversation: StateFlow<Conversation?> = store.currentConversation
    override val messages: StateFlow<List<ChatMessage>> = store.messages
    override val isStreaming: StateFlow<Boolean> = store.isStreaming
    override val isLoadingConversation: StateFlow<Boolean> = store.isLoadingConversation
    override val conversationError: StateFlow<String?> = store.conversationError
    override val pendingApproval: StateFlow<AgentApprovalRequest?> = store.pendingApproval

    private val _lastWorkspaceDiff = MutableStateFlow("")
    val lastWorkspaceDiff: StateFlow<String> = _lastWorkspaceDiff.asStateFlow()

    private val _bridgeStatus = MutableStateFlow<CodexStatus?>(null)
    val bridgeStatus: StateFlow<CodexStatus?> = _bridgeStatus.asStateFlow()

    init {
        com.jarvisai.assistant.data.context.GlobalContext.init(context)
        com.jarvisai.assistant.data.remote.PromptExpansion.init(context)
        store.ensureActiveConversation(defaultModel = preferences.state.value.model)
    }

    suspend fun refreshBridgeStatus(): Result<CodexStatus> {
        return bridgeClient.status().onSuccess { _bridgeStatus.value = it }
    }

    private fun resolveWorkingDirectory(): String {
        val configured = preferences.state.value.workingDirectory
        return configured.ifBlank { LocalEnvironmentManager.getHomeDir(context).absolutePath }
    }

    suspend fun refreshWorkspaceDiff() {
        val dir = resolveWorkingDirectory()
        val diffRes = LocalTerminalBridge.instance.executeCommand("cd '$dir' && git diff --stat 2>/dev/null || true")
        _lastWorkspaceDiff.value = diffRes.output.trim()
    }

    override fun startNewChat() {
        val conv = store.createNewConversation(
            title = "Codex Task ${conversations.value.size + 1}",
            workingDirectory = resolveWorkingDirectory(),
            modelId = preferences.state.value.model
        )
        com.jarvisai.assistant.data.context.GlobalContext.restart(conv.id)
    }

    override fun selectConversation(id: String) {
        store.selectConversation(id)
        val dir = store.currentConversation.value?.workingDirectory
        scope.launch { com.jarvisai.assistant.data.checkpoint.ProjectCheckpoints.warm(dir) }
    }

    override fun sendMessage(content: String) {
        if (content.isBlank()) return
        val cfg = preferences.state.value
        val conv = store.ensureActiveConversation(defaultModel = cfg.model)
        val hasEarlier = store.messages.value.any { it.conversationId == conv.id }
        val displayContent = com.jarvisai.assistant.data.remote.PromptExpansion.collapse(content)
        val expanded = com.jarvisai.assistant.data.remote.PromptExpansion.expand(content, context)
        val (outboundPrompt, ctxFingerprint) = com.jarvisai.assistant.data.context.GlobalContext.wrap(
            chatId = conv.id,
            hasEarlierMessages = hasEarlier,
            text = expanded,
            after = true
        )
        val userMsgId = UUID.randomUUID().toString()
        val workDir = resolveWorkingDirectory()
        store.appendMessage(
            ChatMessage(
                id = userMsgId,
                conversationId = conv.id,
                role = "user",
                content = displayContent,
                checkpointKey = userMsgId
            )
        )
        com.jarvisai.assistant.data.checkpoint.ProjectCheckpoints.beforeTurnInBackground(
            agent = AgentKind.CODEX,
            chatId = conv.id,
            workspaceUri = workDir,
            key = userMsgId,
            title = displayContent
        )
        store.setError(null)
        store.setStreaming(true)

        val assistantMsgId = UUID.randomUUID().toString()
        val cleanPrompt = outboundPrompt.replace("'", "'\\''")

        activeJob?.cancel()
        activeJob = scope.launch {
            if (ctxFingerprint != null) {
                com.jarvisai.assistant.data.context.GlobalContext.markSent(conv.id, ctxFingerprint)
            }
            var cancelled = false
            try {
                val cmd = "cd '$workDir' && codex exec --full-auto --json --model ${cfg.model} '$cleanPrompt' 2>&1 || codex exec --model ${cfg.model} '$cleanPrompt' 2>&1"
                LocalTerminalBridge.instance.executeStreamingCommand(
                    command = cmd,
                    workingDir = workDir,
                    timeoutMs = 240_000L
                ) { line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                        runCatching {
                            val json = JSONObject(trimmed)
                            when (json.optString("type")) {
                                "reasoning", "thinking" -> {
                                    val summary = json.optString("text", json.optString("summary"))
                                    if (summary.isNotBlank()) {
                                        store.upsertStreamingAssistantMessage(
                                            conversationId = conv.id,
                                            messageId = assistantMsgId,
                                            thoughtDelta = summary + "\n",
                                            modelUsed = cfg.model,
                                            isStreaming = true
                                        )
                                    }
                                }
                                "command_execution", "patch_apply" -> {
                                    val commandStr = json.optString("command", json.optString("file_path", "workspace edit"))
                                    val tc = ToolCall(
                                        id = json.optString("id", UUID.randomUUID().toString()),
                                        name = json.optString("type", "CodexTool"),
                                        status = ToolCallStatus.SUCCESS,
                                        command = commandStr
                                    )
                                    store.upsertStreamingAssistantMessage(
                                        conversationId = conv.id,
                                        messageId = assistantMsgId,
                                        toolCall = tc,
                                        modelUsed = cfg.model,
                                        isStreaming = true
                                    )
                                }
                                else -> {
                                    val textChunk = json.optString("content", json.optString("text", trimmed))
                                    store.upsertStreamingAssistantMessage(
                                        conversationId = conv.id,
                                        messageId = assistantMsgId,
                                        textDelta = textChunk + "\n",
                                        modelUsed = cfg.model,
                                        isStreaming = true
                                    )
                                }
                            }
                        }.onFailure {
                            store.upsertStreamingAssistantMessage(
                                conversationId = conv.id,
                                messageId = assistantMsgId,
                                textDelta = line + "\n",
                                modelUsed = cfg.model,
                                isStreaming = true
                            )
                        }
                    } else {
                        store.upsertStreamingAssistantMessage(
                            conversationId = conv.id,
                            messageId = assistantMsgId,
                            textDelta = line + "\n",
                            modelUsed = cfg.model,
                            isStreaming = true
                        )
                    }
                }

                store.updateMessage(conv.id, assistantMsgId) { it.copy(isStreaming = false) }
                refreshWorkspaceDiff()
            } catch (ce: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw ce
            } catch (e: Exception) {
                store.setError("Codex error: ${e.localizedMessage ?: "Failed to run codex CLI"}")
            } finally {
                store.setStreaming(false)
                if (!cancelled) {
                    com.jarvisai.assistant.agent.ChatCompletionMonitor.notifyTurnCompleted(conv)
                }
            }
        }
    }

    override fun stopStreaming() {
        activeJob?.cancel()
        activeJob = null
        scope.launch {
            LocalTerminalBridge.instance.executeCommand("pkill -f 'codex' 2>/dev/null || true")
        }
        store.setStreaming(false)
    }

    override fun deleteConversation(id: String) {
        com.jarvisai.assistant.data.context.GlobalContext.forget(id)
        store.deleteConversation(id)
    }

    override fun forkConversation(id: String) {
        store.forkConversation(id)
    }

    override fun retryConnections() {
        scope.launch {
            refreshBridgeStatus()
            refreshWorkspaceDiff()
        }
    }

    override fun onAppForegrounded() {
        scope.launch {
            refreshBridgeStatus()
            refreshWorkspaceDiff()
        }
    }

    override fun resolveApproval(requestId: String, allow: Boolean, alwaysAllowForSession: Boolean) {
        val pending = store.pendingApproval.value
        store.setPendingApproval(null)
        if (!allow) {
            stopStreaming()
            store.setError("Codex task aborted: tool permission denied.")
            return
        }
        if (alwaysAllowForSession && pending != null) {
            preferences.setApprovalPolicy(CodexConfigState.ApprovalPolicy.FULL_AUTO)
            com.jarvisai.assistant.agent.CommandsPermissionManager.addOrUpdateRule(
                context = context,
                action = "bash",
                pattern = pending.commandOrInput.ifBlank { pending.toolName },
                decision = "ALLOW"
            )
        }
    }
}

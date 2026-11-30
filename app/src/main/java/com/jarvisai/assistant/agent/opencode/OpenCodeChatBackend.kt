package com.jarvisai.assistant.agent.opencode

import android.content.Context
import com.jarvisai.assistant.agent.AgentApprovalRequest
import com.jarvisai.assistant.agent.AgentChatBackend
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.agent.ChatMessage
import com.jarvisai.assistant.agent.ChatSessionStore
import com.jarvisai.assistant.agent.Conversation
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.LocalTerminalBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Phase 3: OpenCode multi-provider CLI & HTTP Bridge Backend implementing [AgentChatBackend].
 */
class OpenCodeChatBackend(
    private val context: Context,
    private val store: ChatSessionStore = ChatSessionStore(
        agentKind = AgentKind.OPENCODE,
        defaultWorkingDir = LocalEnvironmentManager.getHomeDir(context).absolutePath
    )
) : AgentChatBackend {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    val auth = OpenCodeAuth(context)
    val bridgeClient = OpenCodeBridgeClient()
    val prefs = OpenCodePreferences(context)

    override val kind: AgentKind = AgentKind.OPENCODE
    override val conversations: StateFlow<List<Conversation>> = store.conversations
    override val currentConversation: StateFlow<Conversation?> = store.currentConversation
    override val messages: StateFlow<List<ChatMessage>> = store.messages
    override val isStreaming: StateFlow<Boolean> = store.isStreaming
    override val isLoadingConversation: StateFlow<Boolean> = store.isLoadingConversation
    override val conversationError: StateFlow<String?> = store.conversationError
    override val pendingApproval: StateFlow<AgentApprovalRequest?> = store.pendingApproval

    init {
        com.jarvisai.assistant.data.context.GlobalContext.init(context)
        com.jarvisai.assistant.data.remote.PromptExpansion.init(context)
        val activeProvider = auth.getActiveProvider()
        val defaultModel = prefs.model.value.ifBlank { "${activeProvider.providerId}/${activeProvider.selectedModel}" }
        store.ensureActiveConversation(defaultModel = defaultModel)
    }

    override fun startNewChat() {
        val activeProvider = auth.getActiveProvider()
        val defaultModel = prefs.model.value.ifBlank { "${activeProvider.providerId}/${activeProvider.selectedModel}" }
        val conv = store.createNewConversation(
            title = "OpenCode Session ${conversations.value.size + 1}",
            workingDirectory = LocalEnvironmentManager.getHomeDir(context).absolutePath,
            modelId = defaultModel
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
        val activeProvider = auth.getActiveProvider()
        val modelSpec = prefs.model.value.ifBlank { "${activeProvider.providerId}/${activeProvider.selectedModel}" }
        val conv = store.ensureActiveConversation(defaultModel = modelSpec)
        val workDir = conv.workingDirectory.ifBlank { LocalEnvironmentManager.getHomeDir(context).absolutePath }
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
            agent = AgentKind.OPENCODE,
            chatId = conv.id,
            workspaceUri = workDir,
            key = userMsgId,
            title = displayContent
        )
        store.setError(null)
        store.setStreaming(true)

        val assistantMsgId = UUID.randomUUID().toString()

        activeJob?.cancel()
        activeJob = scope.launch {
            if (ctxFingerprint != null) {
                com.jarvisai.assistant.data.context.GlobalContext.markSent(conv.id, ctxFingerprint)
            }
            var cancelled = false
            try {
                val cleanPrompt = outboundPrompt.replace("'", "'\\''")
                val cmd = "cd '$workDir' && opencode run --model '$modelSpec' '$cleanPrompt' 2>&1"
                LocalTerminalBridge.instance.executeStreamingCommand(
                    command = cmd,
                    workingDir = workDir,
                    timeoutMs = 240_000L
                ) { line ->
                    store.upsertStreamingAssistantMessage(
                        conversationId = conv.id,
                        messageId = assistantMsgId,
                        textDelta = line + "\n",
                        modelUsed = modelSpec,
                        isStreaming = true
                    )
                }

                store.updateMessage(conv.id, assistantMsgId) { it.copy(isStreaming = false) }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw ce
            } catch (e: Exception) {
                store.setError("OpenCode execution failed: ${e.localizedMessage ?: "Unknown error"}")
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
            LocalTerminalBridge.instance.executeCommand("pkill -f 'opencode run' 2>/dev/null || true")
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
            bridgeClient.getStatus()
        }
    }

    override fun onAppForegrounded() {
        scope.launch {
            bridgeClient.getStatus()
        }
    }

    override fun resolveApproval(requestId: String, allow: Boolean, alwaysAllowForSession: Boolean) {
        val pending = store.pendingApproval.value
        store.setPendingApproval(null)
        if (!allow) {
            stopStreaming()
            store.setError("OpenCode tool execution denied by user.")
            return
        }
        if (alwaysAllowForSession && pending != null) {
            com.jarvisai.assistant.agent.CommandsPermissionManager.addOrUpdateRule(
                context = context,
                action = "bash",
                pattern = pending.commandOrInput.ifBlank { pending.toolName },
                decision = "ALLOW"
            )
        }
    }
}

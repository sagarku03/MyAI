package com.jarvisai.assistant.agent.opencode

import com.jarvisai.assistant.agent.ChatMessage
import com.jarvisai.assistant.model.ChoiceQuestionnaire
import com.jarvisai.assistant.model.QuestionnaireOption
import com.jarvisai.assistant.model.QuestionnaireQuestion
import com.jarvisai.assistant.model.ToolCall
import com.jarvisai.assistant.model.ToolCallStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Folds OpenCode v2 `/session/{id}/message` payloads and SSE `/event` streams
 * into Agentra [ChatMessage] and [ToolCall] objects.
 */
class OpenCodeTranscript(var sessionId: String = "") {

    class Part(val key: String, val kind: Kind) {
        enum class Kind { TEXT, REASONING, TOOL }
        val text = StringBuilder()
        var streaming = false
        var toolName: String = ""
        var toolStatus: ToolCallStatus = ToolCallStatus.RUNNING
        var toolInput: JsonObject = JsonObject(emptyMap())
        var toolOutput: String = ""
        var toolError: String? = null
        var startedAt: Long? = null
        var endedAt: Long? = null
        var exitCode: Int? = null
    }

    class Msg(val id: String, val role: String, var created: Long) {
        var text: String = ""
        val parts = mutableListOf<Part>()
        var model: String? = null
        var agent: String? = null
        var inputTokens = 0L
        var outputTokens = 0L
        var cacheRead = 0L
        var cost = 0.0
        var error: String? = null
        var errorTitle: String? = null
        var completed: Long? = null
    }

    private val messages = LinkedHashMap<String, Msg>()

    fun clear(newSessionId: String = sessionId) {
        sessionId = newSessionId
        messages.clear()
    }

    fun applyEvent(event: JsonObject) {
        val type = event.str("type").orEmpty()
        val props = event.o("properties") ?: event
        when (type) {
            "message.updated" -> {
                val info = props.o("info") ?: props
                val id = info.str("id") ?: return
                val msg = messages.getOrPut(id) {
                    Msg(id, info.str("role") ?: "assistant", info.o("time").long("created") ?: System.currentTimeMillis())
                }
                msg.model = modelRef(info.o("model")) ?: info.str("modelID") ?: msg.model
                msg.agent = info.str("agent") ?: msg.agent
                msg.completed = info.o("time").long("completed") ?: msg.completed
                val tokens = info.o("tokens")
                if (tokens != null) {
                    msg.inputTokens = tokens.long("input") ?: msg.inputTokens
                    msg.outputTokens = tokens.long("output") ?: msg.outputTokens
                    msg.cacheRead = tokens.o("cache").long("read") ?: msg.cacheRead
                }
                msg.cost = info.dbl("cost") ?: msg.cost
                info.o("error")?.let { err ->
                    msg.errorTitle = err.str("name") ?: "OpenCode error"
                    msg.error = err.o("data").str("message") ?: err.str("message") ?: msg.errorTitle
                }
            }
            "message.part.updated" -> {
                val partObj = props.o("part") ?: props
                val msgId = partObj.str("messageID") ?: return
                val partId = partObj.str("id") ?: return
                val msg = messages.getOrPut(msgId) { Msg(msgId, "assistant", System.currentTimeMillis()) }
                val pType = partObj.str("type").orEmpty()
                val kind = when (pType) {
                    "reasoning" -> Part.Kind.REASONING
                    "tool" -> Part.Kind.TOOL
                    else -> Part.Kind.TEXT
                }
                val existing = msg.parts.firstOrNull { it.key == partId }
                    ?: Part(partId, kind).also { msg.parts += it }
                when (kind) {
                    Part.Kind.TEXT, Part.Kind.REASONING -> {
                        val delta = props.str("delta")
                        val full = partObj.str("text")
                        if (!delta.isNullOrEmpty()) {
                            existing.text.append(delta)
                        } else if (!full.isNullOrEmpty()) {
                            existing.text.setLength(0)
                            existing.text.append(full)
                        }
                        existing.streaming = partObj.o("time").long("end") == null
                    }
                    Part.Kind.TOOL -> {
                        existing.toolName = partObj.str("tool") ?: existing.toolName
                        val st = partObj.o("state")
                        existing.toolInput = st.o("input") ?: existing.toolInput
                        existing.toolOutput = st.str("output").orEmpty()
                        existing.toolError = st.str("error")
                        val rawStatus = st.str("status")
                        existing.toolStatus = when (rawStatus) {
                            "completed" -> ToolCallStatus.SUCCESS
                            "error" -> ToolCallStatus.FAILED
                            else -> ToolCallStatus.RUNNING
                        }
                        existing.startedAt = st.o("time").long("start") ?: existing.startedAt
                        existing.endedAt = st.o("time").long("end") ?: existing.endedAt
                        existing.streaming = existing.toolStatus == ToolCallStatus.RUNNING
                    }
                }
            }
        }
    }

    fun toChatMessages(): List<ChatMessage> {
        return messages.values.sortedBy { it.created }.map { m ->
            val body = m.parts.filter { it.kind == Part.Kind.TEXT }.joinToString("") { it.text }.ifBlank { m.text }
            val thought = m.parts.filter { it.kind == Part.Kind.REASONING }.joinToString("\n") { it.text }.takeIf { it.isNotBlank() }
            val tools = m.parts.filter { it.kind == Part.Kind.TOOL }.map { p ->
                val dur = ((p.endedAt ?: System.currentTimeMillis()) - (p.startedAt ?: System.currentTimeMillis())).coerceAtLeast(0L)
                ToolCall(
                    id = safeId(p.key),
                    name = p.toolName.ifBlank { "tool" },
                    command = describeTool(p.toolName, p.toolInput),
                    args = p.toolInput.toString(),
                    output = p.toolError ?: p.toolOutput,
                    status = p.toolStatus,
                    durationMs = dur,
                    exitCode = p.exitCode
                )
            }
            val finalContent = buildString {
                append(body)
                if (!m.error.isNullOrBlank()) {
                    if (isNotEmpty()) append("\n\n")
                    append("**${m.errorTitle ?: "Error"}**: ${m.error}")
                }
            }
            ChatMessage(
                id = m.id,
                conversationId = sessionId,
                role = m.role,
                content = finalContent,
                thoughtText = thought,
                toolCalls = tools,
                modelUsed = m.model,
                inputTokens = m.inputTokens.toInt(),
                outputTokens = m.outputTokens.toInt(),
                cachedTokens = m.cacheRead.toInt(),
                costUsd = m.cost,
                timestampMs = m.created,
                isStreaming = m.role == "assistant" && m.completed == null && m.parts.any { it.streaming }
            )
        }
    }

    fun buildQuestionnaire(title: String, questionsJson: JsonArray): ChoiceQuestionnaire? {
        val qs = questionsJson.mapNotNull { el ->
            val q = el.obj() ?: return@mapNotNull null
            val header = q.str("header") ?: q.str("question") ?: return@mapNotNull null
            val opts = q.a("options").orEmpty().mapNotNull { o ->
                val obj = o.obj() ?: return@mapNotNull null
                val label = obj.str("label") ?: return@mapNotNull null
                QuestionnaireOption(id = label, text = label, label = label, description = obj.str("description").orEmpty())
            }
            QuestionnaireQuestion(
                question = q.str("question") ?: header,
                options = opts,
                isMultiSelect = q.bool("multiple") == true
            )
        }
        return if (qs.isEmpty()) null else ChoiceQuestionnaire(title = title.ifBlank { "OpenCode Question" }, questions = qs)
    }

    companion object {
        const val MAX_RETRIES = 3
        private val UNSAFE_ID = Regex("[^A-Za-z0-9_-]")

        fun safeId(raw: String): String = raw.replace(UNSAFE_ID, "_")
        fun formToolId(formId: String) = "form_" + safeId(formId)

        fun modelRef(m: JsonObject?): String? {
            val id = m.str("id") ?: return null
            val provider = m.str("providerID") ?: return id
            return "$provider/$id"
        }

        fun contentText(content: JsonArray?): String =
            content.orEmpty().mapNotNull { c -> c.obj()?.takeIf { it.str("type") == "text" }?.str("text") }.joinToString("\n").trim()

        fun describeTool(name: String, input: JsonObject): String {
            fun s(vararg keys: String) = keys.firstNotNullOfOrNull { input.str(it)?.takeIf { v -> v.isNotBlank() } }.orEmpty()
            fun file(vararg keys: String) = s(*keys).let { p -> p.substringAfterLast('/').ifBlank { p } }
            return when (name.lowercase()) {
                "shell", "bash" -> s("command", "cmd")
                "read", "view" -> file("path", "filePath", "file_path")
                "edit", "write", "patch", "multiedit" -> file("path", "filePath", "file_path")
                "apply_patch" -> "Apply patch"
                "glob", "find" -> s("pattern", "glob")
                "grep", "search" -> s("pattern", "query") + s("path").takeIf { it.isNotBlank() }?.let { " in $it" }.orEmpty()
                "list", "ls" -> s("path").ifBlank { "." }
                "websearch", "web_search" -> s("query")
                "webfetch", "fetch" -> s("url")
                "task", "agent", "subagent" -> s("description", "prompt").take(80).ifBlank { "Subagent" }
                "todowrite" -> {
                    val todos = input.a("todos").orEmpty().mapNotNull { it.obj() }
                    "Todo list (${todos.count { it.str("status") == "completed" }}/${todos.size})"
                }
                "skill" -> s("name", "id")
                else -> input.entries.firstOrNull { it.value is JsonPrimitive }?.let { (it.value as JsonPrimitive).contentOrNull?.take(80) }.orEmpty()
            }.ifBlank { name }
        }

        fun todoChecklist(input: JsonObject): String =
            input.a("todos").orEmpty().mapNotNull { it.obj() }.joinToString("\n") { t ->
                val mark = when (t.str("status")) {
                    "completed" -> "[x]"
                    "in_progress" -> "[~]"
                    else -> "[ ]"
                }
                "$mark ${t.str("content").orEmpty()}"
            }
    }
}

package com.jarvisai.assistant.agent.codex

import com.jarvisai.assistant.agent.ChatMessage
import com.jarvisai.assistant.agent.opencode.a
import com.jarvisai.assistant.agent.opencode.long
import com.jarvisai.assistant.agent.opencode.o
import com.jarvisai.assistant.agent.opencode.obj
import com.jarvisai.assistant.agent.opencode.str
import com.jarvisai.assistant.model.ChoiceQuestionnaire
import com.jarvisai.assistant.model.QuestionnaireOption
import com.jarvisai.assistant.model.QuestionnaireQuestion
import com.jarvisai.assistant.model.TokenUsage
import com.jarvisai.assistant.model.ToolCall
import com.jarvisai.assistant.model.ToolCallStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Folds Codex `app-server` JSON-RPC notifications & turns into Agentra [ChatMessage] and [ToolCall] objects.
 */
class CodexTranscript(var threadId: String = "") {

    class Item(val id: String, var type: String, var json: JsonObject) {
        val text = StringBuilder()
        val summary = mutableListOf<StringBuilder>()
        val reasoning = StringBuilder()
        val output = StringBuilder()
        var streaming = false
        var startedAt: Long? = null
        var completedAt: Long? = null
    }

    class Turn(val id: String) {
        val items = LinkedHashMap<String, Item>()
        var rootTurnId: String? = null
        var model: String? = null
        var status = "inProgress"
        var error: JsonObject? = null
        var startedAt: Long? = null
        var completedAt: Long? = null
        var durationMs: Long? = null
        var plan: List<Pair<String, String>>? = null
        var usage: TokenUsage? = null
    }

    class Question(val key: String, val turnId: String?, val questions: List<JsonObject>)

    private val turns = LinkedHashMap<String, Turn>()
    var model: String? = null

    val isTurnActive: Boolean get() = turns.values.any { it.status == "inProgress" }
    val activeTurnId: String? get() = turns.values.lastOrNull { it.status == "inProgress" }?.id

    fun reset(id: String) {
        threadId = id
        turns.clear()
    }

    fun applyNotification(method: String, params: JsonObject) {
        val tId = params.str("turnId") ?: params.o("turn")?.str("id") ?: activeTurnId ?: "default"
        val turn = turns.getOrPut(tId) { Turn(tId).apply { startedAt = System.currentTimeMillis(); model = this@CodexTranscript.model } }
        when (method) {
            "turn/started" -> {
                turn.status = "inProgress"
                turn.startedAt = turn.startedAt ?: System.currentTimeMillis()
                turn.model = params.o("turn").str("model") ?: model
            }
            "turn/completed" -> {
                turn.status = params.o("turn").str("status") ?: "completed"
                turn.completedAt = System.currentTimeMillis()
                turn.durationMs = (turn.completedAt ?: 0L) - (turn.startedAt ?: 0L)
                turn.error = params.o("turn").o("error")
                turn.items.values.forEach { it.streaming = false }
            }
            "turn/plan/updated" -> {
                turn.plan = params.a("plan").orEmpty().mapNotNull { el ->
                    val o = el.obj() ?: return@mapNotNull null
                    val step = o.str("step") ?: return@mapNotNull null
                    val st = o.str("status") ?: "pending"
                    step to st
                }
            }
            "item/started" -> {
                val itemObj = params.o("item") ?: return
                val id = itemObj.str("id") ?: return
                val item = Item(id, itemObj.str("type").orEmpty(), itemObj).apply {
                    streaming = true
                    startedAt = System.currentTimeMillis()
                }
                turn.items[id] = item
            }
            "item/agentMessage/delta" -> {
                val itemId = params.str("itemId") ?: "msg"
                val delta = params.str("delta").orEmpty()
                val item = turn.items.getOrPut(itemId) { Item(itemId, "agentMessage", JsonObject(emptyMap())) }
                item.streaming = true
                item.text.append(delta)
            }
            "item/reasoning/summaryTextDelta" -> {
                val itemId = params.str("itemId") ?: "reason"
                val delta = params.str("delta").orEmpty()
                val idx = (params.long("summaryIndex") ?: 0L).toInt().coerceAtLeast(0)
                val item = turn.items.getOrPut(itemId) { Item(itemId, "reasoning", JsonObject(emptyMap())) }
                item.streaming = true
                while (item.summary.size <= idx) item.summary.add(StringBuilder())
                item.summary[idx].append(delta)
            }
            "item/commandExecution/outputDelta" -> {
                val itemId = params.str("itemId") ?: return
                val delta = params.str("delta").orEmpty()
                val item = turn.items.getOrPut(itemId) { Item(itemId, "commandExecution", JsonObject(emptyMap())) }
                item.streaming = true
                if (item.output.length < MAX_OUTPUT) item.output.append(delta)
            }
            "item/completed" -> {
                val itemObj = params.o("item") ?: return
                val id = itemObj.str("id") ?: return
                val existing = turn.items.getOrPut(id) { Item(id, itemObj.str("type").orEmpty(), itemObj) }
                existing.json = itemObj
                existing.streaming = false
                existing.completedAt = System.currentTimeMillis()
                itemObj.str("text")?.takeIf { existing.text.isEmpty() }?.let { existing.text.append(it) }
            }
        }
    }

    fun buildMessages(): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        turns.values.forEach { t ->
            val turnRunning = t.status == "inProgress"
            val assistantText = StringBuilder()
            val thoughtText = StringBuilder()
            val tools = mutableListOf<ToolCall>()

            t.items.values.forEach { item ->
                when (item.type) {
                    "userMessage" -> {
                        val txt = item.json.str("text")
                            ?: item.json.a("content").orEmpty().mapNotNull { it.obj()?.str("text") }.joinToString("\n")
                        if (txt.isNotBlank()) {
                            out += ChatMessage(id = item.id, conversationId = threadId, role = "user", content = txt)
                        }
                    }
                    "agentMessage", "plan" -> {
                        val body = item.text.toString().ifBlank { item.json.str("text").orEmpty() }
                        if (body.isNotBlank()) {
                            if (assistantText.isNotEmpty()) assistantText.append("\n\n")
                            assistantText.append(body)
                        }
                    }
                    "reasoning" -> {
                        val s = item.summary.joinToString("\n") { it.toString() }.ifBlank { item.reasoning.toString() }
                        if (s.isNotBlank()) {
                            if (thoughtText.isNotEmpty()) thoughtText.append("\n")
                            thoughtText.append(s)
                        }
                    }
                    else -> {
                        toToolCall(t, item, turnRunning)?.let { tools += it }
                    }
                }
            }

            t.plan?.let { plan ->
                val done = plan.count { it.second == "completed" }
                tools += ToolCall(
                    id = planKey(t.id),
                    name = "update_plan",
                    command = "Plan ($done/${plan.size} done)",
                    status = if (turnRunning && done < plan.size) ToolCallStatus.RUNNING else ToolCallStatus.SUCCESS,
                    output = plan.joinToString("\n") { (step, st) ->
                        val mark = when (st) {
                            "completed" -> "[x]"
                            "inProgress" -> "[~]"
                            else -> "[ ]"
                        }
                        "$mark $step"
                    }
                )
            }

            if (assistantText.isNotEmpty() || thoughtText.isNotEmpty() || tools.isNotEmpty() || t.error != null) {
                t.error?.let { err ->
                    val title = errorTitle(err)
                    val msg = err.str("message") ?: err.str("additionalDetails") ?: title
                    if (assistantText.isNotEmpty()) assistantText.append("\n\n")
                    assistantText.append("**$title**: $msg")
                }
                out += ChatMessage(
                    id = "turn_${t.id}",
                    conversationId = threadId,
                    role = "assistant",
                    content = assistantText.toString(),
                    thoughtText = thoughtText.toString().takeIf { it.isNotBlank() },
                    thoughtDurationMs = t.durationMs ?: 0L,
                    toolCalls = tools,
                    modelUsed = t.model ?: model,
                    inputTokens = t.usage?.promptTokens ?: 0,
                    outputTokens = t.usage?.outputTokens ?: 0,
                    cachedTokens = t.usage?.cachedTokens ?: 0,
                    isStreaming = turnRunning
                )
            }
        }
        return out
    }

    private fun toToolCall(t: Turn, item: Item, turnRunning: Boolean): ToolCall? {
        val j = item.json
        val id = safeId(item.id)
        val duration = ((item.completedAt ?: System.currentTimeMillis()) - (item.startedAt ?: System.currentTimeMillis())).coerceAtLeast(0L)
        fun mapStatus(raw: String?): ToolCallStatus = when (raw) {
            "completed", "success" -> ToolCallStatus.SUCCESS
            "failed", "declined", "error" -> ToolCallStatus.FAILED
            else -> if (turnRunning && item.streaming) ToolCallStatus.RUNNING else ToolCallStatus.SUCCESS
        }
        return when (item.type) {
            "commandExecution" -> ToolCall(
                id = id,
                name = "bash",
                command = unwrapShell(j.str("command").orEmpty()).ifBlank { "bash" },
                output = item.output.toString().ifBlank { j.str("aggregatedOutput").orEmpty() },
                status = mapStatus(j.str("status")),
                durationMs = j.long("durationMs") ?: duration,
                exitCode = j.long("exitCode")?.toInt()
            )
            "fileChange" -> {
                val changes = j.a("changes").orEmpty().mapNotNull { it.obj() }
                val firstPath = changes.firstOrNull()?.str("path")?.substringAfterLast('/') ?: "workspace edit"
                val diffs = changes.joinToString("\n\n") { c ->
                    val p = c.str("path").orEmpty()
                    (if (p.isNotBlank()) "// $p\n" else "") + diffOf(c)
                }
                ToolCall(
                    id = id,
                    name = "edit_file",
                    command = firstPath,
                    output = diffs,
                    status = mapStatus(j.str("status")),
                    durationMs = duration
                )
            }
            "mcpToolCall" -> ToolCall(
                id = id,
                name = listOfNotNull(j.str("server"), j.str("tool")).joinToString(".").ifBlank { "mcp" },
                command = j.str("arguments").orEmpty(),
                output = j.str("result") ?: j.str("error").orEmpty(),
                status = mapStatus(j.str("status")),
                durationMs = j.long("durationMs") ?: duration
            )
            "webSearch" -> ToolCall(
                id = id,
                name = "web_search",
                command = j.str("query")?.ifBlank { null } ?: j.o("action").str("query") ?: "Web search",
                status = mapStatus(j.str("status"))
            )
            else -> null
        }
    }

    fun questionnaireOf(q: Question): ChoiceQuestionnaire? {
        val questions = q.questions.mapNotNull { o ->
            val qid = o.str("id") ?: return@mapNotNull null
            val opts = o.a("options").orEmpty().mapNotNull { it.obj() }
            QuestionnaireQuestion(
                id = qid,
                question = o.str("question") ?: o.str("header") ?: qid,
                options = opts.mapNotNull { op ->
                    op.str("label")?.let { lbl ->
                        QuestionnaireOption(id = lbl, text = lbl, label = lbl, description = op.str("description").orEmpty())
                    }
                },
                isMultiSelect = false
            )
        }
        if (questions.isEmpty()) return null
        return ChoiceQuestionnaire(title = "Codex has a question", questions = questions)
    }

    companion object {
        private const val MAX_OUTPUT = 200_000
        private val UNSAFE_ID = Regex("[^A-Za-z0-9_-]")

        fun safeId(raw: String): String = raw.replace(UNSAFE_ID, "_")
        fun questionToolId(key: String) = "codexq_" + safeId(key)
        private fun planKey(turnId: String) = "plan_$turnId"

        fun unwrapShell(command: String): String {
            val m = Regex("^\\S*(?:ba|z)?sh\\s+-l?c\\s+(['\"])(.*)\\1\\s*$", RegexOption.DOT_MATCHES_ALL).find(command.trim())
            return m?.groupValues?.get(2) ?: command
        }

        fun diffOf(change: JsonObject): String {
            val diff = change.str("diff").orEmpty()
            return when (change.o("kind").str("type")) {
                "add" -> diff.trimEnd('\n').lines().joinToString("\n") { "+$it" }
                "delete" -> diff.trimEnd('\n').lines().joinToString("\n") { "-$it" }
                else -> diff.lines()
                    .filterNot { it.startsWith("--- ") || it.startsWith("+++ ") || it.startsWith("diff --git") || it.startsWith("index ") }
                    .joinToString("\n")
                    .trimEnd('\n')
            }
        }

        fun errorTitle(e: JsonObject): String {
            val info = e["codexErrorInfo"]
            val kind = (info as? JsonPrimitive)?.contentOrNull ?: (info as? JsonObject)?.keys?.firstOrNull().orEmpty()
            return when (kind) {
                "usageLimitExceeded" -> "Usage limit reached"
                "unauthorized" -> "Not signed in to Codex"
                "contextWindowExceeded" -> "Conversation too long"
                "rateLimitExceeded", "serverOverloaded" -> "Codex is busy"
                "modelNotFound" -> "Model not available"
                "sandboxError" -> "Sandbox error"
                "httpConnectionFailed", "responseStreamConnectionFailed", "responseStreamDisconnected" -> "Connection problem"
                else -> "Codex error"
            }
        }

        fun errorMarker(title: String, message: String, details: String?): String {
            val err = buildJsonObject {
                put("title", title)
                put("userMessage", message)
                put("shortError", message)
                put("fullError", details.orEmpty())
            }
            return "<!-- error -->\n${CodexJson.encodeToString(JsonObject.serializer(), err)}\n<!-- /error -->"
        }
    }
}

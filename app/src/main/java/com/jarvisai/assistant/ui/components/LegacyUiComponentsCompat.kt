package com.jarvisai.assistant.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvisai.assistant.domain.model.ChoiceOption as DomainChoiceOption
import com.jarvisai.assistant.domain.model.ChoiceQuestion as DomainChoiceQuestion
import com.jarvisai.assistant.domain.model.ChoiceQuestionnaire as DomainChoiceQuestionnaire
import com.jarvisai.assistant.domain.model.ToolCall as DomainToolCall
import com.jarvisai.assistant.domain.model.ToolType as DomainToolType
import com.jarvisai.assistant.model.ChoiceQuestionnaire
import com.jarvisai.assistant.model.ChoiceResponseItem
import com.jarvisai.assistant.model.QuestionnaireQuestion
import com.jarvisai.assistant.model.ToolCall
import com.jarvisai.assistant.model.ToolCallStatus

fun ToolCall.toDomainToolCall(): DomainToolCall {
    val norm = name.lowercase().trim()
    val inferredType = when {
        questionnaire != null -> DomainToolType.ASK_CHOICE
        norm in setOf("bash", "run_command", "shell", "terminal_exec", "shell_exec", "command_status") -> DomainToolType.BASH
        norm in setOf("read_file", "view_file", "view_file_outline", "view_code_item", "ast_outline") -> DomainToolType.VIEW_FILE
        norm in setOf("write_to_file", "write_file", "edit_file", "replace_file_content", "multi_replace_file_content", "code_action", "file_change") -> DomainToolType.EDIT_FILE
        norm in setOf("list_dir", "list_directory") -> DomainToolType.LIST_DIR
        norm in setOf("grep_search", "search", "code_search") -> DomainToolType.GREP_SEARCH
        norm in setOf("find_by_name", "find") -> DomainToolType.FIND
        norm in setOf("web_search", "search_web") -> DomainToolType.SEARCH_WEB
        norm in setOf("read_url_content", "read_url") -> DomainToolType.READ_URL
        norm == "generate_image" -> DomainToolType.GENERATE_IMAGE
        norm.startsWith("mcp_") -> DomainToolType.MCP
        else -> DomainToolType.UNKNOWN
    }
    val domainStatus = when (status) {
        ToolCallStatus.RUNNING -> "RUNNING"
        ToolCallStatus.FAILED -> "FAILED"
        ToolCallStatus.PENDING_APPROVAL -> "PENDING_APPROVAL"
        ToolCallStatus.SUCCESS -> "SUCCESS"
    }
    val domainQuestionnaire = questionnaire?.let { qn ->
        DomainChoiceQuestionnaire(
            title = qn.title,
            questions = qn.questions.map { q ->
                DomainChoiceQuestion(
                    id = q.id,
                    prompt = q.question,
                    isMultiSelect = q.isMultiSelect,
                    options = q.options.map { opt ->
                        DomainChoiceOption(
                            id = opt.id,
                            label = opt.label.ifBlank { opt.text },
                            description = opt.description.takeIf { it.isNotBlank() }
                        )
                    }
                )
            }
        )
    }
    return DomainToolCall(
        id = id,
        name = name,
        toolType = inferredType,
        command = command.ifBlank { args },
        status = domainStatus,
        output = output,
        exitCode = exitCode,
        durationMs = durationMs.takeIf { it > 0L },
        stepIndex = stepIndex.takeIf { it > 0 },
        questionnaire = domainQuestionnaire
    )
}

@Composable
fun MarkdownContent(
    content: String,
    textColor: Color,
    modifier: Modifier = Modifier,
    mathColor: Color = Color(0xFFF59E0B),
    fontSize: TextUnit = 14.5.sp,
    fillMaxWidth: Boolean = true,
    toolCalls: List<ToolCall> = emptyList(),
    onApproveTool: ((ToolCall) -> Unit)? = null,
    onRejectTool: ((ToolCall) -> Unit)? = null,
    onSubmitQuestionnaire: ((ToolCall, List<ChoiceResponseItem>) -> Unit)? = null,
    onSkipQuestionnaire: ((ToolCall) -> Unit)? = null,
    onCopy: ((String) -> Unit)? = null
) {
    val domainTools = remember(toolCalls) { toolCalls.map { it.toDomainToolCall() } }
    val lookup = remember(toolCalls) { toolCalls.associateBy { it.id } }
    MarkdownContent(
        content = content,
        toolCalls = domainTools,
        modifier = if (fillMaxWidth) modifier.fillMaxWidth() else modifier,
        onApproveTool = onApproveTool?.let { cb -> { dt -> lookup[dt.id]?.let(cb) } },
        onRejectTool = onRejectTool?.let { cb -> { dt -> lookup[dt.id]?.let(cb) } },
        onSubmitChoices = onSubmitQuestionnaire?.let { cb ->
            { dt, responses, _ ->
                lookup[dt.id]?.let { orig ->
                    val mapped = responses.map { r ->
                        ChoiceResponseItem(
                            question = r.question,
                            selectedOptionIds = r.selectedOptionIds.orEmpty(),
                            writeInResponse = r.writeInResponse
                        )
                    }
                    cb(orig, mapped)
                }
            }
        },
        onSkipChoices = onSkipQuestionnaire?.let { cb ->
            { dt, _ -> lookup[dt.id]?.let(cb) }
        }
    )
}

@Composable
fun AgentToolCallCard(
    toolCall: ToolCall,
    modifier: Modifier = Modifier
) {
    AgentToolCallCard(
        toolCall = remember(toolCall) { toolCall.toDomainToolCall() },
        modifier = modifier
    )
}

@Composable
fun ChoiceQuestionnaireCard(
    toolCall: ToolCall,
    onSubmit: (toolCall: ToolCall, responses: List<ChoiceResponseItem>) -> Unit = { _, _ -> },
    onSkip: (toolCall: ToolCall) -> Unit = {},
    onTapPrompt: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val domainTc = remember(toolCall) { toolCall.toDomainToolCall() }
    ChoiceQuestionnaireCard(
        toolCall = domainTc,
        onSubmit = { responses, _ ->
            val mapped = responses.map { r ->
                ChoiceResponseItem(
                    question = r.question,
                    selectedOptionIds = r.selectedOptionIds.orEmpty(),
                    writeInResponse = r.writeInResponse
                )
            }
            onSubmit(toolCall, mapped)
        },
        onSkip = { _ -> onSkip(toolCall) },
        modifier = modifier
    )
}

@Composable
fun AskQuestionBottomPanel(
    toolCall: ToolCall,
    onSubmit: (toolCall: ToolCall, responses: List<ChoiceResponseItem>) -> Unit,
    onSkip: (toolCall: ToolCall) -> Unit,
    modifier: Modifier = Modifier
) {
    val questionnaire: ChoiceQuestionnaire = toolCall.questionnaire ?: return
    val questions = questionnaire.questions
    if (questions.isEmpty()) return

    var currentIndex by remember(toolCall.id) { mutableIntStateOf(0) }
    val safeIndex = currentIndex.coerceIn(0, questions.lastIndex)
    val currentQuestion = questions[safeIndex]

    val selectedOptions = remember(toolCall.id) { mutableStateMapOf<String, Set<String>>() }
    val customAnswers = remember(toolCall.id) { mutableStateMapOf<String, String>() }

    fun qKey(index: Int, q: QuestionnaireQuestion): String = "${index}_${q.question}"

    val currentKey = qKey(safeIndex, currentQuestion)
    val selectedForCurrent = selectedOptions[currentKey] ?: emptySet()
    val customForCurrent = customAnswers[currentKey] ?: ""
    val hasAnswerForCurrent = selectedForCurrent.isNotEmpty() || customForCurrent.isNotBlank()
    val isLastQuestion = safeIndex >= questions.lastIndex

    val anyAnswered = questions.indices.any { idx ->
        val k = qKey(idx, questions[idx])
        (selectedOptions[k]?.isNotEmpty() == true) || (!customAnswers[k].isNullOrBlank())
    }

    fun dispatchAllResponses() {
        val responseList = questions.mapIndexed { idx, q ->
            val k = qKey(idx, q)
            ChoiceResponseItem(
                question = q.question,
                selectedOptionIds = selectedOptions[k]?.toList() ?: emptyList(),
                writeInResponse = customAnswers[k]?.trim()?.takeIf { it.isNotBlank() }
            )
        }
        onSubmit(toolCall, responseList)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("ask_question_bottom_panel_${toolCall.id}"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.HelpOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = questionnaire.title.ifBlank { "Clarification" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (questions.size > 1) {
                        Text(
                            text = "Question ${safeIndex + 1} of ${questions.size}",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(onClick = { onSkip(toolCall) }) {
                    Icon(Icons.Default.Close, contentDescription = "Skip", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = currentQuestion.question,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                currentQuestion.options.forEach { opt ->
                    val optionId = opt.id.ifBlank { opt.text }
                    val isSelected = selectedForCurrent.contains(optionId)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                val next = if (currentQuestion.isMultiSelect) {
                                    if (isSelected) selectedForCurrent - optionId else selectedForCurrent + optionId
                                } else {
                                    if (isSelected) emptySet() else setOf(optionId)
                                }
                                selectedOptions[currentKey] = next
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = opt.label.ifBlank { opt.text },
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (opt.description.isNotBlank()) {
                                    Text(opt.description, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = customForCurrent,
                onValueChange = { customAnswers[currentKey] = it },
                placeholder = { Text("Custom answer (optional)", fontSize = 12.5.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onSkip(toolCall) }) {
                    Text(if (questions.size > 1) "Skip all" else "Skip")
                }
                Spacer(modifier = Modifier.weight(1f))
                if (safeIndex > 0) {
                    TextButton(onClick = { currentIndex-- }) { Text("Back") }
                }
                Button(
                    onClick = { if (isLastQuestion) dispatchAllResponses() else currentIndex++ },
                    enabled = !isLastQuestion || anyAnswered || hasAnswerForCurrent,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        when {
                            !isLastQuestion -> if (hasAnswerForCurrent) "Next" else "Skip"
                            else -> "Submit"
                        }
                    )
                }
            }
        }
    }
}

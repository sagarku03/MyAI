package com.jarvisai.assistant.ui.chat

import com.jarvisai.assistant.domain.model.ToolCall

data class PendingToolApproval(
    val toolCall: ToolCall,
    val messageId: String
)

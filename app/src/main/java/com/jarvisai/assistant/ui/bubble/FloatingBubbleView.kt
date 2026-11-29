package com.jarvisai.assistant.ui.bubble

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvisai.assistant.data.local.ChatMessageEntity
import com.jarvisai.assistant.ide.IdeScreen
import com.jarvisai.assistant.ui.screens.BrowserScreen
import com.jarvisai.assistant.ui.components.LocalTerminalContent
import com.jarvisai.assistant.viewmodel.JarvisViewModel
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect

/**
 * Compact floating multitasking overlay content: switch cleanly between quick Agentra Chat,
 * Sora Code IDE, Local Terminal, and Agent Browser inside [FloatingChatActivity].
 */
@Composable
internal fun FloatingBubbleContent(
    viewModel: JarvisViewModel,
    onOpenFull: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Chat", "IDE", "Terminal", "Browser")

    val messages by viewModel.currentMessages.collectAsStateWithLifecycle()
    val isLoading by viewModel.isChatLoading.collectAsStateWithLifecycle()
    val streamingPartial by viewModel.streamingPartialResponse.collectAsStateWithLifecycle()
    val settings by viewModel.userSettings.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf("") }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .padding(6.dp),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF0E121A),
        border = BorderStroke(1.dp, Color(0xFF283244)),
        shadowElevation = 10.dp
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF131924))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.SmartToy, contentDescription = null, tint = Color(0xFF60A5FA), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "Agentra Mini",
                    color = Color(0xFFF3F4F6),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onOpenFull, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.OpenInFull, contentDescription = "Open full app", tint = Color(0xFF9CA3AF), modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close", tint = Color(0xFF9CA3AF), modifier = Modifier.size(16.dp))
                }
            }

            TabRow(
                selectedTabIndex = tabIndex,
                containerColor = Color(0xFF131924),
                contentColor = Color(0xFF60A5FA)
            ) {
                tabs.forEachIndexed { idx, label ->
                    Tab(
                        selected = tabIndex == idx,
                        onClick = { tabIndex = idx },
                        text = { Text(label, fontSize = 11.5.sp, maxLines = 1) }
                    )
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (tabIndex) {
                    0 -> {
                        val listState = rememberLazyListState()
                        LaunchedEffect(messages.size, streamingPartial) {
                            if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
                        }
                        Column(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(messages, key = { it.id }) { msg ->
                                    MiniMessageCard(msg = msg, assistantName = settings.assistantName)
                                }
                                if (!streamingPartial.isNullOrBlank()) {
                                    item("streaming") {
                                        MiniMessageCard(
                                            msg = ChatMessageEntity(
                                                sessionId = 0L,
                                                role = "model",
                                                content = "$streamingPartial ▍"
                                            ),
                                            assistantName = settings.assistantName
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF131924))
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedTextField(
                                    value = prompt,
                                    onValueChange = { prompt = it },
                                    placeholder = { Text("Ask Agentra...", fontSize = 12.5.sp) },
                                    maxLines = 3,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    enabled = prompt.isNotBlank() && !isLoading,
                                    onClick = {
                                        val txt = prompt.trim()
                                        prompt = ""
                                        viewModel.sendChatMessage(txt)
                                    }
                                ) {
                                    if (isLoading) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                    } else {
                                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                    1 -> IdeScreen(isActive = true, onNavigateBack = { tabIndex = 0 })
                    2 -> LocalTerminalContent(onClose = { tabIndex = 0 }, applySystemBarInsets = false)
                    3 -> BrowserScreen(
                        isActive = true,
                        onBack = { tabIndex = 0 }
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniMessageCard(msg: ChatMessageEntity, assistantName: String) {
    val isUser = msg.role.equals("user", ignoreCase = true)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isUser) Color(0xFF1E293B) else Color(0xFF141821),
        border = BorderStroke(0.8.dp, if (isUser) Color(0xFF334155) else Color(0xFF232938)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (isUser) "You" else assistantName,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (isUser) Color(0xFF93C5FD) else Color(0xFF34D399)
            )
            Text(
                text = msg.content,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = Color(0xFFE5E7EB)
            )
        }
    }
}

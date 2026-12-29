package com.wbratley.llmchat.ui.conversations

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wbratley.llmchat.domain.ChatSession
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The conversation list: tap to open, long-press to delete, FAB for a new chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun conversationsScreen(
    viewModel: ConversationsViewModel = hiltViewModel(),
    onOpenConversation: (Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    var sessionToConfirm by remember { mutableStateOf<ChatSession?>(null) }

    if (sessionToConfirm != null) {
        val session = sessionToConfirm!!
        val name = session.title?.takeIf { it.isNotBlank() } ?: "New chat"
        AlertDialog(
            onDismissRequest = { sessionToConfirm = null },
            title = { Text("Delete conversation?") },
            text = { Text("$name and all of its messages will be deleted.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(session.id)
                        sessionToConfirm = null
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionToConfirm = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("LLMChat") },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Settings"
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { viewModel.createNewChat(onOpenConversation) }) {
                Icon(imageVector = Icons.Filled.Add, contentDescription = "New chat")
            }
        }
    ) { padding ->
        if (sessions.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                Text(
                    text = "No conversations yet.",
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
                items(sessions) { session ->
                    conversationRow(
                        session = session,
                        onClick = { onOpenConversation(session.id) },
                        onLongClick = { sessionToConfirm = session }
                    )
                }
            }
        }
    }
}

@Composable
private fun conversationRow(session: ChatSession, onClick: () -> Unit, onLongClick: () -> Unit) {
    val title = session.title?.takeIf { it.isNotBlank() } ?: "New chat"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = formatTimestamp(session.lastMessageAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatTimestamp(epochMillis: Long): String {
    val dateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault())
    return dateTime.format(TIMESTAMP_FORMAT)
}

private val TIMESTAMP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

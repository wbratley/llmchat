package com.wbratley.llmchat.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mikepenz.markdown.compose.Markdown
import com.mikepenz.markdown.model.DefaultMarkdownColors
import com.mikepenz.markdown.model.DefaultMarkdownTypography
import com.mikepenz.markdown.model.markdownAlertColors
import com.wbratley.llmchat.R
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.SearchEvent
import com.wbratley.llmchat.domain.ToolKind

/**
 * One conversation: message list, streaming assistant bubble with a
 * collapsible "Thinking…" section, and the composer with send/stop.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun chatScreen(viewModel: ChatViewModel = hiltViewModel(), onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val messages = visibleMessages(state)

    // null = closed; true = enabling; false = disabling (confirm both ways).
    var pendingSearchToggle by remember { mutableStateOf<Boolean?>(null) }

    val listState = rememberLazyListState()
    // Keep the last item in view as it grows: a plain (unanimated) jump per
    // token (the last item is the streaming bubble while generating). If the
    // last item is not visible the user has scrolled up, so leave the list
    // alone.
    LaunchedEffect(state.text, messages) {
        val last = listState.layoutInfo.totalItemsCount - 1
        if (last >= 0 && listState.layoutInfo.visibleItemsInfo.any { it.index == last }) {
            listState.scrollToItem(last)
        }
    }

    if (pendingSearchToggle != null) {
        AlertDialog(
            onDismissRequest = { pendingSearchToggle = null },
            title = { Text(if (pendingSearchToggle == true) "Enable web tools?" else "Disable web tools?") },
            text = {
                Text(
                    if (pendingSearchToggle == true) {
                        "The model may use web tools (general search and the " +
                            "spectrum news feeds) for this conversation. Every tool " +
                            "call is logged under its reply."
                    } else {
                        "The model will no longer be able to use web tools " +
                            "(search or news) in this conversation."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.setSearchEnabled(pendingSearchToggle == true)
                        pendingSearchToggle = null
                    }
                ) { Text("Confirm") }
            },
            dismissButton = {
                TextButton(onClick = { pendingSearchToggle = null }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.sessionTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { pendingSearchToggle = !state.searchEnabled },
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = if (state.searchEnabled) "Web search on" else "Web search off",
                            tint = if (state.searchEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            )
        }
    ) { padding ->
        // consumeWindowInsets(padding) before imePadding(): the Scaffold's
        // padding may already include the IME inset; this way the composer
        // clears the keyboard exactly once (edge-to-edge, Android 15+).
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.Bottom
            ) {
                items(messages) { message ->
                    messageRow(
                        message = message,
                        isTrailing = state.generating.not() && message == state.messages.lastOrNull(),
                        onRetry = viewModel::retryLast
                    )
                }
                if (state.generating &&
                    (
                        state.text.isNotEmpty() || state.thinking.isNotEmpty() || state.error != null ||
                            state.searching.isNotEmpty()
                        )
                ) {
                    item {
                        streamingBubble(
                            thinking = state.thinking,
                            text = state.text,
                            error = state.error,
                            searching = state.searching
                        )
                    }
                } else if (state.generating) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Start
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(20.dp)
                                    .padding(end = 8.dp)
                            )
                            Text(
                                text = "Thinking…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            composer(
                draft = state.draft,
                generating = state.generating,
                onDraftChange = viewModel::onDraftChange,
                onSend = viewModel::send,
                onStop = viewModel::stop
            )
        }
    }
}

/**
 * While generating, the trailing persisted assistant message is the reply
 * that is currently streaming (the repository persists it exactly once, at
 * stream end): hide it so only the live bubble renders.
 */
private fun visibleMessages(state: ChatState): List<ChatMessage> {
    val messages = state.messages
    return if (state.generating && messages.lastOrNull()?.role == MessageRole.ASSISTANT) {
        messages.dropLast(1)
    } else {
        messages
    }
}

/**
 * A persisted message bubble. A failed reply shows the reason that was
 * stored with it (not whatever the latest stream reported).
 */
@Composable
private fun messageRow(message: ChatMessage, isTrailing: Boolean, onRetry: () -> Unit) {
    val isUser = message.role == MessageRole.USER
    val backgroundColor = if (isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(
                    color = backgroundColor,
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(12.dp)
        ) {
            message.parts.forEach { part ->
                when (part) {
                    is ContentPart.Text -> markdownText(part.text, isUser)

                    // Images render in T7; show a placeholder until then.
                    is ContentPart.Image -> Text(text = "[image]")
                }
            }
            if (message.searchEvents.isNotEmpty()) {
                searchChips(message.searchEvents)
            }
            if (!message.reasoning.isNullOrBlank()) {
                thinkingExpander(text = message.reasoning.orEmpty())
            }
            if (message.status == MessageStatus.FAILED) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = message.error ?: "Failed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (isTrailing) {
                        TextButton(onClick = onRetry, modifier = Modifier.padding(start = 8.dp)) {
                            Text("Retry")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun streamingBubble(thinking: String, text: String, error: String?, searching: List<InFlightTool>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(12.dp)
        ) {
            if (thinking.isNotEmpty()) {
                thinkingExpander(text = thinking, defaultExpanded = true)
            }
            if (searching.isNotEmpty()) {
                searchingRow(searching)
            }
            if (text.isNotEmpty()) {
                markdownText(text, isUser = false)
            }
            if (error != null) {
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun searchChips(events: List<SearchEvent>) {
    if (events.isEmpty()) return
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        events.forEach { event ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (event.kind == ToolKind.NEWS) {
                    Icon(
                        painter = painterResource(R.drawable.ic_news),
                        contentDescription = null,
                        modifier = Modifier.size(12.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp)
                    )
                }
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = chipText(event),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun chipText(event: SearchEvent): String = if (event.kind == ToolKind.NEWS) {
    if (event.query.isBlank()) "Top stories (spectrum news)" else "News: ${event.query}"
} else {
    event.query
}

@Composable
private fun searchingRow(queries: List<InFlightTool>) {
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(12.dp),
            strokeWidth = 1.5.dp
        )
        Text(
            text = inFlightText(queries.last()),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun inFlightText(tool: InFlightTool): String = when (tool.kind) {
    ToolKind.NEWS -> if (tool.query.isBlank()) {
        "Fetching today's top stories…"
    } else {
        "Fetching news for ${tool.query}…"
    }

    ToolKind.SEARCH -> "Searching: ${tool.query}…"
}

/**
 * Message text rendered as markdown (GFM: headings, bold, lists, code,
 * tables, links).
 *
 * Links are clickable: the renderer's default annotator opens them via
 * the platform UriHandler, which fires a browser ACTION_VIEW intent on
 * Android. Colours derive from the bubble's background so the same
 * renderer works in user (primaryContainer) and assistant (surfaceVariant)
 * bubbles.
 */
@Composable
private fun markdownText(text: String, isUser: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val onBackground = if (isUser) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    val t = MaterialTheme.typography
    val mono = t.bodyMedium.copy(fontFamily = FontFamily.Monospace)
    Markdown(
        content = text,
        colors = DefaultMarkdownColors(
            text = onBackground,
            codeBackground = onBackground.copy(alpha = 0.10f),
            inlineCodeBackground = onBackground.copy(alpha = 0.08f),
            highlightText = onBackground,
            highlightBackground = onBackground.copy(alpha = 0.10f),
            dividerColor = onBackground.copy(alpha = 0.20f),
            tableBackground = onBackground.copy(alpha = 0.05f),
            alert = markdownAlertColors()
        ),
        typography = DefaultMarkdownTypography(
            h1 = t.titleLarge,
            h2 = t.titleMedium,
            h3 = t.titleSmall,
            h4 = t.titleSmall,
            h5 = t.bodyLarge.copy(fontWeight = FontWeight.Bold),
            h6 = t.bodyMedium.copy(fontWeight = FontWeight.Bold),
            text = t.bodyLarge,
            code = mono,
            inlineCode = mono,
            quote = t.bodyLarge,
            paragraph = t.bodyLarge,
            ordered = t.bodyLarge,
            bullet = t.bodyLarge,
            list = t.bodyLarge,
            textLink = TextLinkStyles(style = SpanStyle(color = scheme.primary)),
            table = t.bodyMedium
        ),
        modifier = Modifier.fillMaxWidth(),
        retainState = true
    )
}

/** Collapsible model-reasoning section ("Thinking…"). */
@Composable
private fun thinkingExpander(text: String, defaultExpanded: Boolean = false) {
    var expanded by remember { mutableStateOf(defaultExpanded) }
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = "Toggle thinking"
                )
            }
            Text(
                text = "Thinking…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (expanded) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun composer(
    draft: String,
    generating: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraftChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Message") },
            maxLines = 10,
            shape = RoundedCornerShape(16.dp)
            // No ImeAction/keyboardActions: Enter inserts a newline so
            // multi-line messages can be typed; the send button sends.
        )
        Spacer(modifier = Modifier.width(8.dp))
        if (generating) {
            Button(onClick = onStop) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Stop")
            }
        } else {
            IconButton(
                onClick = onSend,
                enabled = draft.trim().isNotBlank()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Send"
                )
            }
        }
    }
}

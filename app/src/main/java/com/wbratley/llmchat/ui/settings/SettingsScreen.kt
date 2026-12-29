package com.wbratley.llmchat.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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

/**
 * Inline validation under the domain fields: entries that have no host
 * (e.g. `http://:8080`) are dropped on save, so say so while editing.
 */
@Composable
private fun domainIssuesText(issues: List<String>) {
    if (issues.isEmpty()) return
    Text(
        text = "Not domain names: ${issues.joinToString(", ")}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
    )
}

@Composable
private fun endpointIssueText(issue: String?) {
    if (issue == null) return
    Text(
        text = issue,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun settingsScreen(viewModel: SettingsViewModel = hiltViewModel(), onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showDiscardDialog by remember { mutableStateOf(false) }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard unsaved changes?") },
            text = { Text("Your edits have not been saved.") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardDialog = false
                    onBack()
                }) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) { Text("Keep editing") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = { if (state.dirty) showDiscardDialog = true else onBack() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            OutlinedTextField(
                value = state.url,
                onValueChange = viewModel::onUrlChange,
                label = { Text("Server URL") },
                placeholder = { Text("http://192.168.8.184:8080") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.model,
                onValueChange = viewModel::onModelChange,
                label = { Text("Model") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.apiKey,
                onValueChange = viewModel::onApiKeyChange,
                label = { Text("API key (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Native tool calls (OpenAI function calling)")
                    Text(
                        text = "On (default): the app declares its web tools to the server and the model " +
                            "calls them natively — the server parses the call. Falls back to the " +
                            "text protocol automatically if a server rejects tools. Off: text " +
                            "protocol (fenced blocks) only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.nativeToolCalls,
                    onCheckedChange = viewModel::onNativeToolCallsChange
                )
            }

            Text(
                text = "Web search & news",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
            )
            Text(
                text = "Leave a URL empty to disable that tool everywhere. " +
                    "Per-conversation, enable them from the chat screen's search icon; " +
                    "every tool call is logged under its reply.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            OutlinedTextField(
                value = state.searchUrl,
                onValueChange = viewModel::onSearchUrlChange,
                label = { Text("SearXNG URL (empty = search off)") },
                placeholder = { Text("http://192.168.8.184:8888") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            endpointIssueText(state.searchUrlIssue)
            OutlinedTextField(
                value = state.newsUrl,
                onValueChange = viewModel::onNewsUrlChange,
                label = { Text("News URL (empty = news off)") },
                placeholder = { Text("http://192.168.8.184:8899") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            endpointIssueText(state.newsUrlIssue)
            OutlinedTextField(
                value = state.searchMaxResults,
                onValueChange = viewModel::onSearchMaxResultsChange,
                label = { Text("Max results per search") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.searchAllowDomains,
                onValueChange = viewModel::onSearchAllowDomainsChange,
                label = { Text("Allowed domains (comma-separated, empty = all)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            domainIssuesText(state.allowDomainIssues)
            OutlinedTextField(
                value = state.searchBlockDomains,
                onValueChange = viewModel::onSearchBlockDomainsChange,
                label = { Text("Blocked domains (comma-separated)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            domainIssuesText(state.blockDomainIssues)

            Button(
                onClick = viewModel::testConnection,
                enabled = state.test !is TestState.Testing,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
            ) { Text("Test connection") }

            Button(
                onClick = viewModel::save,
                enabled = state.normalizedUrl != null && state.model.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            ) { Text("Save") }

            when (val test = state.test) {
                TestState.Idle -> Unit

                TestState.Testing -> Text(
                    text = "Testing…",
                    modifier = Modifier.padding(top = 16.dp),
                    style = MaterialTheme.typography.bodyMedium
                )

                is TestState.Success -> {
                    Text(
                        text = "Connected. Models:",
                        modifier = Modifier.padding(top = 16.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    test.models.forEach { model ->
                        Text(
                            text = "• $model",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                is TestState.Failure -> Text(
                    text = test.message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 16.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

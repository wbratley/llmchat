package com.wbratley.llmchat.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.SearchPolicy
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.SettingsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Test-connection result shown under the fields. */
sealed interface TestState {
    data object Idle : TestState
    data object Testing : TestState
    data class Success(val models: List<String>) : TestState
    data class Failure(val message: String) : TestState
}

data class SettingsState(
    val url: String = "",
    val model: String = "",
    val apiKey: String = "",
    /** The server parses native tool calls; off = the app sends tool_choice=none. */
    val serverToolCalls: Boolean = false,
    /** Normalized URL; null while the field is unusable. */
    val normalizedUrl: String? = null,
    val test: TestState = TestState.Idle,
    val searchUrl: String = "",
    val newsUrl: String = "",
    val searchMaxResults: String = "5",
    val searchAllowDomains: String = "",
    val searchBlockDomains: String = "",
    /** Inline validation of the SearXNG URL; null when acceptable. */
    val searchUrlIssue: String? = null,
    /** Inline validation of the news URL; null when acceptable. */
    val newsUrlIssue: String? = null,
    /** Entries in the allow field that have no host (inline validation). */
    val allowDomainIssues: List<String> = emptyList(),
    /** Entries in the block field that have no host (inline validation). */
    val blockDomainIssues: List<String> = emptyList(),
    /** True while any field differs from the last loaded/saved value. */
    val dirty: Boolean = false
)

@HiltViewModel
class SettingsViewModel @Inject constructor(private val settingsStore: SettingsStore, private val chatApi: ChatApi) :
    ViewModel() {

    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val loaded = runCatching { settingsStore.load() to settingsStore.loadSearch() }
            if (loaded.isFailure) {
                // Keep the screen usable (defaults + Save) and say what happened.
                _state.update {
                    it.copy(
                        test = TestState.Failure("Could not read saved settings: ${loaded.exceptionOrNull()?.message}")
                    )
                }
                return@launch
            }
            val (saved, savedSearch) = loaded.getOrThrow()
            _state.update {
                it.copy(
                    url = saved.serverUrl,
                    model = saved.model,
                    apiKey = saved.apiKey.orEmpty(),
                    serverToolCalls = saved.serverToolCalls,
                    normalizedUrl = ServerSettings.normalizeUrl(saved.serverUrl),
                    searchUrl = savedSearch.endpoint,
                    newsUrl = savedSearch.newsEndpoint,
                    searchMaxResults = savedSearch.maxResults.toString(),
                    searchAllowDomains = savedSearch.allowedDomains.joinToString(", "),
                    searchBlockDomains = savedSearch.blockedDomains.joinToString(", "),
                    searchUrlIssue = SearchSettings.endpointIssue(savedSearch.endpoint),
                    newsUrlIssue = SearchSettings.endpointIssue(savedSearch.newsEndpoint),
                    // Legacy values saved before normalisation may still
                    // carry schemes/paths; flag them until re-saved.
                    allowDomainIssues = domainIssues(savedSearch.allowedDomains),
                    blockDomainIssues = domainIssues(savedSearch.blockedDomains)
                )
            }
            baseline = Baseline.from(_state.value)
        }
    }

    fun onUrlChange(url: String) {
        _state.update {
            applyDirty(it.copy(url = url, normalizedUrl = ServerSettings.normalizeUrl(url)))
        }
    }

    fun onModelChange(model: String) {
        _state.update { applyDirty(it.copy(model = model)) }
    }

    fun onApiKeyChange(apiKey: String) {
        _state.update { applyDirty(it.copy(apiKey = apiKey)) }
    }

    fun onServerToolCallsChange(serverToolCalls: Boolean) {
        _state.update { applyDirty(it.copy(serverToolCalls = serverToolCalls)) }
    }

    fun onSearchUrlChange(searchUrl: String) {
        _state.update {
            applyDirty(it.copy(searchUrl = searchUrl, searchUrlIssue = SearchSettings.endpointIssue(searchUrl)))
        }
    }

    fun onNewsUrlChange(newsUrl: String) {
        _state.update { applyDirty(it.copy(newsUrl = newsUrl, newsUrlIssue = SearchSettings.endpointIssue(newsUrl))) }
    }

    fun onSearchMaxResultsChange(searchMaxResults: String) {
        _state.update { applyDirty(it.copy(searchMaxResults = searchMaxResults)) }
    }

    fun onSearchAllowDomainsChange(searchAllowDomains: String) {
        _state.update {
            applyDirty(
                it.copy(
                    searchAllowDomains = searchAllowDomains,
                    allowDomainIssues = domainIssues(splitDomains(searchAllowDomains))
                )
            )
        }
    }

    fun onSearchBlockDomainsChange(searchBlockDomains: String) {
        _state.update {
            applyDirty(
                it.copy(
                    searchBlockDomains = searchBlockDomains,
                    blockDomainIssues = domainIssues(splitDomains(searchBlockDomains))
                )
            )
        }
    }

    /** The loaded values, used to detect unsaved edits. */
    private data class Baseline(
        val url: String,
        val model: String,
        val apiKey: String,
        val serverToolCalls: Boolean,
        val searchUrl: String,
        val newsUrl: String,
        val searchMaxResults: String,
        val searchAllowDomains: String,
        val searchBlockDomains: String
    ) {
        companion object {
            fun from(s: SettingsState): Baseline = Baseline(
                s.url,
                s.model,
                s.apiKey,
                s.serverToolCalls,
                s.searchUrl,
                s.newsUrl,
                s.searchMaxResults,
                s.searchAllowDomains,
                s.searchBlockDomains
            )
        }
    }

    private var baseline: Baseline = Baseline("", "", "", false, "", "", "", "", "")

    /** Recomputes [SettingsState.dirty] against the last loaded/saved values. */
    private fun applyDirty(s: SettingsState): SettingsState = s.copy(
        dirty = s.url != baseline.url ||
            s.model != baseline.model ||
            s.apiKey != baseline.apiKey ||
            s.serverToolCalls != baseline.serverToolCalls ||
            s.searchUrl != baseline.searchUrl ||
            s.newsUrl != baseline.newsUrl ||
            s.searchMaxResults != baseline.searchMaxResults ||
            s.searchAllowDomains != baseline.searchAllowDomains ||
            s.searchBlockDomains != baseline.searchBlockDomains
    )

    fun testConnection() {
        val s = _state.value
        val url = ServerSettings.normalizeUrl(s.url)
        if (url == null || s.model.isBlank()) {
            _state.update { it.copy(test = TestState.Failure("Enter a server URL and model first")) }
            return
        }
        _state.update { it.copy(test = TestState.Testing) }
        viewModelScope.launch {
            val settings = ServerSettings(url, s.model.trim(), s.apiKey.takeIf { it.isNotBlank() }, s.serverToolCalls)
            val result = runCatching { chatApi.fetchModels(settings) }
            _state.update {
                it.copy(
                    test = result.fold(
                        onSuccess = { TestState.Success(it) },
                        onFailure = { TestState.Failure(it.message ?: "Connection failed") }
                    )
                )
            }
        }
    }

    fun save() {
        val s = _state.value
        val url = ServerSettings.normalizeUrl(s.url) ?: return
        // Never persist an unusable tool endpoint silently.
        if (s.searchUrlIssue != null || s.newsUrlIssue != null) return
        viewModelScope.launch {
            runCatching {
                settingsStore.save(
                    ServerSettings(url, s.model.trim(), s.apiKey.takeIf { it.isNotBlank() }, s.serverToolCalls)
                )
            }.onFailure { e ->
                _state.update { it.copy(test = TestState.Failure("Could not save settings: ${e.message}")) }
                return@launch
            }
            settingsStore.saveSearch(
                SearchSettings(
                    endpoint = s.searchUrl.trim(),
                    maxResults = s.searchMaxResults.trim().toIntOrNull()?.coerceIn(1, 20) ?: 5,
                    // Entries that normalise to a bare host; hostless
                    // entries are dropped (flagged inline while editing).
                    allowedDomains = splitDomains(s.searchAllowDomains).mapNotNull { SearchPolicy.normalizeDomain(it) },
                    blockedDomains = splitDomains(s.searchBlockDomains).mapNotNull { SearchPolicy.normalizeDomain(it) },
                    newsEndpoint = s.newsUrl.trim()
                )
            )
            baseline = Baseline.from(s)
            if (_state.value == s) {
                _state.update { it.copy(dirty = false) }
            }
        }
    }

    private fun splitDomains(raw: String): List<String> = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** Entries without a bare host (e.g. `http://:8080`) cannot be normalised. */
    private fun domainIssues(entries: List<String>): List<String> =
        entries.filter { SearchPolicy.normalizeDomain(it) == null }

    companion object {
        fun create(settingsStore: SettingsStore, chatApi: ChatApi): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SettingsViewModel(settingsStore, chatApi) as T
            }
    }
}

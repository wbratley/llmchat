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
    /** Normalized URL is empty while the field is unusable. */
    val normalizedUrl: String? = null,
    val test: TestState = TestState.Idle,
    val searchUrl: String = "",
    val newsUrl: String = "",
    val searchMaxResults: String = "5",
    val searchAllowDomains: String = "",
    val searchBlockDomains: String = "",
    /** Entries in the allow field that have no host (inline validation). */
    val allowDomainIssues: List<String> = emptyList(),
    /** Entries in the block field that have no host (inline validation). */
    val blockDomainIssues: List<String> = emptyList()
)

@HiltViewModel
class SettingsViewModel @Inject constructor(private val settingsStore: SettingsStore, private val chatApi: ChatApi) :
    ViewModel() {

    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    init {
        val saved = settingsStore.load()
        val savedSearch = settingsStore.loadSearch()
        _state.update {
            it.copy(
                url = saved.serverUrl,
                model = saved.model,
                apiKey = saved.apiKey.orEmpty(),
                normalizedUrl = ServerSettings.normalizeUrl(saved.serverUrl),
                searchUrl = savedSearch.endpoint,
                newsUrl = savedSearch.newsEndpoint,
                searchMaxResults = savedSearch.maxResults.toString(),
                searchAllowDomains = savedSearch.allowedDomains.joinToString(", "),
                searchBlockDomains = savedSearch.blockedDomains.joinToString(", "),
                // Legacy values saved before normalisation may still carry
                // schemes/paths; flag them until re-saved.
                allowDomainIssues = domainIssues(savedSearch.allowedDomains),
                blockDomainIssues = domainIssues(savedSearch.blockedDomains)
            )
        }
    }

    fun onUrlChange(url: String) {
        _state.update {
            it.copy(url = url, normalizedUrl = ServerSettings.normalizeUrl(url))
        }
    }

    fun onModelChange(model: String) {
        _state.update { it.copy(model = model) }
    }

    fun onApiKeyChange(apiKey: String) {
        _state.update { it.copy(apiKey = apiKey) }
    }

    fun onSearchUrlChange(searchUrl: String) {
        _state.update { it.copy(searchUrl = searchUrl) }
    }

    fun onNewsUrlChange(newsUrl: String) {
        _state.update { it.copy(newsUrl = newsUrl) }
    }

    fun onSearchMaxResultsChange(searchMaxResults: String) {
        _state.update { it.copy(searchMaxResults = searchMaxResults) }
    }

    fun onSearchAllowDomainsChange(searchAllowDomains: String) {
        _state.update {
            it.copy(
                searchAllowDomains = searchAllowDomains,
                allowDomainIssues = domainIssues(splitDomains(searchAllowDomains))
            )
        }
    }

    fun onSearchBlockDomainsChange(searchBlockDomains: String) {
        _state.update {
            it.copy(
                searchBlockDomains = searchBlockDomains,
                blockDomainIssues = domainIssues(splitDomains(searchBlockDomains))
            )
        }
    }

    fun testConnection() {
        val s = _state.value
        val url = ServerSettings.normalizeUrl(s.url)
        if (url == null || s.model.isBlank()) {
            _state.update { it.copy(test = TestState.Failure("Enter a server URL and model first")) }
            return
        }
        _state.update { it.copy(test = TestState.Testing) }
        viewModelScope.launch {
            val settings = ServerSettings(url, s.model.trim(), s.apiKey.takeIf { it.isNotBlank() })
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
        settingsStore.save(ServerSettings(url, s.model.trim(), s.apiKey.takeIf { it.isNotBlank() }))
        settingsStore.saveSearch(
            SearchSettings(
                endpoint = s.searchUrl.trim(),
                maxResults = s.searchMaxResults.trim().toIntOrNull()?.coerceIn(1, 20) ?: 5,
                // Entries that normalise to a bare host; hostless entries
                // are dropped (flagged inline while editing).
                allowedDomains = splitDomains(s.searchAllowDomains).mapNotNull { SearchPolicy.normalizeDomain(it) },
                blockedDomains = splitDomains(s.searchBlockDomains).mapNotNull { SearchPolicy.normalizeDomain(it) },
                newsEndpoint = s.newsUrl.trim()
            )
        )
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

package com.wbratley.llmchat.ui.settings

import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.SettingsStore
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SettingsViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeStore(var stored: ServerSettings? = null, var storedSearch: SearchSettings? = null) :
        SettingsStore {
        override suspend fun load(): ServerSettings = stored
            ?: ServerSettings("http://default", "default-model", null)

        override suspend fun save(settings: ServerSettings) {
            stored = settings
        }

        override suspend fun loadSearch(): SearchSettings = storedSearch
            ?: SearchSettings("http://search", 5, emptyList(), emptyList())

        override suspend fun saveSearch(search: SearchSettings) {
            storedSearch = search
        }
    }

    private class FakeApi : ChatApi {
        var result: Result<List<String>> = Result.success(listOf("m1"))

        override fun stream(settings: ServerSettings, request: ChatRequest): Flow<ChatEvent> = flow { }

        override suspend fun fetchModels(settings: ServerSettings): List<String> = if (result.isFailure) {
            throw result.exceptionOrNull() ?: IOException("boom")
        } else {
            result.getOrThrow()
        }
    }

    @Test
    fun seedsStateFromStore() {
        val store = FakeStore(ServerSettings("http://s:8080", "the-model", "k"))
        val vm = SettingsViewModel(store, FakeApi())

        assertEquals("http://s:8080", vm.state.value.url)
        assertEquals("the-model", vm.state.value.model)
        assertEquals("k", vm.state.value.apiKey)
    }

    @Test
    fun trackChangesUpdateNormalizedUrl() {
        val vm = SettingsViewModel(FakeStore(), FakeApi())
        vm.onUrlChange("192.168.8.184:8080")
        assertEquals("http://192.168.8.184:8080", vm.state.value.normalizedUrl)
        vm.onUrlChange("")
        assertNull(vm.state.value.normalizedUrl)
        vm.onModelChange("m")
        vm.onApiKeyChange("k")
        assertEquals("m", vm.state.value.model)
        assertEquals("k", vm.state.value.apiKey)
    }

    @Test
    fun testConnectionSuccessListsModels() = runTest {
        val api = FakeApi().apply { result = Result.success(listOf("a", "b")) }
        val vm = SettingsViewModel(FakeStore(), api)
        vm.onUrlChange("http://s")
        vm.onModelChange("m")
        vm.testConnection()

        val test = vm.state.value.test
        assertTrue(test is TestState.Success)
        assertEquals(listOf("a", "b"), (test as TestState.Success).models)
    }

    @Test
    fun testConnectionFailureShowsMessage() = runTest {
        val api = FakeApi().apply { result = Result.failure(IOException("nope")) }
        val vm = SettingsViewModel(FakeStore(), api)
        vm.onUrlChange("http://s")
        vm.onModelChange("m")
        vm.testConnection()

        val test = vm.state.value.test
        assertTrue(test is TestState.Failure)
        assertEquals("nope", (test as TestState.Failure).message)
    }

    @Test
    fun testConnectionWithoutUrlFailsFast() {
        val vm = SettingsViewModel(FakeStore(), FakeApi())
        vm.onUrlChange("")
        vm.testConnection()

        val test = vm.state.value.test
        assertTrue(test is TestState.Failure)
    }

    @Test
    fun saveNormalizesAndStores() {
        val store = FakeStore()
        val vm = SettingsViewModel(store, FakeApi())
        vm.onUrlChange("  192.168.8.184:8080 ")
        vm.onModelChange("  the-model ")
        vm.onApiKeyChange("  ")
        vm.save()

        val stored = (store as FakeStore).stored!!
        assertEquals("http://192.168.8.184:8080", stored.serverUrl)
        assertEquals("the-model", stored.model)
        assertNull(stored.apiKey)
    }

    @Test
    fun saveIsNoopForUnusableUrl() {
        val store = FakeStore()
        val vm = SettingsViewModel(store, FakeApi())
        vm.onUrlChange("")
        vm.save()

        assertNull((store as FakeStore).stored)
    }

    @Test
    fun saveStoresSearchSettings() {
        val store = FakeStore()
        val vm = SettingsViewModel(store, FakeApi())
        vm.onUrlChange("http://llama:8080")
        vm.onSearchUrlChange("http://searxng:8888")
        vm.onSearchMaxResultsChange("7")
        vm.onSearchAllowDomainsChange("example.com, wikipedia.org")
        vm.onSearchBlockDomainsChange("bad.example")
        vm.save()

        val search = (store as FakeStore).storedSearch!!
        assertEquals("http://searxng:8888", search.endpoint)
        assertEquals(7, search.maxResults)
        assertEquals(listOf("example.com", "wikipedia.org"), search.allowedDomains)
        assertEquals(listOf("bad.example"), search.blockedDomains)
    }

    @Test
    fun saveNormalisesDomainLists() {
        val store = FakeStore()
        val vm = SettingsViewModel(store, FakeApi())
        vm.onUrlChange("http://llama:8080")
        vm.onSearchAllowDomainsChange("BBC.CO.UK, https://x.example:8080/news, ")
        vm.onSearchBlockDomainsChange("bad.example")
        vm.save()

        val search = (store as FakeStore).storedSearch!!
        assertEquals(listOf("bbc.co.uk", "x.example"), search.allowedDomains)
        assertEquals(listOf("bad.example"), search.blockedDomains)
    }

    @Test
    fun freshlyLoadedSettingsAreNotDirty() {
        val vm = SettingsViewModel(FakeStore(), FakeApi())

        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun editsAreDirtyUntilSaved() {
        val vm = SettingsViewModel(FakeStore(), FakeApi())
        assertFalse(vm.state.value.dirty)

        vm.onModelChange("changed")
        assertTrue(vm.state.value.dirty)

        vm.save()
        assertFalse(vm.state.value.dirty)

        vm.onApiKeyChange("k")
        assertTrue(vm.state.value.dirty)

        // Editing back to the loaded value clears the flag again.
        vm.onApiKeyChange("")
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun invalidSearchUrlIsFlaggedAndBlocksSave() {
        val store = FakeStore()
        val vm = SettingsViewModel(store, FakeApi())

        vm.onSearchUrlChange("not a url")
        assertNotNull(vm.state.value.searchUrlIssue)

        vm.save()
        assertNull(store.stored)
        assertNull(store.storedSearch)
    }

    @Test
    fun hostlessSearchUrlIsRejected() {
        val vm = SettingsViewModel(FakeStore(), FakeApi())

        vm.onSearchUrlChange("http://:8888")
        assertNotNull(vm.state.value.searchUrlIssue)

        vm.onNewsUrlChange("http://:8899")
        assertNotNull(vm.state.value.newsUrlIssue)
    }

    @Test
    fun blankAndValidToolUrlsPassValidation() {
        val store = FakeStore()
        val vm = SettingsViewModel(store, FakeApi())

        vm.onSearchUrlChange("")
        vm.onNewsUrlChange("https://news.example:8899")
        assertNull(vm.state.value.searchUrlIssue)
        assertNull(vm.state.value.newsUrlIssue)

        vm.save()
        val search = store.storedSearch!!
        assertEquals("", search.endpoint)
        assertEquals("https://news.example:8899", search.newsEndpoint)
    }

    @Test
    fun domainIssuesAreFlaggedInline() {
        val vm = SettingsViewModel(FakeStore(), FakeApi())
        vm.onSearchAllowDomainsChange("ok.example, http://:8080, ")
        assertEquals(listOf("http://:8080"), vm.state.value.allowDomainIssues)

        vm.onSearchAllowDomainsChange("ok.example, other.org")
        assertTrue(vm.state.value.allowDomainIssues.isEmpty())

        vm.onSearchBlockDomainsChange("/path, BBC.co.uk")
        assertEquals(listOf("/path"), vm.state.value.blockDomainIssues)
        assertTrue(vm.state.value.allowDomainIssues.isEmpty())
    }
}

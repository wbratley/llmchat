package com.wbratley.llmchat.ui.conversations

import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.FakeChatRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConversationsViewModelTest {

    private val repository = FakeChatRepository()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(): ConversationsViewModel = ConversationsViewModel(repository)

    @Test
    fun sessionsExposed() = runTest {
        repository.sessionsFlow.value = listOf(
            ChatSession(1L, "a", 1L, 2L),
            ChatSession(2L, "b", 1L, 3L)
        )

        val vm = viewModel()

        assertEquals(
            listOf(ChatSession(1L, "a", 1L, 2L), ChatSession(2L, "b", 1L, 3L)),
            vm.sessions.value
        )
    }

    @Test
    fun createNewChat_reportsId() = runTest {
        val vm = viewModel()
        var created: Long? = null

        vm.createNewChat { created = it }

        assertEquals(1L, created)
    }

    @Test
    fun delete_delegatesToRepository() = runTest {
        val vm = viewModel()

        vm.delete(3L)

        assertEquals(listOf(3L), repository.deletedSessionIds)
    }
}

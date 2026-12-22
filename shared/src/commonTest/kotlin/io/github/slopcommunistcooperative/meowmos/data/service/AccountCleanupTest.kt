package io.github.slopcommunistcooperative.meowmos.data.service

import androidx.datastore.core.DataStore
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.model.UserData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AccountCleanupTest {
    private val settings = object : DataStore<Settings> {
        override val data = MutableStateFlow(Settings(
            usersList = listOf(UserData(accountKey = "a"), UserData(accountKey = "b")),
            currentUser = "a",
        ))
        override suspend fun updateData(transform: suspend (Settings) -> Settings): Settings =
            transform(data.value).also { data.value = it }
    }

    @Test fun failedStepDoesNotSkipOthersAndCanRetryAfterRestart() = runTest {
        val calls = mutableListOf<String>()
        var locked = true
        fun cleanup() = AccountCleanup(settings,
            deleteToken = { calls.add("token-$it"); check(!locked) },
            deleteFiles = { calls.add("files-$it") },
            deleteRows = { calls.add("rows-$it") },
        )
        val first = cleanup()
        first.markRemoved("a")
        assertFalse(first.finish("a"))
        assertEquals(listOf("token-a", "files-a", "rows-a"), calls)
        assertEquals("b", settings.data.value.currentUser)
        assertEquals(listOf("b"), settings.data.value.usersList.map { it.accountKey })
        assertEquals(setOf("a"), settings.data.value.pendingAccountRemovals)

        settings.data.value = Json.decodeFromString<Settings>(Json.encodeToString(settings.data.value))
        locked = false
        val restart = cleanup()
        assertTrue(restart.retryAll())
        assertTrue(settings.data.value.pendingAccountRemovals.isEmpty())
        assertTrue(restart.finish("a"))
        assertTrue(restart.finish("b"))
        assertEquals(6, calls.size)
    }

    @Test fun cleanupMustFinishBeforeReusingKey() = runTest {
        var diskError = true
        val cleanup = AccountCleanup(settings, {}, { check(!diskError) }, {})
        cleanup.markRemoved("b")
        assertFalse(cleanup.finish("b"))
        assertEquals("a", settings.data.value.currentUser)
        diskError = false
        assertTrue(cleanup.finish("b"))
        assertTrue(settings.data.value.pendingAccountRemovals.isEmpty())
    }
}

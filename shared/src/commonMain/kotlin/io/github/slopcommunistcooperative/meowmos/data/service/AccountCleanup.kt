package io.github.slopcommunistcooperative.meowmos.data.service

import androidx.datastore.core.DataStore
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Called under AccountService's mutex. A removed key cannot be reused until cleanup succeeds. */
internal class AccountCleanup(
    private val settings: DataStore<Settings>,
    private val deleteToken: (String) -> Unit,
    private val deleteFiles: (String) -> Unit,
    private val deleteRows: suspend (String) -> Unit,
) {
    suspend fun markRemoved(key: String) {
        settings.updateData { current ->
            require(current.usersList.any { it.accountKey == key })
            val remaining = current.usersList.filterNot { it.accountKey == key }
            current.copy(
                usersList = remaining,
                currentUser = if (current.currentUser == key) remaining.firstOrNull()?.accountKey.orEmpty() else current.currentUser,
                pendingAccountRemovals = current.pendingAccountRemovals + key,
            )
        }
    }

    suspend fun retryAll(): Boolean {
        var complete = true
        for (key in settings.data.first().pendingAccountRemovals) {
            if (!finish(key)) complete = false
        }
        return complete
    }

    suspend fun finish(key: String): Boolean {
        val current = settings.data.first()
        if (key !in current.pendingAccountRemovals) return true
        check(current.usersList.none { it.accountKey == key })
        // These stores are independent. Failure in one must not skip the others.
        val token = attempt { deleteToken(key) }
        val files = attempt { deleteFiles(key) }
        val rows = attempt { deleteRows(key) }
        return token && files && rows && attempt {
            settings.updateData { it.copy(pendingAccountRemovals = it.pendingAccountRemovals - key) }
        }
    }

    private inline fun attempt(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}

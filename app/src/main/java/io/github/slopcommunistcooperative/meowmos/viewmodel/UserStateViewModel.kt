package io.github.slopcommunistcooperative.meowmos.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.mapSuccess
import io.github.slopcommunistcooperative.meowmos.data.model.suspendOnSuccess
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV0User
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1User
import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.LocalAccount
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.User
import io.github.slopcommunistcooperative.meowmos.data.model.UserData
import io.github.slopcommunistcooperative.meowmos.data.platform.WidgetRefresher
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import io.github.slopcommunistcooperative.meowmos.ext.suspendOnNotLogin
import kotlin.time.Clock
import javax.inject.Inject

@HiltViewModel
class UserStateViewModel @Inject constructor(
    private val accountService: AccountService,
    private val widgetRefresher: WidgetRefresher,
) : ViewModel() {

    private val _currentUser = MutableStateFlow<User?>(null)
    val currentUser: StateFlow<User?> = _currentUser.asStateFlow()

    private val _host = MutableStateFlow("")
    val host: StateFlow<String> = _host.asStateFlow()
    val accounts = accountService.accounts.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val currentAccount = accountService.currentAccount.stateIn(viewModelScope, SharingStarted.Lazily, null)
    private val _cleanupPending = MutableStateFlow(false)
    val cleanupPending = _cleanupPending.asStateFlow()

    init {
        retryCleanup()
        viewModelScope.launch {
            // Widgets would otherwise keep showing the previous account until their next update.
            accountService.currentAccount.map { it?.accountKey() }.distinctUntilChanged().drop(1)
                .collect { widgetRefresher.refresh() }
        }
        viewModelScope.launch {
            accountService.currentAccount.collectLatest {
                _currentUser.value = it?.toUser()
                _host.value = when(it) {
                    is Account.MemosV0 -> it.info.host
                    is Account.MemosV1 -> it.info.host
                    else -> ""
                }
            }
        }
    }

    suspend fun loadCurrentUser(): ApiResult<User> = withContext(viewModelScope.coroutineContext) {
        accountService.getRepository().getCurrentUser().suspendOnSuccess {
            _currentUser.value = data
        }.suspendOnNotLogin {
            _currentUser.value = null
        }
    }

    suspend fun hasAnyAccount(): Boolean = withContext(viewModelScope.coroutineContext) {
        accountService.accounts.first().isNotEmpty()
    }

    suspend fun checkLoginCompatibility(host: String): LoginCompatibility = withContext(viewModelScope.coroutineContext) {
        try {
            when (val compatibility = accountService.checkLoginCompatibility(host)) {
                is AccountService.LoginCompatibility.Supported -> LoginCompatibility.Supported
                is AccountService.LoginCompatibility.Unsupported -> LoginCompatibility.Unsupported(compatibility.message)
                is AccountService.LoginCompatibility.RequiresConfirmation -> LoginCompatibility.RequiresConfirmation(compatibility.message)
            }
        } catch (e: Throwable) {
            LoginCompatibility.Unsupported(e.localizedMessage ?: e.message ?: "")
        }
    }

    suspend fun loginMemosWithAccessToken(
        host: String,
        accessToken: String,
        accountLabel: String = "",
        allowHigherV1Version: Boolean = false,
    ): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        try {
            val compatibility = accountService.checkLoginCompatibility(host, allowHigherV1Version)
            val accountCase = when (compatibility) {
                is AccountService.LoginCompatibility.Supported -> compatibility.accountCase
                is AccountService.LoginCompatibility.Unsupported -> {
                    return@withContext ApiResult.exception(KubusException(compatibility.message))
                }
                is AccountService.LoginCompatibility.RequiresConfirmation -> {
                    return@withContext ApiResult.exception(KubusException(compatibility.message))
                }
            }
            when (accountCase) {
                UserData.AccountCase.MEMOS_V1 -> loginMemosV1WithAccessToken(host, accessToken, accountLabel)
                UserData.AccountCase.MEMOS_V0 -> loginMemosV0WithAccessToken(host, accessToken, accountLabel)
                else -> throw KubusException.invalidServer
            }
        } catch (e: Throwable) {
            ApiResult.exception(e)
        }
    }

    private suspend fun loginMemosV0WithAccessToken(
        host: String,
        accessToken: String,
        accountLabel: String,
    ): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        try {
            val resp = accountService.createMemosV0Api(host, accessToken).me()
            if (resp !is ApiResult.Success) {
                return@withContext resp.mapSuccess {}
            }
            accountService.addAccount(getAccount(host, accessToken, accountLabel, resp.data))
            _currentUser.value = resp.data.toUser()
            ApiResult.Success(Unit)
        } catch (e: Throwable) {
            ApiResult.exception(e)
        }
    }

    private suspend fun loginMemosV1WithAccessToken(
        host: String,
        accessToken: String,
        accountLabel: String,
    ): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        try {
            val resp = accountService.createMemosV1Api(host, accessToken).getCurrentUser()
            if (resp !is ApiResult.Success) {
                return@withContext resp.mapSuccess {}
            }
            val user = resp.data.user
            if (user == null) {
                return@withContext ApiResult.exception(KubusException.notLogin)
            }
            accountService.addAccount(getAccount(host, accessToken, accountLabel, user))
            loadCurrentUser().mapSuccess {}
        } catch (e: Throwable) {
            ApiResult.exception(e)
        }
    }

    fun dismissCleanupNotice() { _cleanupPending.value = false }

    fun retryCleanup() {
        dismissCleanupNotice()
        viewModelScope.launch {
            _cleanupPending.value = try {
                !accountService.retryAccountCleanup()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                true
            }
        }
    }

    suspend fun unsyncedCount(accountKey: String): Int = accountService.unsyncedCount(accountKey)

    suspend fun logout(accountKey: String) = withContext(viewModelScope.coroutineContext) {
        _cleanupPending.value = !accountService.removeAccount(accountKey)
    }

    suspend fun switchAccount(accountKey: String) = withContext(viewModelScope.coroutineContext) {
        accountService.switchAccount(accountKey)
        loadCurrentUser()
    }

    suspend fun addLocalAccount(): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        try {
            accountService.addAccount(
                Account.Local(
                    LocalAccount(startDateEpochSecond = Clock.System.now().epochSeconds)
                )
            )
            loadCurrentUser().mapSuccess {}
        } catch (e: Throwable) {
            ApiResult.exception(e)
        }
    }

    private fun getAccount(host: String, accessToken: String, accountLabel: String, user: MemosV0User): Account = Account.MemosV0(
        info = MemosAccount(
            host = host,
            accessToken = accessToken,
            remoteIdentifier = user.id.toString(),
            name = user.username ?: user.displayName,
            avatarUrl = user.avatarUrl ?: "",
            startDateEpochSecond = user.createdTs,
            defaultVisibility = user.toUser().defaultVisibility.name,
            accountLabel = accountLabel.trim(),
            role = user.role.toUserRole().name,
        )
    )

    private fun getAccount(host: String, accessToken: String, accountLabel: String, user: MemosV1User): Account = Account.MemosV1(
        info = MemosAccount(
            host = host,
            accessToken = accessToken,
            name = user.username,
            avatarUrl = user.avatarUrl ?: "",
            startDateEpochSecond = user.createTime?.epochSeconds ?: 0L,
            accountLabel = accountLabel.trim(),
            remoteIdentifier = user.name,
            role = user.role.toUserRole().name,
        )
    )
}

sealed class LoginCompatibility {
    object Supported : LoginCompatibility()
    data class Unsupported(val message: String) : LoginCompatibility()
    data class RequiresConfirmation(val message: String) : LoginCompatibility()
}

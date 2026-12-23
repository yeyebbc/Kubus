package io.github.slopcommunistcooperative.meowmos.data.service

import androidx.datastore.core.DataStore
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV0Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Api
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_CALVER_MAX_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_CALVER_MIN_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_V0_MIN_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_V1_MAX_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_V1_MIN_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.SemVer
import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.withKubusTransaction
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.LocalAccount
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.model.User
import io.github.slopcommunistcooperative.meowmos.data.model.UserData
import io.github.slopcommunistcooperative.meowmos.data.model.UserSettings
import io.github.slopcommunistcooperative.meowmos.data.model.getOrNull
import io.github.slopcommunistcooperative.meowmos.data.model.getOrThrow
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.DefaultAppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformFileStorage
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformHttpClientFactory
import io.github.slopcommunistcooperative.meowmos.data.platform.TokenStorage
import io.github.slopcommunistcooperative.meowmos.data.platform.uuidV3FromString
import io.github.slopcommunistcooperative.meowmos.data.repository.AbstractMemoRepository
import io.github.slopcommunistcooperative.meowmos.data.repository.LocalDatabaseRepository
import io.github.slopcommunistcooperative.meowmos.data.repository.MemosV0Repository
import io.github.slopcommunistcooperative.meowmos.data.repository.MemosV1Repository
import io.github.slopcommunistcooperative.meowmos.data.repository.RemoteRepository
import io.github.slopcommunistcooperative.meowmos.data.repository.SyncingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.Clock

class AccountService(
    private val settingsDataStore: DataStore<Settings>,
    private val httpClientFactory: PlatformHttpClientFactory,
    private val database: KubusDatabase,
    private val fileStorage: PlatformFileStorage,
    private val secureTokenStorage: TokenStorage,
    private val strings: AppStrings = DefaultAppStrings,
) {
    sealed class LoginCompatibility {
        data class Supported(val accountCase: UserData.AccountCase) : LoginCompatibility()
        data class Unsupported(val message: String) : LoginCompatibility()
        data class RequiresConfirmation(
            val accountCase: UserData.AccountCase,
            val version: String,
            val message: String,
        ) : LoginCompatibility()
    }

    sealed class SyncCompatibility {
        object Allowed : SyncCompatibility()
        data class Blocked(val message: String?) : SyncCompatibility()
        data class RequiresConfirmation(val version: String, val message: String) : SyncCompatibility()
    }

    private data class ServerVersionInfo(
        val accountCase: UserData.AccountCase,
        val version: String,
    )

    private enum class VersionPolicy {
        SUPPORTED,
        TOO_LOW,
        V1_HIGHER,
    }

    val accounts = settingsDataStore.data.map { settings ->
        settings.usersList.mapNotNull(::parseAccountWithSecureToken)
    }

    val currentAccount = settingsDataStore.data.map { settings ->
        settings.usersList.firstOrNull { it.accountKey == settings.currentUser }
            ?.let(::parseAccountWithSecureToken)
    }

    @Volatile
    private var repository: AbstractMemoRepository = LocalDatabaseRepository(
        database.memoDao(),
        fileStorage,
        Account.Local(LocalAccount()),
        strings = strings,
    )

    @Volatile
    private var remoteRepository: RemoteRepository? = null

    private val cleanup = AccountCleanup(
        settingsDataStore, secureTokenStorage::removeToken, fileStorage::deleteAccountFiles,
    ) { key ->
        database.withKubusTransaction {
            database.memoDao().deleteResourcesByAccount(key)
            database.memoDao().deleteMemosByAccount(key)
            database.spaceMemoDao().deleteByAccount(key)
        }
    }
    private val mutex = Mutex()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var initialized = false

    init {
        // A failure here is not final: the next caller tries again and sees the error itself.
        serviceScope.launch { runCatching { awaitInitialization() } }
    }

    private suspend fun updateCurrentAccount(account: Account?) {
        repository.close()
        when (account) {
            null -> {
                this.repository = LocalDatabaseRepository(database.memoDao(), fileStorage, Account.Local(LocalAccount()), strings = strings)
                this.remoteRepository = null
                httpClientFactory.onActiveAccountChanged(null, null)
            }
            is Account.Local -> {
                this.repository = LocalDatabaseRepository(database.memoDao(), fileStorage, account, strings = strings)
                this.remoteRepository = null
                httpClientFactory.onActiveAccountChanged(null, null)
            }
            is Account.MemosV0 -> {
                val memosApi = createMemosV0Api(account.info.host, account.info.accessToken)
                val remote = MemosV0Repository(memosApi, account)
                this.repository = SyncingRepository(
                    database.memoDao(),
                    fileStorage,
                    remote,
                    account,
                    spaceMemoDao = database.spaceMemoDao(),
                    strings = strings,
                ) { user ->
                    updateAccountFromSyncedUser(account.accountKey(), user)
                }
                this.remoteRepository = remote
                httpClientFactory.onActiveAccountChanged(account.info.host, account.info.accessToken)
            }
            is Account.MemosV1 -> {
                val memosApi = createMemosV1Api(account.info.host, account.info.accessToken)
                val remote = MemosV1Repository(memosApi, account, strings)
                this.repository = SyncingRepository(
                    database.memoDao(),
                    fileStorage,
                    remote,
                    account,
                    spaceMemoDao = database.spaceMemoDao(),
                    strings = strings,
                ) { user ->
                    updateAccountFromSyncedUser(account.accountKey(), user)
                }
                this.remoteRepository = remote
                httpClientFactory.onActiveAccountChanged(account.info.host, account.info.accessToken)
            }
        }
    }

    suspend fun switchAccount(accountKey: String) {
        awaitInitialization()
        mutex.withLock {
            val account = accounts.first().firstOrNull { it.accountKey() == accountKey }
            settingsDataStore.updateData { settings ->
                settings.copy(currentUser = accountKey)
            }
            updateCurrentAccount(account)
        }
    }

    suspend fun addAccount(account: Account) {
        awaitInitialization()
        mutex.withLock {
            check(cleanup.finish(account.accountKey())) { strings.accountCleanupPending }
            persistAccessToken(account)
            settingsDataStore.updateData { settings ->
                val users = settings.usersList.toMutableList()
                val index = users.indexOfFirst { it.accountKey == account.accountKey() }
                val currentSettings = users.getOrNull(index)?.settings ?: UserSettings()
                if (index != -1) {
                    users.removeAt(index)
                }
                users.add(account.toPersistedUserData(currentSettings))
                settings.copy(
                    usersList = users,
                    currentUser = account.accountKey(),
                )
            }
            updateCurrentAccount(account)
        }
    }

    /** Notes that exist only on this device and would be lost by [removeAccount]. */
    suspend fun unsyncedCount(accountKey: String): Int =
        database.memoDao().countUnsyncedMemos(accountKey) +
            database.spaceMemoDao().countUnsyncedSpaceMemos(accountKey)

    suspend fun removeAccount(accountKey: String): Boolean {
        awaitInitialization()
        return mutex.withLock {
            cleanup.markRemoved(accountKey)
            updateCurrentAccount(currentAccount.first())
            cleanup.finish(accountKey)
        }
    }

    suspend fun retryAccountCleanup(): Boolean {
        awaitInitialization()
        return mutex.withLock { cleanup.retryAll() }
    }

    /**
     * Copies every local memo (with its attachments) into the server account [targetAccountKey] as
     * new, unsynced memos; that account's next sync uploads them. The local memos are kept.
     *
     * Safe to interrupt and to run again: each copy's identifier is derived from the target account
     * and the local memo, so memos copied by an earlier (possibly interrupted) run are skipped, even
     * after they were uploaded. Each memo is written together with its attachments in one
     * transaction, so a memo is either fully copied or not at all. Returns how many memos were copied.
     */
    suspend fun copyLocalMemosToAccount(targetAccountKey: String): Int {
        val localKey = Account.Local().accountKey()
        val target = accounts.first().firstOrNull { it.accountKey() == targetAccountKey }
        require(target != null && target !is Account.Local) { "Not a server account: $targetAccountKey" }

        val memoDao = database.memoDao()
        val pending = memoDao.getAllMemosForSync(localKey)
            .filterNot { it.isDeleted }
            .filter { memoDao.getMemoById(transferredIdentifier(targetAccountKey, it.identifier), targetAccountKey) == null }
        val resourcesByMemo = pending.associate { memo ->
            memo.identifier to memoDao.getMemoResources(memo.identifier, localKey)
        }
        // Check every attachment first, so a missing file stops the transfer before anything is copied
        resourcesByMemo.values.flatten().forEach { resource ->
            val localUri = localUriForResource(resource)
            if (localUri == null || !fileStorage.fileExists(localUri)) {
                throw IllegalStateException(strings.missingAttachmentFile(resource.filename))
            }
        }

        val now = Clock.System.now()
        for (memo in pending) {
            val copyIdentifier = transferredIdentifier(targetAccountKey, memo.identifier)
            // Files first, at paths derived from the copy, so a retry after an interruption overwrites
            // them instead of leaving a second set behind
            val copiedResources = resourcesByMemo.getValue(memo.identifier).map { resource ->
                val copyResourceIdentifier = transferredIdentifier(targetAccountKey, resource.identifier)
                val sourceUri = localUriForResource(resource)!!
                val bytes = fileStorage.readBytes(sourceUri)
                    ?: throw IllegalStateException(strings.missingAttachmentFile(resource.filename))
                val uri = fileStorage.saveBytes(targetAccountKey, bytes, copyResourceIdentifier + "_" + resource.filename)
                resource.copy(
                    identifier = copyResourceIdentifier,
                    remoteId = null,
                    accountKey = targetAccountKey,
                    uri = uri.value,
                    localUri = uri.value,
                    memoId = copyIdentifier
                )
            }
            database.withKubusTransaction {
                memoDao.insertMemo(
                    memo.copy(
                        identifier = copyIdentifier,
                        remoteId = null,
                        accountKey = targetAccountKey,
                        needsSync = true,
                        isDeleted = false,
                        lastModified = now,
                        lastSyncedAt = null
                    )
                )
                copiedResources.forEach { memoDao.insertResource(it) }
            }
        }
        return pending.size
    }

    private fun transferredIdentifier(targetAccountKey: String, localIdentifier: String): String =
        uuidV3FromString("transfer:$targetAccountKey:$localIdentifier")

    private fun localUriForResource(resource: ResourceEntity): PlatformUri? {
        val raw = resource.localUri ?: resource.uri
        return if (raw.startsWith("file:")) PlatformUri(raw) else null
    }

    private suspend fun updateAccountFromSyncedUser(accountKey: String, user: User) {
        mutex.withLock {
            settingsDataStore.updateData { settings ->
                val index = settings.usersList.indexOfFirst { it.accountKey == accountKey }
                if (index == -1) {
                    return@updateData settings
                }
                val existingUser = settings.usersList[index]
                val current = parseAccountWithSecureToken(existingUser) ?: return@updateData settings
                val updated = current.withUser(user)
                val users = settings.usersList.toMutableList()
                users[index] = updated.toPersistedUserData(existingUser.settings)
                settings.copy(usersList = users)
            }
        }
    }

    fun createMemosV0Api(host: String, accessToken: String?): MemosV0Api =
        httpClientFactory.createMemosV0Api(host, accessToken)

    fun createMemosV1Api(host: String, accessToken: String?): MemosV1Api =
        httpClientFactory.createMemosV1Api(host, accessToken)

    suspend fun checkLoginCompatibility(host: String, allowHigherV1Version: Boolean = false): LoginCompatibility {
        val serverVersion = detectAccountCaseAndVersion(host)
        return when (evaluateVersionPolicy(serverVersion)) {
            VersionPolicy.SUPPORTED -> LoginCompatibility.Supported(serverVersion.accountCase)
            VersionPolicy.TOO_LOW -> LoginCompatibility.Unsupported(MemosVersionSupport.supportedVersionsMessage(strings))
            VersionPolicy.V1_HIGHER -> {
                if (allowHigherV1Version) {
                    LoginCompatibility.Supported(serverVersion.accountCase)
                } else {
                    LoginCompatibility.RequiresConfirmation(
                        accountCase = serverVersion.accountCase,
                        version = serverVersion.version,
                        message = strings.memosLoginVersionHigherWarning,
                    )
                }
            }
        }
    }

    suspend fun checkCurrentAccountSyncCompatibility(
        isAutomatic: Boolean,
        allowHigherV1Version: String? = null,
    ): SyncCompatibility {
        awaitInitialization()
        val account = currentAccount.first() ?: return SyncCompatibility.Allowed
        if (account !is Account.MemosV0 && account !is Account.MemosV1) {
            return SyncCompatibility.Allowed
        }

        val serverVersion = fetchVersionForAccount(account)
            ?: return if (isAutomatic) {
                SyncCompatibility.Blocked(null)
            } else {
                SyncCompatibility.Blocked(MemosVersionSupport.supportedVersionsMessage(strings))
            }
        return when (evaluateVersionPolicy(serverVersion)) {
            VersionPolicy.SUPPORTED -> SyncCompatibility.Allowed
            VersionPolicy.TOO_LOW -> {
                if (isAutomatic) {
                    SyncCompatibility.Blocked(null)
                } else {
                    SyncCompatibility.Blocked(MemosVersionSupport.supportedVersionsMessage(strings))
                }
            }
            VersionPolicy.V1_HIGHER -> {
                val accepted = isUnsupportedSyncVersionAccepted(account.accountKey(), serverVersion.version)
                if (isAutomatic) {
                    return if (accepted) {
                        SyncCompatibility.Allowed
                    } else {
                        SyncCompatibility.Blocked(null)
                    }
                }
                if (allowHigherV1Version == serverVersion.version) {
                    return SyncCompatibility.Allowed
                }
                if (accepted) {
                    return SyncCompatibility.Allowed
                }
                SyncCompatibility.RequiresConfirmation(
                    version = serverVersion.version,
                    message = strings.memosSyncVersionHigherWarning,
                )
            }
        }
    }

    suspend fun rememberAcceptedUnsupportedSyncVersion(version: String) {
        awaitInitialization()
        val accountKey = currentAccount.first()?.accountKey() ?: return
        mutex.withLock {
            settingsDataStore.updateData { settings ->
                val users = settings.usersList.toMutableList()
                val index = users.indexOfFirst { it.accountKey == accountKey }
                if (index == -1) {
                    return@updateData settings
                }
                val user = users[index]
                val versions = (user.settings.acceptedUnsupportedSyncVersions + version).distinct()
                users[index] = user.copy(
                    settings = user.settings.copy(acceptedUnsupportedSyncVersions = versions)
                )
                settings.copy(usersList = users)
            }
        }
    }

    suspend fun detectAccountCase(host: String): UserData.AccountCase {
        return detectAccountCaseAndVersion(host).accountCase
    }

    suspend fun getRepository(): AbstractMemoRepository {
        awaitInitialization()
        mutex.withLock {
            return repository
        }
    }

    suspend fun getRemoteRepository(): RemoteRepository? {
        awaitInitialization()
        mutex.withLock {
            return remoteRepository
        }
    }

    private suspend fun detectAccountCaseAndVersion(host: String): ServerVersionInfo {
        val memosV0Status = createMemosV0Api(host, null).status().getOrNull()
        val memosV0Version = memosV0Status?.profile?.version?.trim().orEmpty()
        if (memosV0Version.isNotEmpty()) {
            return ServerVersionInfo(UserData.AccountCase.MEMOS_V0, memosV0Version)
        }

        val memosV1Profile = createMemosV1Api(host, null).getProfile().getOrThrow()
        val memosV1Version = memosV1Profile.version.trim()
        if (memosV1Version.isNotEmpty()) {
            return ServerVersionInfo(UserData.AccountCase.MEMOS_V1, memosV1Version)
        }

        return ServerVersionInfo(UserData.AccountCase.ACCOUNT_NOT_SET, "")
    }

    private suspend fun fetchVersionForAccount(account: Account): ServerVersionInfo? {
        return when (account) {
            is Account.MemosV0 -> {
                val version = createMemosV0Api(account.info.host, account.info.accessToken)
                    .status()
                    .getOrNull()
                    ?.profile
                    ?.version
                    ?.trim()
                    .orEmpty()
                if (version.isBlank()) null else ServerVersionInfo(UserData.AccountCase.MEMOS_V0, version)
            }
            is Account.MemosV1 -> {
                val version = createMemosV1Api(account.info.host, account.info.accessToken)
                    .getProfile()
                    .getOrNull()
                    ?.version
                    ?.trim()
                    .orEmpty()
                if (version.isBlank()) null else ServerVersionInfo(UserData.AccountCase.MEMOS_V1, version)
            }
            else -> null
        }
    }

    private suspend fun isUnsupportedSyncVersionAccepted(accountKey: String, version: String): Boolean {
        val userData = settingsDataStore.data.first()
            .usersList
            .firstOrNull { it.accountKey == accountKey }
            ?: return false
        return userData.settings.acceptedUnsupportedSyncVersions.contains(version)
    }

    private fun parseAccountWithSecureToken(userData: UserData): Account? {
        val account = Account.parseUserData(userData) ?: return null
        val token = secureTokenStorage.getToken(userData.accountKey)
            .orEmpty()
        return when (account) {
            is Account.MemosV0 -> Account.MemosV0(account.info.copy(accessToken = token))
            is Account.MemosV1 -> Account.MemosV1(account.info.copy(accessToken = token))
            is Account.Local -> account
        }
    }

    private fun Account.toPersistedUserData(settings: UserSettings): UserData {
        return when (this) {
            is Account.MemosV0 -> UserData(
                settings = settings,
                accountKey = accountKey(),
                memosV0 = info.copy(accessToken = "")
            )
            is Account.MemosV1 -> UserData(
                settings = settings,
                accountKey = accountKey(),
                memosV1 = info.copy(accessToken = "")
            )
            is Account.Local -> UserData(
                settings = settings,
                accountKey = accountKey(),
                local = info
            )
        }
    }

    private fun persistAccessToken(account: Account) {
        when (account) {
            is Account.MemosV0 -> secureTokenStorage.saveToken(account.accountKey(), account.info.accessToken)
            is Account.MemosV1 -> secureTokenStorage.saveToken(account.accountKey(), account.info.accessToken)
            is Account.Local -> Unit
        }
    }

    private suspend fun awaitInitialization() {
        if (initialized) return
        mutex.withLock {
            if (!initialized) {
                updateCurrentAccount(currentAccount.first())
                initialized = true
            }
        }
    }

    private fun evaluateVersionPolicy(serverVersion: ServerVersionInfo): VersionPolicy {
        val versionName = serverVersion.version.trim()
        val version = SemVer.parseOrNull(versionName)
        return when (serverVersion.accountCase) {
            UserData.AccountCase.MEMOS_V0 -> {
                when {
                    versionName.isEmpty() -> VersionPolicy.TOO_LOW
                    version == null -> VersionPolicy.SUPPORTED
                    version < MEMOS_V0_MIN_VERSION -> VersionPolicy.TOO_LOW
                    else -> VersionPolicy.SUPPORTED
                }
            }
            UserData.AccountCase.MEMOS_V1 -> {
                when {
                    versionName.isEmpty() -> VersionPolicy.TOO_LOW
                    version == null -> VersionPolicy.V1_HIGHER
                    version < MEMOS_V1_MIN_VERSION -> VersionPolicy.TOO_LOW
                    version >= MEMOS_CALVER_MIN_VERSION && version <= MEMOS_CALVER_MAX_VERSION -> VersionPolicy.SUPPORTED
                    version > MEMOS_V1_MAX_VERSION -> VersionPolicy.V1_HIGHER
                    else -> VersionPolicy.SUPPORTED
                }
            }
            else -> VersionPolicy.TOO_LOW
        }
    }
}

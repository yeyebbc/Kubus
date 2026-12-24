package io.github.slopcommunistcooperative.meowmos

import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.HomeFeedSelection
import io.github.slopcommunistcooperative.meowmos.data.model.LocalAccount
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoCapabilities
import io.github.slopcommunistcooperative.meowmos.data.model.MemoManagementAction
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoPermissions
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.SyncStatus
import io.github.slopcommunistcooperative.meowmos.data.model.UserData
import io.github.slopcommunistcooperative.meowmos.data.model.getErrorMessage
import io.github.slopcommunistcooperative.meowmos.data.model.getOrThrow
import io.github.slopcommunistcooperative.meowmos.data.model.resolveHomeFeed
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.localized
import io.github.slopcommunistcooperative.meowmos.data.service.normalizeMemosHost
import io.github.slopcommunistcooperative.meowmos.data.repository.HunkChoice
import io.github.slopcommunistcooperative.meowmos.data.repository.resolveDraftResources
import io.github.slopcommunistcooperative.meowmos.data.repository.isDraftPhoto
import io.github.slopcommunistcooperative.meowmos.data.repository.MemosV1Repository
import io.github.slopcommunistcooperative.meowmos.data.repository.SpaceMemoConflictMerger
import io.github.slopcommunistcooperative.meowmos.data.repository.SyncingRepository
import io.github.slopcommunistcooperative.meowmos.data.repository.ThreeWayMergeResult
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoSpaceCache
import io.github.slopcommunistcooperative.meowmos.ext.updateUserSettings
import io.github.slopcommunistcooperative.meowmos.util.MarkdownChecklist
import io.github.slopcommunistcooperative.meowmos.util.extractCustomTags
import io.github.slopcommunistcooperative.meowmos.util.extractPreviewContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlin.time.Clock

data class IosDraftState(val submitted: Boolean, val unavailablePhotos: List<String>)

data class IosSimpleResult(
    val success: Boolean,
    val errorMessage: String? = null,
)

/** The signed-in server account, and when it last synced completely. */
data class IosSyncState(
    val accountKey: String,
    val lastSyncedAtMillis: Long?,
)

data class IosLoginCheckResult(
    val status: String, // "supported" | "unsupported" | "requires_confirmation"
    val message: String? = null,
)

data class IosCommentsResult(
    val comments: List<Memo>,
    val nextPageToken: String? = null,
)

data class IosMemoPreview(
    val text: String,
    val truncated: Boolean,
)

/**
 * Non-generic, Swift-ergonomic facade over [KubusSharedGraph] so SwiftUI consumes
 * concrete types without Objective-C generic erasure boilerplate.
 */
class IosAppFacade(
    val graph: KubusSharedGraph = IosSharedGraphFactory.create(),
) {
    private val strings: AppStrings = graph.strings
    private val spaceCache = MemoSpaceCache(
        settings = graph.settingsDataStore,
        logger = graph.logger,
    ) { accountKey ->
        val current = graph.accountService.currentAccount.first()
        if (current?.accountKey() != accountKey) return@MemoSpaceCache null
        val remote = graph.accountService.getRemoteRepository() as? MemosV1Repository ?: return@MemoSpaceCache null
        when (val res = remote.listSpaces()) {
            is ApiResult.Success -> res.data
            else -> null
        }
    }

    /** Each Swift store owns one subscription. All five callbacks run on the iOS main queue. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observe(
        onAccounts: (List<Account>) -> Unit,
        onCurrentAccount: (Account?) -> Unit,
        onMemos: (List<MemoEntity>) -> Unit,
        onSpaceMemos: (List<SpaceMemoEntity>) -> Unit,
        onSyncStatus: (SyncStatus) -> Unit,
    ): KubusFlowHandle {
        val job = SupervisorJob()
        val handler = CoroutineExceptionHandler { _, error ->
            graph.logger.e("IosAppFacade", "Observation stopped", error)
        }
        val scope = CoroutineScope(job + Dispatchers.Main + handler)
        graph.accountService.accounts.onEach { onAccounts(it) }.launchIn(scope)
        graph.accountService.currentAccount.onEach { onCurrentAccount(it) }.launchIn(scope)
        graph.memoService.memos.onEach { onMemos(it) }.launchIn(scope)
        graph.memoService.syncStatus.onEach { onSyncStatus(it) }.launchIn(scope)
        // Only V1 has Spaces. Clear the previous account's rows for local and V0 accounts.
        graph.accountService.currentAccount
            .map { (it as? Account.MemosV1)?.accountKey() }
            .distinctUntilChanged()
            .flatMapLatest { key ->
                if (key == null) flowOf(emptyList()) else graph.database.spaceMemoDao().observeActiveSpaceMemos(key)
            }
            .onEach { onSpaceMemos(it) }
            .launchIn(scope)
        return KubusFlowHandle(job)
    }

    fun normalizeHost(raw: String): String? = normalizeMemosHost(raw)

    suspend fun checkLoginCompatibility(host: String): IosLoginCheckResult {
        return try {
            val normalizedHost = normalizeHost(host) ?: return IosLoginCheckResult("unsupported", localized("Invalid server address."))
            when (val res = graph.accountService.checkLoginCompatibility(normalizedHost)) {
                is AccountService.LoginCompatibility.Supported -> IosLoginCheckResult("supported")
                is AccountService.LoginCompatibility.Unsupported -> IosLoginCheckResult("unsupported", res.message)
                is AccountService.LoginCompatibility.RequiresConfirmation ->
                    IosLoginCheckResult("requires_confirmation", res.message)
            }
        } catch (e: Throwable) {
            IosLoginCheckResult("unsupported", e.message ?: localized("Unable to connect to server"))
        }
    }

    suspend fun loginWithAccessToken(
        host: String,
        accessToken: String,
        accountLabel: String = "",
        allowHigherV1Version: Boolean = false,
        confirmedHttpHost: String? = null,
    ): IosSimpleResult {
        return try {
            val normalizedHost = normalizeHost(host) ?: return IosSimpleResult(false, localized("Invalid server address."))
            if (normalizedHost.startsWith("http://") && confirmedHttpHost != normalizedHost) {
                return IosSimpleResult(false, localized("Confirm the HTTP connection before signing in."))
            }
            val compatibility = graph.accountService.checkLoginCompatibility(normalizedHost, allowHigherV1Version)
            val accountCase = when (compatibility) {
                is AccountService.LoginCompatibility.Supported -> compatibility.accountCase
                is AccountService.LoginCompatibility.Unsupported ->
                    return IosSimpleResult(false, compatibility.message)
                is AccountService.LoginCompatibility.RequiresConfirmation ->
                    return IosSimpleResult(false, compatibility.message)
            }
            when (accountCase) {
                UserData.AccountCase.MEMOS_V0 -> {
                    val resp = graph.accountService.createMemosV0Api(normalizedHost, accessToken).me()
                    if (resp !is ApiResult.Success) {
                        return IosSimpleResult(false, resp.getErrorMessage(strings))
                    }
                    val user = resp.data.toUser()
                    val account = Account.MemosV0(
                        MemosAccount(
                            host = normalizedHost,
                            accessToken = accessToken,
                            name = user.name,
                            avatarUrl = user.avatarUrl ?: "",
                            startDateEpochSecond = user.startDate.epochSeconds,
                            defaultVisibility = user.defaultVisibility.name,
                            accountLabel = accountLabel.trim(),
                            remoteIdentifier = user.identifier,
                            role = user.role.name,
                        )
                    )
                    graph.accountService.addAccount(account)
                    IosSimpleResult(true)
                }
                UserData.AccountCase.MEMOS_V1 -> {
                    val resp = graph.accountService.createMemosV1Api(normalizedHost, accessToken).getCurrentUser()
                    if (resp !is ApiResult.Success) {
                        return IosSimpleResult(false, resp.getErrorMessage(strings))
                    }
                    val v1User = resp.data.user
                        ?: return IosSimpleResult(false, KubusException.notLogin.message)
                    val account = Account.MemosV1(
                        MemosAccount(
                            host = normalizedHost,
                            accessToken = accessToken,
                            name = v1User.displayName ?: v1User.username,
                            avatarUrl = v1User.avatarUrl ?: "",
                            startDateEpochSecond = v1User.createTime?.epochSeconds ?: 0L,
                            defaultVisibility = MemoVisibility.PRIVATE.name,
                            accountLabel = accountLabel.trim(),
                            remoteIdentifier = v1User.name,
                            role = v1User.role.toUserRole().name,
                        )
                    )
                    graph.accountService.addAccount(account)
                    graph.memoService.getRepository().getCurrentUser()
                    IosSimpleResult(true)
                }
                else -> IosSimpleResult(false, strings.invalidServer)
            }
        } catch (e: Throwable) {
            IosSimpleResult(false, e.message ?: localized("Login failed"))
        }
    }

    suspend fun createLocalAccount(): IosSimpleResult {
        return try {
            graph.accountService.addAccount(Account.Local(LocalAccount()))
            IosSimpleResult(true)
        } catch (e: Throwable) {
            IosSimpleResult(false, e.message)
        }
    }

    @Throws(Exception::class)
    suspend fun switchAccount(accountKey: String) {
        graph.accountService.switchAccount(accountKey)
    }

    @Throws(Exception::class)
    suspend fun removeAccount(accountKey: String): IosSimpleResult =
        IosSimpleResult(graph.accountService.removeAccount(accountKey))

    @Throws(Exception::class)
    suspend fun retryAccountCleanup(): IosSimpleResult =
        IosSimpleResult(graph.accountService.retryAccountCleanup())

    @Throws(Exception::class)
    suspend fun sync(force: Boolean): IosSimpleResult {
        val repo = graph.memoService.getRepository()
        val result = graph.memoService.sync(force).syncResult()
        if (result.success && graph.memoService.getRepository() === repo) recordSync(repo.accountKey)
        return result
    }

    private suspend fun recordSync(accountKey: String) {
        graph.settingsDataStore.updateUserSettings(accountKey) {
            it.copy(lastSyncedAtMillis = Clock.System.now().toEpochMilliseconds())
        }
    }

    /** Null for a local account, which has nothing to sync. */
    @Throws(Exception::class)
    suspend fun syncState(): IosSyncState? {
        val key = graph.accountService.currentAccount.first()?.takeIf { it !is Account.Local }?.accountKey() ?: return null
        val settings = graph.settingsDataStore.data.first().usersList.firstOrNull { it.accountKey == key }?.settings
        return IosSyncState(key, settings?.lastSyncedAtMillis)
    }

    /**
     * Syncs the account's memos and the Space it opens to. Swift cannot cancel a suspend function, so
     * this returns a handle; [onFinished] runs exactly once either way. Call it on the main thread.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun startBackgroundSync(uploadAttachments: Boolean, onFinished: (Boolean) -> Unit): KubusFlowHandle {
        val job = SupervisorJob()
        CoroutineScope(job + Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
            val synced = try {
                backgroundSync(uploadAttachments)
            } catch (_: CancellationException) {
                false
            } catch (e: Throwable) {
                graph.logger.e("IosAppFacade", "Background sync failed", e)
                false
            }
            onFinished(synced)
            job.complete()
        }
        return KubusFlowHandle(job)
    }

    private suspend fun backgroundSync(uploadAttachments: Boolean): Boolean {
        val repo = graph.memoService.getRepository() as? SyncingRepository ?: return false
        val space = resolveSavedHomeFeedSpace(repo.accountKey, emptyList(), spacesConfirmedFromServer = false)
        val synced = graph.memoService.syncInBackground(repo, space, uploadAttachments)
        if (synced) recordSync(repo.accountKey)
        return synced
    }

    private fun ApiResult<MemoService.SyncMode>.syncResult(): IosSimpleResult =
        if (this is ApiResult.Success && data == MemoService.SyncMode.READ_ONLY) {
            IosSimpleResult(false, localized("Server compatibility is unconfirmed. Read-only check passed. No changes were synced."))
        } else simpleResult()

    @Throws(Exception::class)
    suspend fun listSpaces(): List<MemoSpace> {
        val remote = graph.accountService.getRemoteRepository() as? MemosV1Repository ?: return emptyList()
        val spaces = remote.listSpaces().getOrThrow()
        if (graph.accountService.getRemoteRepository() === remote) {
            graph.settingsDataStore.updateUserSettings(remote.accountKey) { it.copy(cachedMemoSpaces = spaces) }
        }
        return spaces
    }

    @Throws(Exception::class)
    suspend fun spacesForEditor(accountKey: String): List<MemoSpace>? =
        spaceCache.forEditor(accountKey)

    @Throws(Exception::class)
    suspend fun rememberedSpace(accountKey: String): MemoSpace? {
        val settings = graph.settingsDataStore.data.first()
        return settings.usersList.firstOrNull { it.accountKey == accountKey }?.settings?.lastMemoSpace
    }

    @Throws(Exception::class)
    suspend fun rememberSpace(accountKey: String, space: MemoSpace?) {
        graph.settingsDataStore.updateUserSettings(accountKey) { it.copy(lastMemoSpace = space) }
    }

    @Throws(Exception::class)
    suspend fun cachedSpaces(accountKey: String): List<MemoSpace> {
        val settings = graph.settingsDataStore.data.first()
        return settings.usersList.firstOrNull { it.accountKey == accountKey }?.settings?.cachedMemoSpaces.orEmpty()
    }

    @Throws(Exception::class)
    suspend fun resolveSavedHomeFeedSpace(
        accountKey: String,
        availableSpaces: List<MemoSpace>,
        spacesConfirmedFromServer: Boolean,
    ): MemoSpace? {
        val settings = graph.settingsDataStore.data.first()
        val userSettings = settings.usersList.firstOrNull { it.accountKey == accountKey }?.settings
        val effectiveSpaces = if (spacesConfirmedFromServer || availableSpaces.isNotEmpty()) availableSpaces
            else userSettings?.cachedMemoSpaces.orEmpty()
        val resolved = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = effectiveSpaces,
            selection = userSettings?.lastHomeFeed,
            lastMemoSpace = userSettings?.lastMemoSpace,
            spacesConfirmedFromServer = spacesConfirmedFromServer,
        )
        if (resolved.staleSpaceConfirmedRemoved) {
            graph.settingsDataStore.updateUserSettings(accountKey) {
                it.copy(lastHomeFeed = resolved.fallbackSelection)
            }
        }
        return resolved.selectedSpace
    }

    @Throws(Exception::class)
    suspend fun saveHomeFeedSpace(accountKey: String, space: MemoSpace?) {
        val selection = space?.name?.takeIf { it.isNotBlank() }?.let { HomeFeedSelection.space(it) }
            ?: HomeFeedSelection.Personal
        graph.settingsDataStore.updateUserSettings(accountKey) {
            it.copy(lastHomeFeed = selection)
        }
    }

    @Throws(Exception::class)
    suspend fun refreshCurrentUser() {
        (graph.memoService.getRepository() as? SyncingRepository)?.refreshCurrentUser()
    }

    @Throws(Exception::class)
    suspend fun syncSpace(space: MemoSpace, accountKey: String): IosSimpleResult {
        val repo = graph.memoService.getRepository() as? SyncingRepository
        if (repo == null || repo.accountKey != accountKey) return IosSimpleResult(false, localized("Account changed."))
        return graph.memoService.syncSpace(repo, space).syncResult()
    }

    fun spaceMemoCapabilities(memo: SpaceMemoEntity, account: Account?): MemoCapabilities =
        MemoPermissions.forSpaceMemo(memo, account)

    fun memoCapabilities(memo: MemoEntity, account: Account?): MemoCapabilities? {
        if (account == null || memo.isDeleted || memo.accountKey != account.accountKey()) return null
        return MemoPermissions.forMemo(memo, account.toUser(), account)
    }

    @Throws(Exception::class)
    suspend fun toggleMemoTask(original: MemoEntity, offset: Int): IosSimpleResult {
        val repo = graph.memoService.getRepository()
        val current = repo.getMemo(original.identifier) ?: return IosSimpleResult(false, strings.memoNotFound)
        val account = graph.accountService.currentAccount.first()
        if (current.accountKey != original.accountKey) return IosSimpleResult(false, strings.memoNotFound)
        if (current.content != original.content) return IosSimpleResult(false, strings.memoChanged)
        if (memoCapabilities(current, account)?.canToggleCheckboxes != true) {
            return IosSimpleResult(false, strings.memoEditForbidden)
        }
        val content = MarkdownChecklist.toggle(current.content, offset) ?: return IosSimpleResult(false)
        return repo.updateMemo(identifier = current.identifier, content = content, original = current).simpleResult()
    }

    @Throws(Exception::class)
    suspend fun toggleSpaceTask(original: SpaceMemoEntity, offset: Int): IosSimpleResult {
        val account = graph.accountService.currentAccount.first()
        if (!spaceMemoCapabilities(original, account).canToggleCheckboxes) return IosSimpleResult(false, strings.memoEditForbidden)
        val content = MarkdownChecklist.toggle(original.content, offset) ?: return IosSimpleResult(false)
        return saveSpaceMemoEdit(original, content, original.visibility)
    }

    @Throws(Exception::class)
    suspend fun saveSpaceMemoEdit(
        original: SpaceMemoEntity,
        content: String,
        visibility: MemoVisibility,
    ): IosSimpleResult {
        val repo = graph.memoService.getRepository() as? SyncingRepository
            ?: return IosSimpleResult(false, strings.memoNotFound)
        return repo.saveSpaceMemoEdit(original, content, visibility).simpleResult()
    }

    @Throws(Exception::class)
    suspend fun manageSpaceMemo(memo: SpaceMemoEntity, action: MemoManagementAction): IosSimpleResult {
        val repo = graph.memoService.getRepository() as? SyncingRepository
            ?: return IosSimpleResult(false, strings.memoNotFound)
        return repo.manageSpaceMemo(memo, action).simpleResult()
    }

    private fun ApiResult<*>.simpleResult(): IosSimpleResult = when (this) {
        is ApiResult.Success -> IosSimpleResult(true)
        is ApiResult.Failure -> IosSimpleResult(false, getErrorMessage(strings))
    }

    private suspend fun draftResources(accountKey: String, ids: List<String>) =
        resolveDraftResources(accountKey, ids) { graph.database.memoDao().getResourceById(it, accountKey) }

    @Throws(Exception::class)
    suspend fun inspectDraft(accountKey: String, draftIdentifier: String?, resourceIdentifiers: List<String>): IosDraftState {
        val dao = graph.database.memoDao()
        if (draftIdentifier != null && dao.getMemoById(draftIdentifier, accountKey) != null) {
            return IosDraftState(true, emptyList())
        }
        val missing = resourceIdentifiers.filter { id ->
            val photo = dao.getResourceById(id, accountKey)
            photo == null || !photo.isDraftPhoto || !graph.fileStorage.fileExists(PlatformUri(photo.localUri ?: photo.uri))
        }
        return IosDraftState(false, missing)
    }

    @Throws(Exception::class)
    suspend fun discardDraftResources(accountKey: String, resourceIdentifiers: List<String>) {
        val repo = graph.memoService.getRepository()
        check(repo.accountKey == accountKey) { localized("Account changed.") }
        for (id in resourceIdentifiers) {
            if (draftResources(accountKey, listOf(id)) != null) {
                check(repo.deleteResource(id) is ApiResult.Success) { localized("Could not remove the draft photo.") }
            }
        }
    }

    @Throws(Exception::class)
    suspend fun createMemo(
        accountKey: String,
        draftIdentifier: String,
        content: String,
        visibility: MemoVisibility,
        spaceName: String?,
        location: MemoLocation? = null,
        resourceIdentifiers: List<String> = emptyList(),
    ): IosSimpleResult {
        val repo = graph.memoService.getRepository()
        if (repo.accountKey != accountKey) return IosSimpleResult(false, localized("Account changed."))
        val attached = draftResources(accountKey, resourceIdentifiers)
            ?: return IosSimpleResult(false, strings.resourceNotFound)
        val res = repo.createMemo(
            draftIdentifier = draftIdentifier,
            content = content,
            visibility = visibility,
            resources = attached,
            tags = extractCustomTags(content).toList(),
            location = location,
            space = spaceName,
        )
        return when (res) {
            is ApiResult.Success -> IosSimpleResult(true)
            else -> IosSimpleResult(false, res.getErrorMessage(strings))
        }
    }

    @Throws(Exception::class)
    suspend fun updateMemo(
        accountKey: String,
        resourceIdentifiers: List<String>,
        original: MemoEntity,
        content: String?,
        visibility: MemoVisibility?,
        pinned: Boolean?,
        spaceName: String?,
        locationChanged: Boolean = false,
        location: MemoLocation? = null,
    ): IosSimpleResult {
        val repo = graph.memoService.getRepository()
        if (repo.accountKey != accountKey) return IosSimpleResult(false, localized("Account changed."))
        val additions = draftResources(accountKey, resourceIdentifiers)
            ?: return IosSimpleResult(false, strings.resourceNotFound)
        val res = repo.updateMemo(
            identifier = original.identifier,
            original = original,
            resources = additions.ifEmpty { null },
            appendResources = true,
            content = content,
            visibility = visibility,
            tags = content?.let { extractCustomTags(it).toList() },
            pinned = pinned,
            location = if (locationChanged) MemoLocationChange(location) else null,
            space = spaceName,
        )
        return when (res) {
            is ApiResult.Success -> IosSimpleResult(true)
            else -> IosSimpleResult(false, res.getErrorMessage(strings))
        }
    }

    @Throws(Exception::class)
    suspend fun manageMemo(memo: MemoEntity, action: MemoManagementAction): IosSimpleResult {
        val account = graph.accountService.currentAccount.first()
        val permissions = memoCapabilities(memo, account) ?: return IosSimpleResult(false, strings.memoNotFound)
        if (!permissions.allows(action)) return IosSimpleResult(false, strings.memoEditForbidden)
        val repo = graph.memoService.getRepository()
        return when (action) {
            MemoManagementAction.PIN, MemoManagementAction.UNPIN ->
                repo.updateMemo(identifier = memo.identifier, pinned = action == MemoManagementAction.PIN)
            MemoManagementAction.ARCHIVE -> repo.archiveMemo(memo.identifier)
            MemoManagementAction.DELETE_MEMO -> repo.deleteMemo(memo.identifier)
        }.simpleResult()
    }

    @Throws(Exception::class)
    suspend fun listArchivedMemos(): List<MemoEntity> =
        graph.memoService.getRepository().listArchivedMemos().getOrThrow()

    @Throws(Exception::class)
    suspend fun listComments(parentRemoteId: String, pageSize: Int = 50, pageToken: String? = null): IosCommentsResult {
        val remote = graph.accountService.getRemoteRepository() ?: throw KubusException.notLogin
        val (items, next) = remote.listComments(parentRemoteId, pageSize, pageToken).getOrThrow()
        return IosCommentsResult(items, next)
    }

    @Throws(Exception::class)
    suspend fun createComment(
        parentRemoteId: String,
        content: String,
        visibility: MemoVisibility,
        space: String?,
    ): IosSimpleResult {
        val remote = graph.accountService.getRemoteRepository()
            ?: return IosSimpleResult(false, localized("Comments require a server connection"))
        return when (val res = remote.createComment(parentRemoteId, content, visibility, space)) {
            is ApiResult.Success -> IosSimpleResult(true)
            else -> IosSimpleResult(false, res.getErrorMessage(strings))
        }
    }

    @Throws(Exception::class)
    suspend fun listResources(): List<ResourceEntity> =
        graph.memoService.getRepository().listResources().getOrThrow().filterNot { it.isDraftPhoto }

    @Throws(Exception::class)
    suspend fun createResourceFromFile(
        accountKey: String,
        filename: String,
        mimeType: String?,
        fileUrlString: String,
    ): ResourceEntity? {
        val repo = graph.memoService.getRepository()
        check(repo.accountKey == accountKey) { localized("Account changed.") }
        val res = repo.createResource(
            deferUpload = true,
            filename = filename,
            mimeType = mimeType,
            contentUri = PlatformUri(fileUrlString),
        )
        return (res as? ApiResult.Success)?.data
    }

    fun previewContent(markdown: String): IosMemoPreview {
        val (text, truncated) = extractPreviewContent(markdown)
        return IosMemoPreview(text, truncated)
    }

    fun mergeSpaceConflict(base: String?, local: String, remote: String): ThreeWayMergeResult =
        SpaceMemoConflictMerger.merge(base, local, remote)

    fun resolveSpaceConflict(
        mergeResult: ThreeWayMergeResult,
        choices: Map<Int, HunkChoice>,
    ): String = mergeResult.resolve(choices, HunkChoice.BOTH_REMOTE_FIRST)
}

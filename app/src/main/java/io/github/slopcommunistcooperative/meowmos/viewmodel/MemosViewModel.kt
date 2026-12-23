package io.github.slopcommunistcooperative.meowmos.viewmodel

import androidx.datastore.core.DataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.getOrNull
import io.github.slopcommunistcooperative.meowmos.data.model.suspendOnSuccess
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport
import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.DailyUsageStat
import io.github.slopcommunistcooperative.meowmos.data.model.HomeFeedSelection
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoRepresentable
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.ResolvedHomeFeed
import io.github.slopcommunistcooperative.meowmos.data.model.Resource
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.model.SyncStatus
import io.github.slopcommunistcooperative.meowmos.data.model.UserSettings
import io.github.slopcommunistcooperative.meowmos.data.model.resolveHomeFeed
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.WidgetRefresher
import io.github.slopcommunistcooperative.meowmos.data.repository.MemosV1Repository
import io.github.slopcommunistcooperative.meowmos.data.repository.RemoteRepository
import io.github.slopcommunistcooperative.meowmos.data.repository.SyncingRepository
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoSpaceCache
import io.github.slopcommunistcooperative.meowmos.ext.getErrorMessage
import io.github.slopcommunistcooperative.meowmos.ext.updateUserSettings
import io.github.slopcommunistcooperative.meowmos.util.extractCustomTags
import timber.log.Timber
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

internal data class SpaceTimeline(
    val accountKey: String,
    val space: String,
    val response: ApiResult<List<Memo>>? = null,
)

internal data class PendingConflictDraft(
    val identifier: String,
    val content: String,
    val visibility: MemoVisibility,
    val pinned: Boolean,
)

internal fun spaceMemoIdentifier(remoteId: String): String = "space:$remoteId"
internal fun isSpaceMemoIdentifier(identifier: String?): Boolean = identifier?.startsWith("space:") == true
internal fun remoteIdFromSpaceMemoIdentifier(identifier: String): String = identifier.removePrefix("space:")

@HiltViewModel
class MemosViewModel @Inject constructor(
    private val memoService: MemoService,
    private val accountService: AccountService,
    private val settingsDataStore: DataStore<Settings>,
    private val widgetRefresher: WidgetRefresher,
    private val strings: AppStrings,
) : ViewModel() {

    private val _memos = MutableStateFlow<List<MemoEntity>>(emptyList())
    val memos: StateFlow<List<MemoEntity>> = _memos.asStateFlow()

    val tags: StateFlow<List<String>> = _memos
        .map { list ->
            list.asSequence()
                .flatMap { extractCustomTags(it.content).asSequence() }
                .filter { it.isNotBlank() }
                .toSortedSet()
                .toList()
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    val matrix: StateFlow<List<DailyUsageStat>> = _memos
        .map { calculateMatrix(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, DailyUsageStat.initialMatrix)

    val host: StateFlow<String?> =
        accountService.currentAccount
            .map { it?.getAccountInfo()?.host }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val syncStatus: StateFlow<SyncStatus> =
        memoService.syncStatus.stateIn(viewModelScope, SharingStarted.Eagerly, SyncStatus())

    private val initialLoad = MutableStateFlow(false)
    internal val initialLoadComplete = initialLoad.asStateFlow()
    private val _initialSyncCompletedFor = MutableStateFlow<String?>(null)
    internal val initialSyncCompletedFor: StateFlow<String?> = _initialSyncCompletedFor.asStateFlow()
    private val _commentRevisions = MutableStateFlow<Map<Pair<String, String>, Int>>(emptyMap())
    internal val commentRevisions: StateFlow<Map<Pair<String, String>, Int>> = _commentRevisions.asStateFlow()
    internal val commentPreviews = CommentPreviewCache { accountKey, parent ->
        listMemoComments(accountKey, parent, COMMENT_PREVIEW_SIZE, null)
    }
    internal data class AccountFeedState(
        val accountKey: String,
        val selection: HomeFeedSelection?,
        val lastMemoSpace: MemoSpace?,
        val spacesConfirmedFromServer: Boolean = false,
    )

    private val _spaces = MutableStateFlow<Pair<String, List<MemoSpace>>?>(null)
    internal val spacesState: StateFlow<Pair<String, List<MemoSpace>>?> = _spaces.asStateFlow()
    private val _homeFeedState = MutableStateFlow<AccountFeedState?>(null)
    internal val homeFeedStateFlow: StateFlow<AccountFeedState?> = _homeFeedState.asStateFlow()
    private val spaceCache = MemoSpaceCache(settingsDataStore) { accountKey ->
        (commentRepository(accountKey) as? MemosV1Repository)?.listSpaces()?.getOrNull()
    }
    private val _spaceTimeline = MutableStateFlow<SpaceTimeline?>(null)
    internal val spaceTimeline: StateFlow<SpaceTimeline?> = _spaceTimeline.asStateFlow()
    private var activeSpaceTimelineRequest: SpaceTimeline? = null
    private val selectedSpaceFlow = MutableStateFlow<Pair<String, String>?>(null)
    private val _cachedSpaceEntities = MutableStateFlow<List<SpaceMemoEntity>>(emptyList())
    internal val cachedSpaceEntities: StateFlow<List<SpaceMemoEntity>> = _cachedSpaceEntities.asStateFlow()
    private val _pendingConflictDraft = MutableStateFlow<PendingConflictDraft?>(null)
    internal val pendingConflictDraft: StateFlow<PendingConflictDraft?> = _pendingConflictDraft.asStateFlow()

    internal fun setPendingConflictDraft(draft: PendingConflictDraft?) {
        _pendingConflictDraft.value = draft
    }

    internal fun consumePendingConflictDraft(identifier: String): PendingConflictDraft? {
        val draft = _pendingConflictDraft.value?.takeIf { it.identifier == identifier } ?: return null
        _pendingConflictDraft.value = null
        return draft
    }

    internal fun spaceMemoEntity(accountKey: String?, remoteId: String?): SpaceMemoEntity? {
        if (accountKey == null || remoteId == null) return null
        return _cachedSpaceEntities.value.firstOrNull { it.accountKey == accountKey && it.remoteId == remoteId }
    }

    internal suspend fun loadSpaceMemoEntity(identifier: String): SpaceMemoEntity? = withContext(viewModelScope.coroutineContext) {
        if (!isSpaceMemoIdentifier(identifier)) return@withContext null
        val remoteId = remoteIdFromSpaceMemoIdentifier(identifier)
        (memoService.getRepository() as? SyncingRepository)?.getSpaceMemo(remoteId)
    }

    internal fun isHomeFeedReady(accountKey: String?): Boolean =
        accountKey == null || _homeFeedState.value?.accountKey == accountKey

    internal fun resolvedHomeFeed(accountKey: String?, remoteAccount: Boolean): ResolvedHomeFeed {
        val state = _homeFeedState.value?.takeIf { it.accountKey == accountKey }
        return resolveHomeFeed(
            remoteAccount = remoteAccount,
            availableSpaces = availableSpaces(accountKey),
            selection = state?.selection,
            lastMemoSpace = state?.lastMemoSpace,
            spacesConfirmedFromServer = state?.spacesConfirmedFromServer == true,
        )
    }

    internal fun selectHomeFeed(accountKey: String, selection: HomeFeedSelection) {
        val current = _homeFeedState.value?.takeIf { it.accountKey == accountKey }
        _homeFeedState.value = current?.copy(selection = selection)
            ?: AccountFeedState(accountKey = accountKey, selection = selection, lastMemoSpace = null)
        viewModelScope.launch {
            try {
                settingsDataStore.updateUserSettings(accountKey) { it.copy(lastHomeFeed = selection) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Could not persist home feed selection")
            }
        }
    }

    internal fun availableSpaces(accountKey: String?): List<MemoSpace> =
        _spaces.value?.takeIf { it.first == accountKey }?.second.orEmpty()

    fun spaceTitle(spaceName: String?): String? =
        _spaces.value?.second?.firstOrNull { it.name == spaceName }?.title?.takeIf { it.isNotBlank() }

    internal suspend fun spacesForEditor(accountKey: String): List<MemoSpace>? =
        _spaces.value?.takeIf { it.first == accountKey }?.second ?: spaceCache.forEditor(accountKey)

    internal suspend fun refreshSpaces(accountKey: String) {
        val available = spaceCache.refresh(accountKey) ?: return
        coroutineContext.ensureActive()
        if (accountService.currentAccount.first()?.accountKey() == accountKey) {
            _spaces.value = accountKey to available
            val current = _homeFeedState.value?.takeIf { it.accountKey == accountKey }
            if (current != null) {
                val updated = current.copy(spacesConfirmedFromServer = true)
                val resolved = resolveHomeFeed(
                    remoteAccount = true,
                    availableSpaces = available,
                    selection = updated.selection,
                    lastMemoSpace = updated.lastMemoSpace,
                    spacesConfirmedFromServer = true,
                )
                if (resolved.staleSpaceConfirmedRemoved) {
                    val fallback = resolved.fallbackSelection
                    _homeFeedState.value = updated.copy(selection = fallback)
                    try {
                        settingsDataStore.updateUserSettings(accountKey) { it.copy(lastHomeFeed = fallback) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Timber.w(error, "Could not update stale home feed selection")
                    }
                } else {
                    _homeFeedState.value = updated
                }
            }
        }
    }

    internal suspend fun loadSpaceTimeline(accountKey: String, space: MemoSpace) {
        selectedSpaceFlow.value = accountKey to space.name
        val previous = _spaceTimeline.value?.takeIf { it.accountKey == accountKey && it.space == space.name }
        val request = SpaceTimeline(accountKey, space.name, previous?.response?.takeIf { it is ApiResult.Success })
        activeSpaceTimelineRequest = request
        _spaceTimeline.value = request
        val syncingRepo = memoService.getRepository() as? SyncingRepository
        val response: ApiResult<List<Memo>> = if (syncingRepo != null) {
            when (val synced = memoService.syncSpace(syncingRepo, space)) {
                is ApiResult.Success -> ApiResult.Success(
                    _cachedSpaceEntities.value.filter { it.accountKey == accountKey && it.space == space.name }.map { it.toMemo() }
                )
                is ApiResult.Failure.Error -> synced
                is ApiResult.Failure.Exception -> synced
            }
        } else {
            val repository = commentRepository(accountKey) as? MemosV1Repository
            repository?.listSpaceMemos(space)
                ?: ApiResult.Failure.Exception(KubusException.notLogin)
        }
        coroutineContext.ensureActive()
        if (activeSpaceTimelineRequest === request) {
            val completed = request.copy(response = response)
            activeSpaceTimelineRequest = completed
            _spaceTimeline.value = completed
        }
    }

    internal fun findSpaceMemo(accountKey: String?, identifier: String): Memo? {
        if (accountKey == null || !isSpaceMemoIdentifier(identifier)) return null
        val remoteId = remoteIdFromSpaceMemoIdentifier(identifier)
        _cachedSpaceEntities.value.firstOrNull { it.accountKey == accountKey && it.remoteId == remoteId }
            ?.let { return it.toMemo() }
        return _spaceTimeline.value?.takeIf { it.accountKey == accountKey }?.response?.getOrNull()
            ?.firstOrNull { spaceMemoIdentifier(it.remoteId) == identifier }
    }

    internal suspend fun updateSpaceMemo(
        remoteId: String,
        content: String? = null,
        visibility: MemoVisibility? = null,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        location: MemoLocationChange? = null,
        space: String? = null,
        resources: List<Resource>? = null,
        original: SpaceMemoEntity? = null,
    ): ApiResult<SpaceMemoEntity> = withContext(viewModelScope.coroutineContext) {
        val repo = memoService.getRepository() as? SyncingRepository
            ?: return@withContext ApiResult.Failure.Exception(KubusException.notLogin)
        repo.updateSpaceMemo(
            remoteId = remoteId,
            content = content,
            visibility = visibility,
            pinned = pinned,
            archived = archived,
            location = location,
            space = space,
            resources = resources,
            original = original,
        )
    }

    internal suspend fun updateSpaceMemoPinned(remoteId: String, pinned: Boolean): ApiResult<SpaceMemoEntity> =
        updateSpaceMemo(remoteId = remoteId, pinned = pinned)

    internal suspend fun archiveSpaceMemo(remoteId: String): ApiResult<SpaceMemoEntity> =
        updateSpaceMemo(remoteId = remoteId, archived = true)

    internal suspend fun deleteSpaceMemo(remoteId: String): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        val repo = memoService.getRepository() as? SyncingRepository
            ?: return@withContext ApiResult.Failure.Exception(KubusException.notLogin)
        repo.deleteSpaceMemo(remoteId)
    }

    internal suspend fun resolveSpaceMemoConflict(
        remoteId: String,
        resolvedContent: String,
        visibility: MemoVisibility? = null,
        pinned: Boolean? = null,
    ): ApiResult<SpaceMemoEntity> = withContext(viewModelScope.coroutineContext) {
        val repo = memoService.getRepository() as? SyncingRepository
            ?: return@withContext ApiResult.Failure.Exception(KubusException.notLogin)
        repo.resolveSpaceMemoConflict(remoteId, resolvedContent, visibility, pinned)
    }

    internal suspend fun updateMemoComment(
        accountKey: String,
        parent: String,
        commentRemoteId: String,
        content: String,
    ): ApiResult<Memo> = withContext(viewModelScope.coroutineContext) {
        val repository = commentRepository(accountKey)
            ?: return@withContext ApiResult.Failure.Exception(KubusException.notLogin)
        repository.updateMemo(commentRemoteId, content = content).suspendOnSuccess {
            commentPreviews.invalidate(accountKey, parent)
            bumpCommentRevision(accountKey, parent)
        }
    }

    internal suspend fun deleteMemoComment(
        accountKey: String,
        parent: String,
        commentRemoteId: String,
    ): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        val repository = commentRepository(accountKey)
            ?: return@withContext ApiResult.Failure.Exception(KubusException.notLogin)
        repository.deleteMemo(commentRemoteId).suspendOnSuccess {
            commentPreviews.invalidate(accountKey, parent)
            bumpCommentRevision(accountKey, parent)
        }
    }

    private fun bumpCommentRevision(accountKey: String, parent: String) {
        _commentRevisions.update { map ->
            val key = accountKey to parent
            map + (key to ((map[key] ?: 0) + 1))
        }
    }

    internal fun commentRevision(accountKey: String, parent: String): Int =
        _commentRevisions.value[accountKey to parent] ?: 0

    internal fun commentSettings(accountKey: String) = settingsDataStore.data
        .map { settings -> settings.usersList.firstOrNull { it.accountKey == accountKey }?.settings ?: UserSettings() }
        .distinctUntilChanged()

    internal fun rememberCommentVisibility(accountKey: String, visibility: MemoVisibility) {
        viewModelScope.launch {
            try {
                settingsDataStore.updateUserSettings(accountKey) { it.copy(lastCommentVisibility = visibility) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Could not remember comment visibility")
            }
        }
    }

    internal suspend fun listMemoComments(
        accountKey: String,
        parent: String,
        pageSize: Int,
        pageToken: String?,
    ): ApiResult<Pair<List<Memo>, String?>> {
        val repository = commentRepository(accountKey)
            ?: return ApiResult.Failure.Exception(KubusException.notLogin)
        return repository.listComments(parent, pageSize, pageToken)
    }

    internal suspend fun postMemoComment(
        accountKey: String,
        parent: String,
        content: String,
        visibility: MemoVisibility,
        space: String?,
    ): ApiResult<Memo> = withContext(viewModelScope.coroutineContext) {
        val repository = commentRepository(accountKey)
            ?: return@withContext ApiResult.Failure.Exception(KubusException.notLogin)
        repository.createComment(parent, content, visibility, space).suspendOnSuccess {
            commentPreviews.invalidate(accountKey, parent)
            bumpCommentRevision(accountKey, parent)
        }
    }

    private suspend fun commentRepository(accountKey: String): RemoteRepository? =
        accountService.getRemoteRepository()?.takeIf { it.accountKey == accountKey }

    init {
        viewModelScope.launch {
            try {
                loadMemosSnapshot()
            } finally {
                initialLoad.value = true
            }

            memoService.syncStatus
                .map { it.syncing }
                .distinctUntilChanged()
                .collectLatest { syncing ->
                    if (syncing) {
                        return@collectLatest
                    }
                    memoService.memos.collectLatest { latestMemos ->
                        applyMemos(latestMemos)
                    }
                }
        }

        viewModelScope.launch {
            accountService.currentAccount
                .map { it?.accountKey() }
                .distinctUntilChanged()
                .collectLatest { accountKey ->
                    commentPreviews.clear()
                    _spaces.value = null
                    _homeFeedState.value = null
                    activeSpaceTimelineRequest = null
                    _spaceTimeline.value = null
                    selectedSpaceFlow.value = null
                    _cachedSpaceEntities.value = emptyList()
                    _pendingConflictDraft.value = null
                    if (accountKey != null) {
                        val userSettings = settingsDataStore.data.first()
                            .usersList.firstOrNull { it.accountKey == accountKey }?.settings
                        _spaces.value = userSettings?.cachedMemoSpaces?.let { accountKey to it }
                        _homeFeedState.value = AccountFeedState(
                            accountKey = accountKey,
                            selection = userSettings?.lastHomeFeed,
                            lastMemoSpace = userSettings?.lastMemoSpace,
                            spacesConfirmedFromServer = false,
                        )
                        refreshSpaces(accountKey)
                    }
                }
        }

        viewModelScope.launch {
            selectedSpaceFlow.collectLatest { selection ->
                if (selection == null) {
                    _cachedSpaceEntities.value = emptyList()
                    return@collectLatest
                }
                val (accountKey, spaceName) = selection
                val repo = memoService.getRepository() as? SyncingRepository
                if (repo == null) {
                    _cachedSpaceEntities.value = emptyList()
                    return@collectLatest
                }
                repo.observeSpaceMemos(spaceName).collectLatest { entities ->
                    if (selectedSpaceFlow.value == accountKey to spaceName) {
                        _cachedSpaceEntities.value = entities
                    }
                }
            }
        }

        viewModelScope.launch {
            accountService.currentAccount
                .map { it?.accountKey() }
                .distinctUntilChanged()
                .collectLatest { accountKey ->
                    _initialSyncCompletedFor.value = null
                    if (accountKey != null) {
                        try {
                            syncMemosAutomatically()
                        } finally {
                            _initialSyncCompletedFor.value = accountKey
                        }
                    }
                }
        }
    }

    private suspend fun loadMemosSnapshot() {
        when (val response = memoService.getRepository().listMemos()) {
            is ApiResult.Success -> {
                applyMemos(response.data)
            }
            else -> {
                _errorMessage.value = response.getErrorMessage()
            }
        }
    }

    suspend fun refreshLocalSnapshot() = withContext(viewModelScope.coroutineContext) {
        loadMemosSnapshot()
    }

    suspend fun awaitInitialLoad() {
        initialLoad.first { it }
    }

    private fun applyMemos(latestMemos: List<MemoEntity>) {
        _memos.value = latestMemos
        _errorMessage.value = null
    }

    suspend fun loadMemos(syncAfterLoad: Boolean = true) = withContext(viewModelScope.coroutineContext) {
        if (syncAfterLoad) syncMemosAutomatically()
    }

    private suspend fun syncMemosAutomatically() {
        val syncResult = memoService.sync(false)
        if (syncResult is ApiResult.Success) {
            if (syncResult.data == MemoService.SyncMode.FULL) widgetRefresher.refresh()
        } else if (!syncResult.isAccessTokenInvalidFailure()) {
            _errorMessage.value = syncResult.getErrorMessage()
        }
    }

    suspend fun refreshMemos(allowHigherV1Version: String? = null): ManualSyncResult = withContext(viewModelScope.coroutineContext) {
        when (val compatibility = accountService.checkCurrentAccountSyncCompatibility(
            isAutomatic = false,
            allowHigherV1Version = allowHigherV1Version
        )) {
            is AccountService.SyncCompatibility.Blocked -> {
                return@withContext ManualSyncResult.Blocked(
                    compatibility.message ?: MemosVersionSupport.supportedVersionsMessage(strings)
                )
            }
            is AccountService.SyncCompatibility.RequiresConfirmation -> {
                return@withContext ManualSyncResult.RequiresConfirmation(
                    version = compatibility.version,
                    message = compatibility.message
                )
            }
            AccountService.SyncCompatibility.Allowed -> Unit
        }

        val syncResult = memoService.sync(true)
        if (syncResult is ApiResult.Success) {
            if (allowHigherV1Version != null) {
                accountService.rememberAcceptedUnsupportedSyncVersion(allowHigherV1Version)
            }
            commentPreviews.clear()
            widgetRefresher.refresh()
        } else {
            val message = syncResult.getErrorMessage()
            _errorMessage.value = message
            return@withContext ManualSyncResult.Failed(message)
        }
        ManualSyncResult.Completed
    }

    private fun ApiResult<*>.isAccessTokenInvalidFailure(): Boolean {
        return this is ApiResult.Failure.Exception && this.throwable == KubusException.accessTokenInvalid
    }

    suspend fun updateMemoPinned(memoIdentifier: String, pinned: Boolean) = withContext(viewModelScope.coroutineContext) {
        memoService.getRepository().updateMemo(memoIdentifier, pinned = pinned).suspendOnSuccess {
            updateMemo(data)
            // Update widgets after pinning/unpinning a memo
            widgetRefresher.refresh()
        }
    }

    /** Applies a checkbox tap to the text it was shown in, never to a version the user has not seen. */
    internal suspend fun setMemoCheckbox(memo: MemoRepresentable, start: Int, end: Int, checked: Boolean) = withContext(viewModelScope.coroutineContext) {
        val content = setCheckbox(memo.content, start, end, checked) ?: return@withContext
        val repository = memoService.getRepository()
        when (memo) {
            is MemoEntity -> {
                val current = repository.getMemo(memo.identifier)
                val saved = if (current?.content == memo.content) {
                    repository.updateMemo(memo.identifier, content, original = current).getOrNull()
                } else null
                if (saved != null) {
                    updateMemo(saved)
                    widgetRefresher.refresh()
                } else {
                    // It changed since it was drawn; show the current text instead.
                    loadMemosSnapshot()
                }
            }
            is Memo -> {
                val spaces = repository as? SyncingRepository ?: return@withContext
                val current = spaces.getSpaceMemo(memo.remoteId) ?: return@withContext
                // The shown text is the starting point; a newer cached text is merged with the tap.
                spaces.updateSpaceMemo(memo.remoteId, content = content, original = current.copy(content = memo.content))
            }
        }
    }

    suspend fun archiveMemo(memoIdentifier: String) = withContext(viewModelScope.coroutineContext) {
        memoService.getRepository().archiveMemo(memoIdentifier).suspendOnSuccess {
            _memos.update { list -> list.filterNot { it.identifier == memoIdentifier } }
            // Update widgets after archiving a memo
            widgetRefresher.refresh()
        }
    }

    suspend fun deleteMemo(memoIdentifier: String) = withContext(viewModelScope.coroutineContext) {
        memoService.getRepository().deleteMemo(memoIdentifier).suspendOnSuccess {
            _memos.update { list -> list.filterNot { it.identifier == memoIdentifier } }
            // Update widgets after deleting a memo
            widgetRefresher.refresh()
        }
    }

    suspend fun cacheResourceFile(resourceIdentifier: String, downloadedUri: PlatformUri): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        memoService.getRepository().cacheResourceFile(resourceIdentifier, downloadedUri)
    }

    suspend fun getResourceById(resourceIdentifier: String): ResourceEntity? = withContext(viewModelScope.coroutineContext) {
        when (val response = memoService.getRepository().listResources()) {
            is ApiResult.Success -> response.data.firstOrNull { it.identifier == resourceIdentifier }
            else -> null
        }
    }

    private fun updateMemo(memo: MemoEntity) {
        _memos.update { list ->
            val index = list.indexOfFirst { it.identifier == memo.identifier }
            if (index != -1) {
                list.toMutableList().apply { set(index, memo) }
            } else {
                list
            }
        }
    }

    private fun calculateMatrix(memos: List<MemoEntity>): List<DailyUsageStat> {
        val timeZone = TimeZone.currentSystemDefault()
        val countMap = HashMap<LocalDate, Int>()

        for (memo in memos) {
            val date = memo.date.toLocalDateTime(timeZone).date
            countMap[date] = (countMap[date] ?: 0) + 1
        }

        return DailyUsageStat.initialMatrix.map {
            it.copy(count = countMap[it.date] ?: 0)
        }
    }
}

sealed class ManualSyncResult {
    object Completed : ManualSyncResult()
    data class Blocked(val message: String) : ManualSyncResult()
    data class RequiresConfirmation(val version: String, val message: String) : ManualSyncResult()
    data class Failed(val message: String) : ManualSyncResult()
}

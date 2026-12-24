package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.getErrorMessage
import io.github.slopcommunistcooperative.meowmos.data.model.getOrNull
import io.github.slopcommunistcooperative.meowmos.data.model.mapSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import io.github.slopcommunistcooperative.meowmos.data.local.dao.MemoDao
import io.github.slopcommunistcooperative.meowmos.data.local.dao.SavedMemo
import io.github.slopcommunistcooperative.meowmos.data.local.dao.SpaceMemoDao
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoWithResources
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoField
import io.github.slopcommunistcooperative.meowmos.data.local.entity.encodeSpaceResources
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoCapabilities
import io.github.slopcommunistcooperative.meowmos.data.model.MemoManagementAction
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoPermissions
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.Resource
import io.github.slopcommunistcooperative.meowmos.data.model.SyncStatus
import io.github.slopcommunistcooperative.meowmos.data.model.User
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.DefaultAppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformFileStorage
import io.github.slopcommunistcooperative.meowmos.util.extractCustomTags
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

class SyncingRepository(
    private val memoDao: MemoDao,
    private val fileStorage: PlatformFileStorage,
    private val remoteRepository: RemoteRepository,
    private val account: Account,
    deferredPushDelayMillis: Long = 2000,
    private val spaceMemoDao: SpaceMemoDao? = null,
    private val strings: AppStrings = DefaultAppStrings,
    private val onUserSynced: suspend (User) -> Unit = {},
) : AbstractMemoRepository() {
    private data class UploadedResourcesResult(
        val remoteResourceIds: List<String>,
        val failedUploads: Int
    )

    internal override val accountKey = account.accountKey()
    private var currentUser: User = account.toUser()
    private val operationMutex = Mutex()
    private val operationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deferredPushes = DeferredPushScheduler(operationScope, deferredPushDelayMillis) { identifier ->
        if (memoDao.getMemoById(identifier, accountKey)?.needsSync == true) {
            enqueuePushMemo(identifier)
        }
    }
    private var pendingDetailedSyncError: String? = null

    // Set for one background sync: memos with files still to upload wait. Guarded by operationMutex.
    private var holdAttachments = false

    private class SentMemo(val memo: MemoEntity, val resourceIds: List<String>)

    // Pushes whose answer has not arrived, by local identifier. Guarded by operationMutex.
    private val unansweredPushes = mutableMapOf<String, SentMemo>()
    private val _syncStatus = MutableStateFlow(SyncStatus())
    override val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    init {
        operationScope.launch {
            refreshUnsyncedCount()
        }
    }

    override fun observeMemos(): Flow<List<MemoEntity>> {
        return memoDao.observeAllMemos(accountKey).map { memos ->
            memos.map { it.toMemoEntity() }
        }
    }

    override suspend fun listMemos(): ApiResult<List<MemoEntity>> {
        return try {
            val memos = memoDao.getAllMemos(accountKey).map { withResources(it) }
            ApiResult.Success(memos)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun getMemo(identifier: String): MemoEntity? {
        return memoDao.getMemoById(identifier, accountKey)?.let { withResources(it) }
    }

    override suspend fun listArchivedMemos(): ApiResult<List<MemoEntity>> {
        return try {
            val memos = memoDao.getArchivedMemos(accountKey)
                .filterNot { it.isDeleted }
                .map { withResources(it) }
            ApiResult.Success(memos)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun createMemo(
        content: String,
        visibility: MemoVisibility,
        resources: List<ResourceEntity>,
        tags: List<String>?,
        deferPush: Boolean,
        location: MemoLocation?,
        space: String?,
        draftIdentifier: String?,
    ): ApiResult<MemoEntity> {
        return try {
            val now = Clock.System.now()
            val localMemo = MemoEntity(
                identifier = draftIdentifier ?: Uuid.random().toString(),
                remoteId = null,
                accountKey = accountKey,
                content = content,
                location = location,
                space = space?.ifEmpty { null },
                date = now,
                visibility = visibility,
                pinned = false,
                archived = false,
                needsSync = true,
                isDeleted = false,
                lastModified = now,
                lastSyncedAt = null
            )
            val saved = checkNotNull(memoDao.saveMemoWithResources(localMemo, resources, append = true))
            afterSave(saved, deferPush)
            ApiResult.Success(saved.memo)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun updateMemo(
        identifier: String,
        content: String?,
        resources: List<ResourceEntity>?,
        visibility: MemoVisibility?,
        tags: List<String>?,
        pinned: Boolean?,
        deferPush: Boolean,
        location: MemoLocationChange?,
        space: String?,
        appendResources: Boolean,
        original: MemoEntity?,
    ): ApiResult<MemoEntity> {
        return try {
            var saved: SavedMemo?
            // Compare-and-set so a push reconcile landing between the read and the write (it records
            // remoteId) is not overwritten with the stale copy, which would re-create the memo remotely.
            do {
                val existingMemo = memoDao.getMemoById(identifier, accountKey)
                    ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))

                val updatedMemo = existingMemo.copy(
                    content = content ?: existingMemo.content,
                    location = if (location != null) location.value else existingMemo.location,
                    // Empty marks an explicit unassignment until the server acknowledges it.
                    space = space?.takeUnless { it.isEmpty() && existingMemo.space == null } ?: existingMemo.space,
                    visibility = visibility ?: existingMemo.visibility,
                    pinned = pinned ?: existingMemo.pinned,
                    needsSync = true,
                    isDeleted = false,
                    lastModified = nextLastModified(existingMemo)
                )
                saved = memoDao.saveMemoWithResources(updatedMemo, resources, appendResources, existingMemo.lastModified, original)
                if (saved == null && original != null) return ApiResult.Failure.Error(409, strings.memoChanged)
            } while (saved == null)
            afterSave(saved, deferPush)
            ApiResult.Success(saved.memo)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    private suspend fun afterSave(saved: SavedMemo, deferPush: Boolean) {
        saved.removed.forEach { runCatching { deleteLocalFile(it) } }
        if (deferPush) deferredPushes.schedule(saved.memo.identifier) else enqueuePushMemo(saved.memo.identifier)
        // The write has committed. A failed badge refresh must not make the editor post it again.
        runCatching { refreshUnsyncedCount() }.onFailure { setSyncError(it.message ?: strings.syncMemoFailed) }
    }

    /** Compare-and-set, so a push recording the remote link at the same time is never undone. */
    private suspend fun modifyMemo(identifier: String, change: (MemoEntity) -> MemoEntity): MemoEntity? {
        while (true) {
            val current = memoDao.getMemoById(identifier, accountKey) ?: return null
            val changed = change(current).copy(needsSync = true, lastModified = nextLastModified(current))
            if (memoDao.replaceMemo(current, changed)) return changed
        }
    }

    override suspend fun flushPendingPush(identifier: String) {
        deferredPushes.flush(identifier)
    }

    override suspend fun deleteMemo(identifier: String): ApiResult<Unit> {
        return try {
            modifyMemo(identifier) { it.copy(isDeleted = true) }
                ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))
            refreshUnsyncedCount()
            deferredPushes.cancel(identifier)
            enqueuePushMemo(identifier)
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun archiveMemo(identifier: String): ApiResult<Unit> {
        return try {
            modifyMemo(identifier) { it.copy(archived = true) }
                ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))
            refreshUnsyncedCount()
            enqueuePushMemo(identifier)
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun restoreMemo(identifier: String): ApiResult<Unit> {
        return try {
            modifyMemo(identifier) { it.copy(archived = false) }
                ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))
            refreshUnsyncedCount()
            enqueuePushMemo(identifier)
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun listTags(): ApiResult<List<String>> {
        return try {
            val tags = memoDao.getAllMemos(accountKey)
                .asSequence()
                .flatMap { extractCustomTags(it.content).asSequence() }
                .filter { it.isNotBlank() }
                .toSet()
                .sorted()
            ApiResult.Success(tags)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun listResources(): ApiResult<List<ResourceEntity>> {
        return try {
            val resources = memoDao.getAllResources(accountKey)
            ApiResult.Success(resources)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun createResource(
        filename: String,
        mimeType: String?,
        contentUri: PlatformUri,
        memoIdentifier: String?,
        deferUpload: Boolean,
    ): ApiResult<ResourceEntity> {
        return try {
            val uri = fileStorage.saveFromUri(
                accountKey = accountKey,
                sourceUri = contentUri,
                filename = Uuid.random().toString() + "_" + filename
            )
            val resource = ResourceEntity(
                identifier = Uuid.random().toString(),
                remoteId = null,
                accountKey = accountKey,
                date = Clock.System.now(),
                filename = filename,
                uri = uri.value,
                localUri = uri.value,
                mimeType = mimeType,
                memoId = memoIdentifier
            )
            memoDao.insertResource(resource)
            if (!memoIdentifier.isNullOrBlank()) {
                modifyMemo(memoIdentifier) { it }
                enqueuePushMemo(memoIdentifier)
            } else if (!deferUpload) {
                enqueuePushResource(resource.identifier)
            }
            refreshUnsyncedCount()
            ApiResult.Success(resource)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun deleteResource(identifier: String): ApiResult<Unit> {
        return try {
            val resource = memoDao.getResourceById(identifier, accountKey)
                ?: return ApiResult.Failure.Exception(Exception(strings.resourceNotFound))

            val memoId = resource.memoId
            deleteLocalFile(resource)
            memoDao.deleteResource(resource)

            if (!memoId.isNullOrBlank()) {
                modifyMemo(memoId) { it }
            }

            resource.remoteId?.let { remoteId ->
                enqueueDeleteRemoteResource(remoteId)
            }
            if (!memoId.isNullOrBlank()) {
                enqueuePushMemo(memoId)
            }
            refreshUnsyncedCount()
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun cacheResourceFile(identifier: String, downloadedUri: PlatformUri): ApiResult<Unit> {
        return try {
            val resource = memoDao.getResourceById(identifier, accountKey)
                ?: return ApiResult.Failure.Exception(Exception(strings.resourceNotFound))
            val existingLocal = existingLocalUri(resource)
            if (existingLocal != null) {
                return ApiResult.Success(Unit)
            }

            if (!downloadedUri.value.startsWith("file:")) {
                return ApiResult.Failure.Exception(Exception(strings.invalidDownloadedFile))
            }
            if (!fileStorage.fileExists(downloadedUri)) {
                return ApiResult.Failure.Exception(Exception(strings.downloadedFileNotExist))
            }
            val bytes = fileStorage.readBytes(downloadedUri)
                ?: return ApiResult.Failure.Exception(Exception(strings.downloadedFileNotExist))

            val canonical = fileStorage.saveBytes(
                accountKey = accountKey,
                content = bytes,
                filename = "${resource.identifier}_${resource.filename}"
            ).value

            resource.localUri?.takeIf { it != canonical }?.let { oldLocal ->
                if (oldLocal.startsWith("file:")) {
                    fileStorage.deleteFile(PlatformUri(oldLocal))
                }
            }

            val updatedUri = if (resource.remoteId == null && resource.uri.startsWith("file:")) {
                canonical
            } else {
                resource.uri
            }
            memoDao.insertResource(
                resource.copy(
                    uri = updatedUri,
                    localUri = canonical
                )
            )
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun getCurrentUser(): ApiResult<User> {
        return ApiResult.Success(currentUser)
    }

    // Both the caller and the account session can cancel the request. Closing the session
    // also cancels operations queued on the mutex and lets account cleanup await all writes.
    private suspend fun <T> sessionOperation(block: suspend () -> T): T {
        val operation = operationScope.async { operationMutex.withLock { block() } }
        return try {
            operation.await()
        } finally {
            operation.cancel()
        }
    }

    suspend fun refreshCurrentUser(): ApiResult<Unit> = sessionOperation {
        refreshCurrentUserFromRemoteStrict()
    }

    override suspend fun sync(): ApiResult<Unit> = sync(uploadAttachments = true, reportErrors = true)

    /**
     * Nobody is watching, so a failure is only returned, not shown. Without [uploadAttachments],
     * memos with files still to upload stay pending as a whole.
     */
    suspend fun syncInBackground(uploadAttachments: Boolean): ApiResult<Unit> =
        sync(uploadAttachments, reportErrors = false)

    private suspend fun sync(uploadAttachments: Boolean, reportErrors: Boolean): ApiResult<Unit> {
        return sessionOperation {
            setSyncing(true)
            pendingDetailedSyncError = null
            holdAttachments = !uploadAttachments
            try {
                val result = syncInternal()
                if (result is ApiResult.Success) {
                    setSyncError(null)
                } else if (reportErrors) {
                    setSyncError(result.getErrorMessage(strings))
                }
                refreshUnsyncedCount()
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val failure = ApiResult.Failure.Exception(e)
                if (reportErrors) setSyncError(failure.getErrorMessage(strings))
                refreshUnsyncedCount()
                failure
            } finally {
                holdAttachments = false
                setSyncing(false)
            }
        }
    }

    /** Parse the same remote responses without publishing a user, writing rows or draining the queue. */
    suspend fun probeSync(space: MemoSpace? = null): ApiResult<Unit> = sessionOperation {
        try {
            if (space != null) {
                val remote = remoteRepository as? MemosV1Repository
                    ?: return@sessionOperation ApiResult.exception(KubusException.notLogin)
                return@sessionOperation remote.listSpaceMemos(space).mapSuccess {}
            }
            val user = remoteRepository.getCurrentUser()
            if (user is ApiResult.Failure) return@sessionOperation user
            readRemoteMemos().mapSuccess {}
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiResult.exception(e)
        }
    }

    private suspend fun readRemoteMemos(): ApiResult<List<Memo>> {
        val remoteNormal = when (val result = remoteRepository.listMemos()) {
            is ApiResult.Success -> result.data
            is ApiResult.Failure -> return result
        }
        currentCoroutineContext().ensureActive()
        val remoteArchived = remoteRepository.listArchivedMemos()
        currentCoroutineContext().ensureActive()
        return remoteArchived.mapSuccess { remoteNormal + this }
    }

    private suspend fun syncInternal(): ApiResult<Unit> {
        val currentUserSync = refreshCurrentUserFromRemoteStrict()
        if (currentUserSync !is ApiResult.Success) return currentUserSync
        val remoteMemos = when (val result = readRemoteMemos()) {
            is ApiResult.Success -> result.data
            is ApiResult.Failure -> return result
        }
        val remoteById = remoteMemos.associateBy { remoteMemoId(it) }
        refreshUnsyncedCount()
        if (_syncStatus.value.unsyncedCount > 0) setSyncing(true, uploading = true)

        var hadErrors = false
        var firstErrorMessage: String? = null
        fun recordFailure() {
            hadErrors = true
            if (firstErrorMessage == null) {
                firstErrorMessage = consumeDetailedSyncError()
            }
        }
        val localMemos = memoDao.getAllMemosForSync(accountKey)
        val localByRemoteId = localMemos.mapNotNull { memo ->
            memo.remoteId?.let { it to memo }
        }.toMap()
        // Rows whose create may have reached the server without us hearing back.
        val unlinkedByNewId = localMemos.filter { it.remoteId == null }.mapNotNull { memo ->
            remoteRepository.remoteIdForNewMemo(memo.identifier)?.let { it to memo }
        }.toMap()

        for (remoteMemo in remoteMemos) {
            val remoteId = remoteMemoId(remoteMemo)
            // Re-read: the snapshot can be seconds old by now, and the editor keeps writing while a
            // sync runs (autosave). Writes below are also conditional on the row being unchanged.
            val local = localByRemoteId[remoteId]?.let { memoDao.getMemoById(it.identifier, accountKey) }
                ?: unlinkedByNewId[remoteId]?.let { linkMemo(it.identifier, remoteId, syncedAt = null) }

            if (local == null) {
                applyRemoteMemo(remoteMemo)
                continue
            }

            if (waitsForAttachments(local)) continue

            if (local.isDeleted) {
                if (!local.needsSync) {
                    applyRemoteMemo(remoteMemo, local.identifier, expectedLastModified = local.lastModified)
                    continue
                }

                // Unpushed local edits do not matter here: only a newer server edit cancels a delete.
                if (hasRemoteChanged(local, remoteMemo) && !confirmOwnPush(local, remoteMemo)) {
                    applyRemoteMemo(remoteMemo, local.identifier, expectedLastModified = local.lastModified)
                } else {
                    val deleted = remoteRepository.deleteMemo(remoteId)
                    if (deleted is ApiResult.Success) {
                        permanentlyDeleteMemo(local.identifier)
                    } else {
                        recordFailure()
                    }
                }
                continue
            }

            val equivalent = memoEquivalent(local, remoteMemo)
            if (equivalent) {
                markSynced(local, remoteMemo)
                continue
            }

            val localChanged = local.needsSync
            val remoteChanged = hasRemoteChanged(local, remoteMemo) && !confirmOwnPush(local, remoteMemo)

            when {
                !localChanged -> applyRemoteMemo(remoteMemo, local.identifier, expectedLastModified = local.lastModified)
                !remoteChanged -> {
                    if (!pushLocalMemo(local.identifier, remoteChecked = true)) {
                        recordFailure()
                    }
                }
                else -> {
                    if (!duplicateConflict(local, remoteMemo)) {
                        recordFailure()
                    }
                }
            }
        }

        val latestLocals = memoDao.getAllMemosForSync(accountKey)
        for (snapshot in latestLocals) {
            val local = memoDao.getMemoById(snapshot.identifier, accountKey) ?: continue
            if (local.remoteId != null && remoteById.containsKey(local.remoteId)) {
                continue
            }
            // A conflict copy (or concurrent push) can gain a remote ID after the server snapshot
            // was fetched. Its absence from that snapshot does not mean it was deleted remotely.
            if (local.remoteId != null && !localByRemoteId.containsKey(local.remoteId)) {
                continue
            }

            if (local.remoteId != null && !remoteById.containsKey(local.remoteId)) {
                if (local.isDeleted) {
                    permanentlyDeleteMemo(local.identifier)
                } else if (local.needsSync) {
                    if (!pushLocalMemo(local.identifier, forceCreate = true)) {
                        recordFailure()
                    }
                } else {
                    permanentlyDeleteMemo(local.identifier)
                }
                continue
            }

            if (local.remoteId == null) {
                if (local.isDeleted) {
                    permanentlyDeleteMemo(local.identifier)
                } else if (local.needsSync) {
                    if (!pushLocalMemo(local.identifier, forceCreate = true)) {
                        recordFailure()
                    }
                }
            }
        }

        if (!flushPendingSpaceMemos()) {
            recordFailure()
        }

        return if (hadErrors) {
            ApiResult.Failure.Exception(
                Exception(firstErrorMessage ?: strings.syncPartialFailures)
            )
        } else {
            ApiResult.Success(Unit)
        }
    }

    private suspend fun refreshCurrentUserFromRemoteStrict(): ApiResult<Unit> {
        val remoteUser = try {
            remoteRepository.getCurrentUser()
        } catch (e: Throwable) {
            return ApiResult.Failure.Exception(e)
        }

        return when (remoteUser) {
            is ApiResult.Success -> {
                currentUser = remoteUser.data
                try {
                    onUserSynced(remoteUser.data)
                    ApiResult.Success(Unit)
                } catch (e: Throwable) {
                    ApiResult.Failure.Exception(e)
                }
            }
            is ApiResult.Failure.Error -> {
                if (remoteUser.statusCode == ApiResult.HTTP_FORBIDDEN || remoteUser.statusCode == ApiResult.HTTP_UNAUTHORIZED) {
                    ApiResult.Failure.Exception(KubusException.accessTokenInvalid)
                } else {
                    remoteUser.mapFailureToUnit()
                }
            }
            is ApiResult.Failure.Exception -> remoteUser.mapFailureToUnit()
        }
    }

    /**
     * [remoteChecked] is for callers that have just compared this memo with the server. All others
     * probe first, so an edit made elsewhere since the last sync is never overwritten.
     */
    private suspend fun pushLocalMemo(
        identifier: String,
        forceCreate: Boolean = false,
        remoteChecked: Boolean = false,
    ): Boolean {
        pendingDetailedSyncError = null
        var local = memoDao.getMemoById(identifier, accountKey) ?: return true
        if (waitsForAttachments(local)) return true

        val localRemoteId = local.remoteId
        if (localRemoteId != null && !forceCreate && !remoteChecked) {
            when (val probed = remoteRepository.getMemo(localRemoteId)) {
                is ApiResult.Success -> {
                    val remoteMemo = probed.data
                    if (hasRemoteChanged(local, remoteMemo)) {
                        val equivalent = memoEquivalent(local, remoteMemo)
                        when {
                            !equivalent && confirmOwnPush(local, remoteMemo) ->
                                local = memoDao.getMemoById(identifier, accountKey) ?: return true
                            local.isDeleted -> if (!equivalent) {
                                // As in a full sync, a newer server edit cancels the delete.
                                applyRemoteMemo(remoteMemo, local.identifier, expectedLastModified = local.lastModified)
                                return true
                            }
                            equivalent -> {
                                markSynced(local, remoteMemo)
                                return true
                            }
                            else -> return duplicateConflict(local, remoteMemo)
                        }
                    }
                }
                is ApiResult.Failure.Error -> {
                    if (probed.statusCode == ApiResult.HTTP_NOT_FOUND && local.isDeleted) {
                        permanentlyDeleteMemo(local.identifier)
                        return true
                    }
                    // Stays pending; a full sync decides what to do with a memo missing on the server.
                    return false
                }
                is ApiResult.Failure.Exception ->
                    if (probed.throwable !is UnsupportedOperationException) return false
            }
        }
        if (local.isDeleted) {
            return if (localRemoteId != null) {
                val deleted = remoteRepository.deleteMemo(localRemoteId)
                if (deleted is ApiResult.Success) {
                    permanentlyDeleteMemo(local.identifier)
                    true
                } else {
                    false
                }
            } else {
                // An unconfirmed create may still have reached the server.
                val sentId = if (identifier in unansweredPushes) newRemoteId(local) else null
                when (val sent = sentId?.let { remoteRepository.getMemo(it) }) {
                    is ApiResult.Success -> {
                        linkMemo(identifier, remoteMemoId(sent.data), syncedAt = null)
                        return pushLocalMemo(identifier)
                    }
                    is ApiResult.Failure.Error -> if (!sent.isMissing()) return false
                    is ApiResult.Failure.Exception -> return false
                    null -> Unit
                }
                permanentlyDeleteMemo(local.identifier)
                true
            }
        }

        val uploadedResources = ensureUploadedResources(local)
        if (uploadedResources.failedUploads > 0) {
            pendingDetailedSyncError = strings.attachmentUploadFailed
            return false
        }
        val remoteResourceIds = uploadedResources.remoteResourceIds

        return if (!forceCreate && localRemoteId != null) {
            unansweredPushes[identifier] = SentMemo(local, remoteResourceIds)
            val updated = remoteRepository.updateMemo(
                remoteId = localRemoteId,
                content = local.content,
                resourceRemoteIds = remoteResourceIds,
                visibility = local.visibility,
                pinned = local.pinned,
                archived = local.archived,
                location = MemoLocationChange(local.location),
                space = local.space,
            )
            if (updated is ApiResult.Success) {
                reconcileServerCreatedMemo(
                    local,
                    updated.data.copy(archived = local.archived)
                )
                true
            } else {
                false
            }
        } else {
            suspend fun create(remoteId: String?) = remoteRepository.createMemo(
                content = local.content,
                visibility = local.visibility,
                resourceRemoteIds = remoteResourceIds,
                tags = null,
                createdAt = local.date,
                location = local.location,
                space = local.space?.ifEmpty { null },
                remoteId = remoteId,
            )
            val earlier = unansweredPushes.put(identifier, SentMemo(local.copy(pinned = false, archived = false), remoteResourceIds))
            val newId = newRemoteId(local)
            var created = create(newId)
            if (newId != null && (created as? ApiResult.Failure.Error)?.statusCode == HTTP_CONFLICT) {
                // An earlier create did arrive, not this one. Continue as an update of that memo.
                if (earlier != null) unansweredPushes[identifier] = earlier else unansweredPushes.remove(identifier)
                when (val existing = remoteRepository.getMemo(newId)) {
                    is ApiResult.Success -> {
                        linkMemo(identifier, remoteMemoId(existing.data), syncedAt = null)
                        return pushLocalMemo(identifier)
                    }
                    is ApiResult.Failure.Error -> if (existing.isMissing()) created = create(null) else return false
                    is ApiResult.Failure.Exception -> return false
                }
            }
            if (created !is ApiResult.Success) {
                return false
            }

            val createdRemoteId = remoteMemoId(created.data)
            var remoteMemo = created.data.copy(remoteId = createdRemoteId)

            // Create cannot set pinned or archived; apply them right away so the memo keeps them
            if (local.pinned || local.archived) {
                unansweredPushes[identifier] = SentMemo(local, remoteResourceIds)
                val updated = remoteRepository.updateMemo(
                    remoteId = createdRemoteId,
                    content = local.content,
                    resourceRemoteIds = remoteResourceIds,
                    visibility = local.visibility,
                    pinned = local.pinned,
                    archived = local.archived,
                    location = MemoLocationChange(local.location)
                )
                if (updated !is ApiResult.Success) {
                    // Keep the server linkage and needsSync: the next push is an update and retries
                    reconcileServerCreatedMemo(local, remoteMemo, keepLocal = true)
                    return false
                }
                remoteMemo = updated.data.copy(remoteId = createdRemoteId, archived = local.archived)
            }

            reconcileServerCreatedMemo(local, remoteMemo)
            true
        }
    }

    private suspend fun waitsForAttachments(local: MemoEntity): Boolean =
        holdAttachments && local.needsSync && !local.isDeleted &&
            memoDao.getMemoResources(local.identifier, accountKey).any { it.remoteId == null }

    private fun ApiResult.Failure.Error.isMissing() =
        statusCode == ApiResult.HTTP_NOT_FOUND || statusCode == ApiResult.HTTP_FORBIDDEN

    /** Null when another row already stands for that server memo, as after a conflict. */
    private suspend fun newRemoteId(local: MemoEntity): String? =
        remoteRepository.remoteIdForNewMemo(local.identifier)?.takeIf { id ->
            memoDao.getMemoByRemoteId(id, accountKey).let { it == null || it.identifier == local.identifier }
        }

    /** Records which server memo a row stands for, leaving the user's edit and its pending state alone. */
    private suspend fun linkMemo(identifier: String, remoteId: String, syncedAt: Instant?): MemoEntity? {
        while (true) {
            val current = memoDao.getMemoById(identifier, accountKey) ?: return null
            val linked = current.copy(remoteId = remoteId, lastSyncedAt = syncedAt)
            if (memoDao.insertMemoIfUnchanged(linked, current.lastModified)) return linked
        }
    }

    /**
     * True if the server's newer version is only what this device sent before the answer got lost.
     * It is then recorded as synced, so a later edit updates the memo instead of being a conflict.
     */
    private suspend fun confirmOwnPush(local: MemoEntity, remote: Memo): Boolean {
        val remoteResources = remote.resources.map { remoteResourceId(it) }
        val sent = unansweredPushes[local.identifier]
        val matchesSent = sent != null && sent.resourceIds.containsAll(remoteResources) &&
            sent.memo.content == remote.content && sent.memo.visibility == remote.visibility &&
            sent.memo.pinned == remote.pinned && sent.memo.archived == remote.archived &&
            sent.memo.location == remote.location && sent.memo.space?.ifEmpty { null } == remote.space
        // After a restart only the identifier tells that this row created the memo.
        val matchesCreate = !matchesSent && local.lastSyncedAt == null && local.content == remote.content &&
            local.remoteId == remoteRepository.remoteIdForNewMemo(local.identifier) &&
            memoDao.getMemoResources(local.identifier, accountKey).map { it.remoteId }.containsAll(remoteResources)
        if (!matchesSent && !matchesCreate) return false
        linkMemo(local.identifier, remoteMemoId(remote), remote.updatedAt ?: remote.date)
        return true
    }

    /**
     * Keeps both versions. The local one stays in its own row, which an open editor may still be
     * writing to, and becomes a new memo; the server version gets a fresh row.
     */
    private suspend fun duplicateConflict(local: MemoEntity, remoteMemo: Memo): Boolean {
        // An attachment belongs to one memo on the server, so the copy must upload its own.
        memoDao.getMemoResources(local.identifier, accountKey).forEach { resource ->
            if (resource.remoteId == null) return@forEach
            val file = existingLocalUri(resource)?.value
            if (file != null) {
                memoDao.insertResource(resource.copy(remoteId = null, uri = file, localUri = file))
            } else {
                memoDao.deleteResource(resource)
            }
        }
        val detached = modifyMemo(local.identifier) { it.copy(remoteId = null, lastSyncedAt = null) } ?: return true
        applyRemoteMemo(remoteMemo)
        return pushLocalMemo(detached.identifier, forceCreate = true)
    }

    private suspend fun reconcileServerCreatedMemo(pushed: MemoEntity, remoteMemo: Memo, keepLocal: Boolean = false) {
        unansweredPushes.remove(pushed.identifier)
        // Each write is conditional on the row being unchanged since it was read, so a local edit
        // landing in between (autosave writes on every keystroke) is never overwritten; retry instead.
        while (true) {
            val current = memoDao.getMemoById(pushed.identifier, accountKey) ?: break
            val written = if (keepLocal || current.lastModified != pushed.lastModified) {
                // edited locally while the push was in flight: keep local fields, record server linkage
                memoDao.insertMemoIfUnchanged(
                    current.copy(
                        remoteId = remoteMemoId(remoteMemo),
                        lastSyncedAt = remoteMemo.updatedAt ?: remoteMemo.date,
                        needsSync = true
                    ),
                    current.lastModified
                )
            } else {
                applyRemoteMemo(
                    remoteMemo,
                    preferredLocalIdentifier = pushed.identifier,
                    keepPendingResources = true,
                    expectedLastModified = pushed.lastModified
                )
            }
            if (written) {
                return
            }
        }
        if (!keepLocal) {
            applyRemoteMemo(remoteMemo, preferredLocalIdentifier = pushed.identifier, keepPendingResources = true)
        }
    }

    private suspend fun ensureUploadedResources(localMemo: MemoEntity): UploadedResourcesResult {
        val resources = memoDao.getMemoResources(localMemo.identifier, accountKey)
        val uploaded = arrayListOf<String>()
        var failedUploads = 0

        for (resource in resources) {
            val ensured = ensureUploadedResource(resource, localMemo.remoteId)
            val ensuredRemoteId = ensured?.remoteId
            if (ensuredRemoteId != null) {
                uploaded.add(ensuredRemoteId)
            } else if (resource.remoteId == null) {
                failedUploads += 1
            }
        }

        return UploadedResourcesResult(uploaded, failedUploads)
    }

    private suspend fun ensureUploadedResource(
        resource: ResourceEntity,
        memoRemoteId: String?
    ): ResourceEntity? {
        if (resource.remoteId != null) {
            return resource
        }

        val localPath = resource.localUri ?: resource.uri
        if (!localPath.startsWith("file:")) {
            return null
        }

        val platformUri = PlatformUri(localPath)
        if (!fileStorage.fileExists(platformUri)) {
            return null
        }

        val uploaded = remoteRepository.createResource(
            filename = resource.filename,
            mimeType = resource.mimeType,
            contentLength = fileStorage.fileLength(platformUri),
            readBytes = {
                fileStorage.readBytes(platformUri)
                    ?: throw IllegalStateException(strings.missingAttachmentFile(resource.filename))
            },
            memoRemoteId = memoRemoteId,
        )

        val remoteResource = uploaded.getOrNull() ?: return null
        return memoDao.recordResourceUpload(
            identifier = resource.identifier,
            accountKey = accountKey,
            remoteId = remoteResourceId(remoteResource),
            uri = remoteResource.uri
        )
    }

    /**
     * Overwrites the local row with [remoteMemo]. With [expectedLastModified] the write only happens
     * if the row still has that lastModified; returns false when it was skipped for that reason.
     */
    private suspend fun applyRemoteMemo(
        remoteMemo: Memo,
        preferredLocalIdentifier: String? = null,
        keepPendingResources: Boolean = false,
        expectedLastModified: Instant? = null
    ): Boolean {
        val remoteId = remoteMemoId(remoteMemo)
        val current = memoDao.getMemoByRemoteId(remoteId, accountKey)
            ?: preferredLocalIdentifier?.let { memoDao.getMemoById(it, accountKey) }

        val localIdentifier = current?.identifier ?: Uuid.random().toString()
        val remoteUpdatedAt = remoteMemo.updatedAt ?: remoteMemo.date

        val remoteEntity = MemoEntity(
            identifier = localIdentifier,
            remoteId = remoteId,
            accountKey = accountKey,
            content = remoteMemo.content,
            location = remoteMemo.location,
            space = remoteMemo.space,
            date = remoteMemo.date,
            visibility = remoteMemo.visibility,
            pinned = remoteMemo.pinned,
            archived = remoteMemo.archived,
            needsSync = false,
            isDeleted = false,
            lastModified = remoteUpdatedAt,
            lastSyncedAt = remoteUpdatedAt
        )
        if (current != null && expectedLastModified != null) {
            if (!memoDao.insertMemoIfUnchanged(remoteEntity, expectedLastModified)) {
                return false
            }
        } else {
            memoDao.insertMemo(remoteEntity)
        }

        val currentResources = memoDao.getMemoResources(localIdentifier, accountKey)
        val remoteResourceIds = remoteMemo.resources.mapTo(hashSetOf()) { remoteResourceId(it) }
        currentResources.forEach { currentResource ->
            if (keepPendingResources && currentResource.remoteId == null) {
                return@forEach
            }
            if (currentResource.remoteId !in remoteResourceIds) {
                deleteLocalFile(currentResource)
                memoDao.deleteResource(currentResource)
            }
        }

        remoteMemo.resources.forEach { resource ->
            val remoteResourceId = remoteResourceId(resource)
            val existing = currentResources.firstOrNull { it.remoteId == remoteResourceId }
            val localResourceIdentifier = existing?.identifier ?: Uuid.random().toString()
            val existingLocalUri = existing?.localUri
            val preferredLocalUri = when {
                existingLocalUri != null && existingLocalUri.startsWith("file:") && fileStorage.fileExists(PlatformUri(existingLocalUri)) -> existingLocalUri
                existing != null && existing.uri.startsWith("file:") && fileStorage.fileExists(PlatformUri(existing.uri)) -> existing.uri
                else -> null
            }
            memoDao.insertResource(
                ResourceEntity(
                    identifier = localResourceIdentifier,
                    remoteId = remoteResourceId,
                    accountKey = accountKey,
                    date = resource.date,
                    filename = resource.filename,
                    uri = resource.uri,
                    localUri = preferredLocalUri,
                    mimeType = resource.mimeType,
                    memoId = localIdentifier
                )
            )
        }
        return true
    }

    private suspend fun markSynced(local: MemoEntity, remoteMemo: Memo) {
        // Skipped if the row was edited after `local` was read: it keeps needsSync and gets pushed.
        memoDao.insertMemoIfUnchanged(
            local.copy(
                remoteId = remoteMemoId(remoteMemo),
                date = remoteMemo.date,
                space = remoteMemo.space,
                needsSync = false,
                isDeleted = false,
                archived = remoteMemo.archived,
                lastSyncedAt = remoteMemo.updatedAt ?: remoteMemo.date
            ),
            local.lastModified
        )
    }

    private suspend fun memoEquivalent(local: MemoEntity, remote: Memo): Boolean {
        if (local.space?.ifEmpty { null } != remote.space) {
            return false
        }
        if (local.location != remote.location) {
            return false
        }
        if (local.content != remote.content) {
            return false
        }
        if (local.pinned != remote.pinned) {
            return false
        }
        if (local.visibility != remote.visibility) {
            return false
        }
        if (local.archived != remote.archived) {
            return false
        }

        val localResources = memoDao.getMemoResources(local.identifier, accountKey)
        return resourceEntitySignature(localResources) == resourceModelSignature(remote.resources)
    }

    private fun hasRemoteChanged(local: MemoEntity, remote: Memo): Boolean {
        val remoteUpdatedAt = remote.updatedAt ?: remote.date
        val lastSyncedAt = local.lastSyncedAt ?: return true
        return remoteUpdatedAt != lastSyncedAt
    }

    private fun resourceEntitySignature(resources: List<ResourceEntity>): List<String> {
        return resources.map { resource ->
            resource.remoteId ?: "local:${resource.localUri ?: resource.uri}"
        }.sorted()
    }

    private fun resourceModelSignature(resources: List<Resource>): List<String> {
        return resources.map { resource ->
            resource.remoteId
        }.sorted()
    }

    private suspend fun pushLocalResource(identifier: String): Boolean {
        pendingDetailedSyncError = null
        val local = memoDao.getResourceById(identifier, accountKey) ?: return true
        val ensured = ensureUploadedResource(local, memoRemoteId = null)
            ?: run {
                pendingDetailedSyncError = strings.attachmentUploadFailed
                return false
            }
        return ensured.remoteId != null
    }

    private fun enqueuePushMemo(identifier: String, forceCreate: Boolean = false) {
        enqueueOperation(strings.syncMemoFailed) {
            pushLocalMemo(identifier, forceCreate)
        }
    }

    private fun enqueuePushResource(identifier: String) {
        enqueueOperation(strings.syncResourceFailed) {
            pushLocalResource(identifier)
        }
    }

    private fun enqueueDeleteRemoteResource(remoteId: String) {
        enqueueOperation(strings.syncDeleteResourceFailed) {
            remoteRepository.deleteResource(remoteId) is ApiResult.Success
        }
    }

    private fun enqueueOperation(
        defaultErrorMessage: String,
        block: suspend () -> Boolean
    ) {
        operationScope.launch {
            operationMutex.withLock {
                setSyncing(true, uploading = true)
                try {
                    val success = block()
                    if (success) {
                        setSyncError(null)
                    } else {
                        setSyncError(consumeDetailedSyncError() ?: defaultErrorMessage)
                    }
                } catch (e: Throwable) {
                    setSyncError(e.message ?: defaultErrorMessage)
                } finally {
                    refreshUnsyncedCount()
                    setSyncing(false)
                }
            }
        }
    }

    // Strictly after the stored value, so a compare-and-set on lastModified sees every local write
    // even when two land in the same millisecond (the column keeps millisecond precision).
    private fun nextLastModified(existing: MemoEntity): Instant {
        val now = Clock.System.now()
        val minimum = existing.lastModified + 1.milliseconds
        return if (now < minimum) minimum else now
    }

    private suspend fun refreshUnsyncedCount() {
        val ownCount = memoDao.countUnsyncedMemos(accountKey)
        val spaceCount = spaceMemoDao?.countUnsyncedSpaceMemos(accountKey) ?: 0
        _syncStatus.update { it.copy(unsyncedCount = ownCount + spaceCount) }
    }

    private fun setSyncing(syncing: Boolean, uploading: Boolean = false) {
        _syncStatus.update { it.copy(syncing = syncing, uploading = uploading) }
    }

    private fun setSyncError(message: String?) {
        _syncStatus.update { it.copy(errorMessage = message) }
    }

    private fun consumeDetailedSyncError(): String? {
        val message = pendingDetailedSyncError
        pendingDetailedSyncError = null
        return message
    }

    private suspend fun withResources(memo: MemoEntity): MemoEntity {
        val resources = memoDao.getMemoResources(memo.identifier, accountKey)
        return memo.copy().also { it.resources = resources }
    }

    private suspend fun permanentlyDeleteMemo(identifier: String) {
        memoDao.getMemoById(identifier, accountKey)?.let { memo ->
            memoDao.getMemoResources(identifier, accountKey).forEach { resource ->
                deleteLocalFile(resource)
            }
            memoDao.deleteMemo(memo)
        }
    }

    private fun existingLocalUri(resource: ResourceEntity): PlatformUri? {
        val local = resource.localUri ?: return null
        return if (local.startsWith("file:") && fileStorage.fileExists(PlatformUri(local))) {
            PlatformUri(local)
        } else {
            null
        }
    }

    private fun deleteLocalFile(resource: ResourceEntity) {
        val raw = resource.localUri
            ?: resource.uri.takeIf { it.startsWith("file:") }
        if (raw != null) {
            fileStorage.deleteFile(PlatformUri(raw))
        }
    }

    private fun remoteMemoId(memo: Memo): String {
        return memo.remoteId.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("RemoteRepository must return memos with non-empty remoteId")
    }

    private fun remoteResourceId(resource: Resource): String {
        return resource.remoteId.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("RemoteRepository must return resources with non-empty remoteId")
    }

    private fun <T> ApiResult<T>.mapFailureToUnit(): ApiResult<Unit> {
        return when (this) {
            is ApiResult.Success -> ApiResult.Success(Unit)
            is ApiResult.Failure -> this
        }
    }

    fun observeSpaceMemos(space: String): Flow<List<SpaceMemoEntity>> {
        return spaceMemoDao?.observeSpaceMemos(accountKey, space) ?: kotlinx.coroutines.flow.emptyFlow()
    }

    suspend fun getSpaceMemo(remoteId: String): SpaceMemoEntity? {
        return spaceMemoDao?.getByRemoteId(accountKey, remoteId)
    }

    // Check the live account and the revision shown in the editor before queuing a write.
    private suspend fun <T> withSpaceMemo(
        original: SpaceMemoEntity,
        allowed: (MemoCapabilities) -> Boolean,
        write: suspend (SpaceMemoEntity) -> ApiResult<T>,
    ): ApiResult<T> = sessionOperation {
        if (original.accountKey != accountKey) return@sessionOperation ApiResult.exception(KubusException.notLogin)
        val current = getSpaceMemo(original.remoteId)
            ?: return@sessionOperation ApiResult.Failure.Error(ApiResult.HTTP_NOT_FOUND, strings.memoNotFound)
        if (!allowed(MemoPermissions.forSpaceMemo(current, account, currentUser))) {
            return@sessionOperation ApiResult.Failure.Error(ApiResult.HTTP_FORBIDDEN, strings.memoEditForbidden)
        }
        if (current.content != original.content || current.visibility != original.visibility ||
            current.space != original.space || current.hasConflict != original.hasConflict ||
            current.conflictRemoteContent != original.conflictRemoteContent ||
            current.conflictRemoteUpdatedAt != original.conflictRemoteUpdatedAt
        ) {
            return@sessionOperation ApiResult.Failure.Error(409, strings.memoChanged)
        }
        write(current)
    }

    suspend fun saveSpaceMemoEdit(
        original: SpaceMemoEntity,
        content: String,
        visibility: MemoVisibility,
    ): ApiResult<SpaceMemoEntity> = withSpaceMemo(original, { it.canEdit }) { current ->
        when {
            current.hasConflict -> resolveSpaceMemoConflict(current.remoteId, content, visibility)
            current.content == content && current.visibility == visibility -> ApiResult.Success(current)
            else -> updateSpaceMemo(current.remoteId, content = content, visibility = visibility)
        }
    }

    suspend fun manageSpaceMemo(
        original: SpaceMemoEntity,
        action: MemoManagementAction,
    ): ApiResult<Unit> = withSpaceMemo(original, { it.allows(action) }) { current ->
        when (action) {
            MemoManagementAction.PIN, MemoManagementAction.UNPIN -> {
                val pinned = action == MemoManagementAction.PIN
                if (pinned == current.pinned) ApiResult.Success(Unit)
                else updateSpaceMemo(current.remoteId, pinned = pinned).mapSuccess { Unit }
            }
            MemoManagementAction.ARCHIVE -> updateSpaceMemo(current.remoteId, archived = true).mapSuccess { Unit }
            MemoManagementAction.DELETE_MEMO -> deleteSpaceMemo(current.remoteId)
        }
    }

    suspend fun updateSpaceMemo(
        remoteId: String,
        content: String? = null,
        visibility: MemoVisibility? = null,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        location: MemoLocationChange? = null,
        space: String? = null,
        resources: List<Resource>? = null,
        original: SpaceMemoEntity? = null,
    ): ApiResult<SpaceMemoEntity> {
        val dao = spaceMemoDao ?: return ApiResult.Failure.Exception(IllegalStateException(strings.spaceCacheUnavailable))
        return try {
            var updated: SpaceMemoEntity
            do {
                val existing = dao.getByRemoteId(accountKey, remoteId)
                    ?: return ApiResult.Failure.Exception(IllegalStateException(strings.memoNotFound))
                // What the values were edited from. Anything equal to it was not changed by the user.
                val origin = original ?: existing
                var base = existing.baseContent
                var syncedAt = existing.lastSyncedAt
                val nextContent = when {
                    content == null || content == origin.content -> existing.content
                    existing.content == origin.content || existing.content == content -> content
                    else -> {
                        // The memo changed while the editor was open.
                        val merge = SpaceMemoConflictMerger.merge(origin.content, content, existing.content)
                        when {
                            merge.isClean -> merge.cleanContent()
                            existing.needsSync || existing.hasConflict ->
                                return ApiResult.Failure.Error(409, strings.memoChanged)
                            else -> {
                                // Let the push find the overlap and offer the conflict resolver.
                                base = origin.content
                                syncedAt = null
                                content
                            }
                        }
                    }
                }
                val changesVisibility = visibility != null && visibility != origin.visibility
                val changesPinned = pinned != null && pinned != origin.pinned
                val changesArchived = archived != null && archived != origin.archived
                val changesLocation = location != null && location.value != origin.location
                val changesSpace = space != null && space != origin.space
                updated = existing.copy(
                    content = nextContent,
                    visibility = if (changesVisibility) checkNotNull(visibility) else existing.visibility,
                    pinned = if (changesPinned) checkNotNull(pinned) else existing.pinned,
                    archived = if (changesArchived) checkNotNull(archived) else existing.archived,
                    location = if (changesLocation) location?.value else existing.location,
                    space = if (changesSpace) checkNotNull(space) else existing.space,
                    editedFields = existing.editedFields or
                        (if (changesVisibility) SpaceMemoField.VISIBILITY else 0) or
                        (if (changesPinned) SpaceMemoField.PINNED else 0) or
                        (if (changesArchived) SpaceMemoField.ARCHIVED else 0) or
                        (if (changesLocation) SpaceMemoField.LOCATION else 0) or
                        (if (changesSpace) SpaceMemoField.SPACE else 0),
                    resourcesJson = if (resources != null) encodeSpaceResources(resources) else existing.resourcesJson,
                    resourcesEdited = existing.resourcesEdited || resources != null,
                    needsSync = true,
                    lastModified = nextSpaceLastModified(existing),
                    lastSyncedAt = syncedAt,
                    baseContent = base ?: if (nextContent != existing.content) existing.content else null,
                    syncError = null,
                )
            } while (!dao.upsertIfUnchanged(updated, existing.lastModified))
            refreshUnsyncedCount()
            enqueuePushSpaceMemo(remoteId)
            ApiResult.Success(updated)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    /**
     * Uploads attachments picked in the editor and links them to the memo on the server. Stops at the
     * first failure; the local rows that remain are the ones still to be uploaded.
     */
    suspend fun attachToSpaceMemo(remoteId: String, resourceIdentifiers: List<String>): ApiResult<Unit> {
        val dao = spaceMemoDao ?: return ApiResult.Failure.Exception(IllegalStateException(strings.spaceCacheUnavailable))
        return sessionOperation {
            try {
                var failure: ApiResult.Failure? = null
                val attached = mutableListOf<Resource>()
                for (identifier in resourceIdentifiers) {
                    val staged = memoDao.getResourceById(identifier, accountKey) ?: continue
                    val file = existingLocalUri(staged)
                    if (file == null) {
                        failure = ApiResult.Failure.Exception(IllegalStateException(strings.missingAttachmentFile(staged.filename)))
                        break
                    }
                    val uploaded = remoteRepository.createResource(
                        filename = staged.filename,
                        mimeType = staged.mimeType,
                        contentLength = fileStorage.fileLength(file),
                        readBytes = {
                            fileStorage.readBytes(file)
                                ?: throw IllegalStateException(strings.missingAttachmentFile(staged.filename))
                        },
                        memoRemoteId = remoteId,
                    )
                    when (uploaded) {
                        is ApiResult.Success -> {
                            attached += uploaded.data
                            // Now on the server: a retry must not upload it again.
                            withContext(NonCancellable) {
                                memoDao.deleteResource(staged)
                                deleteLocalFile(staged)
                            }
                        }
                        is ApiResult.Failure -> {
                            failure = uploaded
                            break
                        }
                    }
                }
                if (attached.isNotEmpty()) recordSpaceAttachments(dao, remoteId, attached)
                failure ?: ApiResult.Success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ApiResult.Failure.Exception(e)
            }
        }
    }

    private suspend fun recordSpaceAttachments(dao: SpaceMemoDao, remoteId: String, attached: List<Resource>) {
        while (true) {
            val row = dao.getByRemoteId(accountKey, remoteId) ?: break
            val known = row.parsedResources.map { it.remoteId }
            val updated = row.copy(
                resourcesJson = encodeSpaceResources(row.parsedResources + attached.filterNot { it.remoteId in known }),
                lastModified = nextSpaceLastModified(row),
            )
            if (dao.upsertIfUnchanged(updated, row.lastModified)) break
        }
        // Linking a file does not change the memo's time, by which other devices notice changes.
        // Best effort: the attachments are already in place.
        remoteRepository.updateMemo(remoteId)
    }

    suspend fun resolveSpaceMemoConflict(
        remoteId: String,
        resolvedContent: String,
        visibility: MemoVisibility? = null,
        pinned: Boolean? = null,
    ): ApiResult<SpaceMemoEntity> {
        val dao = spaceMemoDao ?: return ApiResult.Failure.Exception(IllegalStateException(strings.spaceCacheUnavailable))
        return try {
            val existing = dao.getByRemoteId(accountKey, remoteId)
                ?: return ApiResult.Failure.Exception(IllegalStateException(strings.memoNotFound))
            val serverVisibility = existing.parsedConflictVisibility ?: existing.visibility
            val serverPinned = existing.conflictRemotePinned ?: existing.pinned
            val updated = existing.copy(
                content = resolvedContent,
                visibility = visibility ?: existing.visibility,
                pinned = pinned ?: existing.pinned,
                editedFields = existing.editedFields or
                    (if (visibility != null && visibility != serverVisibility) SpaceMemoField.VISIBILITY else 0) or
                    (if (pinned != null && pinned != serverPinned) SpaceMemoField.PINNED else 0),
                baseContent = existing.conflictRemoteContent ?: existing.baseContent,
                lastSyncedAt = existing.conflictRemoteUpdatedAt ?: existing.lastSyncedAt,
                hasConflict = false,
                conflictRemoteContent = null,
                conflictRemoteUpdatedAt = null,
                conflictRemoteVisibility = null,
                conflictRemotePinned = null,
                syncError = null,
                needsSync = true,
                lastModified = nextSpaceLastModified(existing),
            )
            dao.upsert(updated)
            refreshUnsyncedCount()
            enqueuePushSpaceMemo(remoteId)
            ApiResult.Success(updated)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    suspend fun deleteSpaceMemo(remoteId: String): ApiResult<Unit> {
        val dao = spaceMemoDao ?: return ApiResult.Failure.Exception(IllegalStateException(strings.spaceCacheUnavailable))
        return try {
            val existing = dao.getByRemoteId(accountKey, remoteId)
                ?: return ApiResult.Success(Unit)
            val updated = existing.copy(
                isDeleted = true,
                needsSync = true,
                hasConflict = false,
                conflictRemoteContent = null,
                conflictRemoteUpdatedAt = null,
                conflictRemoteVisibility = null,
                conflictRemotePinned = null,
                syncError = null,
                lastModified = nextSpaceLastModified(existing),
            )
            dao.upsert(updated)
            refreshUnsyncedCount()
            enqueuePushSpaceMemo(remoteId)
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    suspend fun syncSpace(space: MemoSpace): ApiResult<Unit> {
        val dao = spaceMemoDao ?: return ApiResult.Success(Unit)
        val v1Repo = remoteRepository as? MemosV1Repository
            ?: return ApiResult.Failure.Exception(KubusException.notLogin)
        return sessionOperation {
            val response = v1Repo.listSpaceMemos(space)
            currentCoroutineContext().ensureActive()
            if (response !is ApiResult.Success) {
                return@sessionOperation response.mapFailureToUnit()
            }

            val ownLocalByRemoteId = memoDao.getAllMemosForSync(accountKey)
                .mapNotNull { it.remoteId }
                .toHashSet()
            val remoteMemos = response.data.filterNot { remote ->
                val remoteId = remoteMemoId(remote)
                remoteId in ownLocalByRemoteId
            }
            val remoteById = remoteMemos.associateBy { remoteMemoId(it) }
            val cached = dao.getSpaceMemosForSync(accountKey, space.name).associateBy { it.remoteId }

            var hadErrors = false
            for (remote in remoteMemos) {
                val remoteId = remoteMemoId(remote)
                val local = dao.getByRemoteId(accountKey, remoteId)
                if (!reconcileSpaceMemo(dao, local, remote, space.name)) {
                    hadErrors = true
                }
            }

            for ((remoteId, snapshot) in cached) {
                if (remoteId in remoteById) continue
                val local = dao.getByRemoteId(accountKey, remoteId) ?: continue
                if (!local.needsSync && !local.hasConflict) {
                    dao.delete(accountKey, remoteId)
                    continue
                }
                if (local.isDeleted) {
                    dao.delete(accountKey, remoteId)
                    continue
                }
                when (val probed = remoteRepository.getMemo(remoteId)) {
                    is ApiResult.Success -> {
                        if (probed.data.archived || probed.data.space != space.name) {
                            if (!reconcileSpaceMemo(dao, local, probed.data, probed.data.space ?: space.name)) {
                                hadErrors = true
                            }
                        }
                    }
                    is ApiResult.Failure.Error -> {
                        if (probed.statusCode == ApiResult.HTTP_NOT_FOUND) {
                            preserveSpaceEditAsPrivateCopy(local)
                            dao.delete(accountKey, remoteId)
                        } else if (probed.statusCode == ApiResult.HTTP_FORBIDDEN) {
                            handleSpaceForbidden(dao, local)
                        } else {
                            hadErrors = true
                        }
                    }
                    is ApiResult.Failure.Exception -> hadErrors = true
                }
            }

            refreshUnsyncedCount()
            if (hadErrors) {
                ApiResult.Failure.Exception(Exception(strings.syncPartialFailures))
            } else {
                ApiResult.Success(Unit)
            }
        }
    }

    private fun enqueuePushSpaceMemo(remoteId: String) {
        enqueueOperation(strings.syncMemoFailed) {
            pushSpaceMemo(remoteId)
        }
    }

    private suspend fun flushPendingSpaceMemos(): Boolean {
        val dao = spaceMemoDao ?: return true
        val pending = dao.getUnsyncedSpaceMemos(accountKey).filterNot { it.hasConflict }
        var allSucceeded = true
        for (snapshot in pending) {
            if (!pushSpaceMemo(snapshot.remoteId)) {
                allSucceeded = false
            }
        }
        return allSucceeded
    }

    private suspend fun pushSpaceMemo(remoteId: String): Boolean {
        val dao = spaceMemoDao ?: return true
        val local = dao.getByRemoteId(accountKey, remoteId) ?: return true
        if (!local.needsSync || local.hasConflict) return true

        // Probe latest server revision before overwriting another user's memo so concurrent edits are never clobbered.
        val probed = remoteRepository.getMemo(remoteId)
        return when (probed) {
            is ApiResult.Success -> {
                reconcileSpaceMemo(dao, local, probed.data, local.space)
            }
            is ApiResult.Failure.Error -> {
                when (probed.statusCode) {
                    ApiResult.HTTP_NOT_FOUND -> {
                        if (!local.isDeleted) {
                            preserveSpaceEditAsPrivateCopy(local)
                        }
                        dao.delete(accountKey, remoteId)
                        true
                    }
                    ApiResult.HTTP_FORBIDDEN -> {
                        handleSpaceForbidden(dao, local)
                        false
                    }
                    else -> false
                }
            }
            is ApiResult.Failure.Exception -> {
                if (probed.throwable is UnsupportedOperationException) {
                    pushSpaceMemoDirect(dao, local, local.content)
                } else {
                    false
                }
            }
        }
    }

    // Fields the user did not change follow the server, so an old cached audience is never restored.
    private fun SpaceMemoEntity.withRemoteMetadata(remote: Memo) = copy(
        visibility = if (hasEdited(SpaceMemoField.VISIBILITY)) visibility else remote.visibility,
        pinned = if (hasEdited(SpaceMemoField.PINNED)) pinned else remote.pinned,
        archived = if (hasEdited(SpaceMemoField.ARCHIVED)) archived else remote.archived,
        location = if (hasEdited(SpaceMemoField.LOCATION)) location else remote.location,
        space = if (hasEdited(SpaceMemoField.SPACE)) space else remote.space ?: space,
    )

    private suspend fun reconcileSpaceMemo(
        dao: SpaceMemoDao,
        cached: SpaceMemoEntity?,
        remote: Memo,
        spaceName: String,
    ): Boolean {
        val remoteId = remoteMemoId(remote)
        val remoteUpdatedAt = remote.updatedAt ?: remote.date
        if (cached == null) {
            dao.upsert(spaceEntityFromRemote(remote, spaceName))
            return true
        }

        if (!cached.needsSync && !cached.hasConflict) {
            dao.upsertIfUnchanged(spaceEntityFromRemote(remote, spaceName, cached.lastModified), cached.lastModified)
            return true
        }
        val local = cached.withRemoteMetadata(remote)

        if (local.hasConflict) {
            val remoteAdvanced = local.conflictRemoteUpdatedAt != remoteUpdatedAt ||
                local.conflictRemoteContent != remote.content ||
                local.parsedConflictVisibility != remote.visibility ||
                local.conflictRemotePinned != remote.pinned
            if (!remoteAdvanced) return true
            val remerge = SpaceMemoConflictMerger.merge(local.baseContent, local.content, remote.content)
            return if (remerge.isClean) {
                pushSpaceMemoDirect(dao, local.copy(hasConflict = false), remerge.cleanContent())
            } else {
                dao.upsertIfUnchanged(
                    local.copy(
                        conflictRemoteContent = remote.content,
                        conflictRemoteUpdatedAt = remoteUpdatedAt,
                        conflictRemoteVisibility = remote.visibility.name,
                        conflictRemotePinned = remote.pinned,
                        creatorId = remote.creator?.identifier ?: local.creatorId,
                        creatorName = remote.creator?.name ?: local.creatorName,
                    ),
                    local.lastModified,
                )
                true
            }
        }

        if (local.isDeleted) {
            if (hasSpaceRemoteChanged(local, remote)) {
                // Safety-first: a remote edit cancels an offline delete.
                dao.upsertIfUnchanged(spaceEntityFromRemote(remote, spaceName, local.lastModified), local.lastModified)
                return true
            }
            return when (val deleted = remoteRepository.deleteMemo(remoteId)) {
                is ApiResult.Success -> {
                    dao.delete(accountKey, remoteId)
                    true
                }
                is ApiResult.Failure.Error -> {
                    if (deleted.statusCode == ApiResult.HTTP_NOT_FOUND) {
                        dao.delete(accountKey, remoteId)
                        true
                    } else if (deleted.statusCode == ApiResult.HTTP_FORBIDDEN) {
                        handleSpaceForbidden(dao, local)
                        false
                    } else {
                        false
                    }
                }
                is ApiResult.Failure.Exception -> false
            }
        }

        if (spaceMemoEquivalent(local, remote)) {
            dao.upsertIfUnchanged(
                spaceEntityFromRemote(remote, spaceName, local.lastModified),
                local.lastModified,
            )
            return true
        }

        if (!hasSpaceRemoteChanged(local, remote)) {
            return pushSpaceMemoDirect(dao, local, local.content)
        }

        // Concurrent edit detected: attempt clean 3-way line merge first.
        val merge = SpaceMemoConflictMerger.merge(local.baseContent, local.content, remote.content)
        if (merge.isClean) {
            return pushSpaceMemoDirect(dao, local, merge.cleanContent())
        }

        // Overlapping conflict: pause auto-push and store latest server snapshot for interactive resolution.
        dao.upsertIfUnchanged(
            local.copy(
                hasConflict = true,
                conflictRemoteContent = remote.content,
                conflictRemoteUpdatedAt = remoteUpdatedAt,
                conflictRemoteVisibility = remote.visibility.name,
                conflictRemotePinned = remote.pinned,
                creatorId = remote.creator?.identifier ?: local.creatorId,
                creatorName = remote.creator?.name ?: local.creatorName,
            ),
            local.lastModified,
        )
        return true
    }

    private suspend fun pushSpaceMemoDirect(
        dao: SpaceMemoDao,
        local: SpaceMemoEntity,
        contentToPush: String,
    ): Boolean {
        val resourceIds = if (local.resourcesEdited) {
            local.parsedResources.map { it.remoteId }
        } else {
            null
        }
        val updated = remoteRepository.updateMemo(
            remoteId = local.remoteId,
            content = contentToPush,
            resourceRemoteIds = resourceIds,
            visibility = local.visibility.takeIf { local.hasEdited(SpaceMemoField.VISIBILITY) },
            pinned = local.pinned.takeIf { local.hasEdited(SpaceMemoField.PINNED) },
            archived = local.archived.takeIf { local.hasEdited(SpaceMemoField.ARCHIVED) },
            location = if (local.hasEdited(SpaceMemoField.LOCATION)) MemoLocationChange(local.location) else null,
            space = local.space.takeIf { local.hasEdited(SpaceMemoField.SPACE) },
        )
        return when (updated) {
            is ApiResult.Success -> {
                val synced = spaceEntityFromRemote(
                    remote = updated.data.copy(
                        archived = local.archived,
                        creator = updated.data.creator ?: local.creatorName?.let {
                            User(local.creatorId ?: it, it)
                        },
                    ),
                    spaceName = local.space,
                    lastModified = local.lastModified,
                )
                if (!dao.upsertIfUnchanged(synced, local.lastModified)) {
                    rebaseSpaceEdit(dao, pushed = local, synced = synced)
                }
                true
            }
            is ApiResult.Failure.Error -> {
                if (updated.statusCode == ApiResult.HTTP_FORBIDDEN) {
                    handleSpaceForbidden(dao, local)
                }
                false
            }
            is ApiResult.Failure.Exception -> false
        }
    }

    /**
     * The user edited again while [pushed] was in flight. That edit was made on top of [pushed], not
     * on the merged text now on the server, so merge it instead of treating the others' lines as deleted.
     */
    private suspend fun rebaseSpaceEdit(dao: SpaceMemoDao, pushed: SpaceMemoEntity, synced: SpaceMemoEntity) {
        while (true) {
            val latest = dao.getByRemoteId(accountKey, pushed.remoteId) ?: return
            val linked = latest.copy(
                lastSyncedAt = synced.lastSyncedAt,
                needsSync = true,
                lastModified = nextSpaceLastModified(latest),
            )
            val merge = SpaceMemoConflictMerger.merge(pushed.content, latest.content, synced.content)
            val rebased = when {
                latest.isDeleted -> linked
                synced.content == pushed.content -> linked.copy(baseContent = synced.content)
                merge.isClean -> linked.copy(content = merge.cleanContent(), baseContent = synced.content)
                else -> linked.copy(
                    baseContent = pushed.content,
                    hasConflict = true,
                    conflictRemoteContent = synced.content,
                    conflictRemoteUpdatedAt = synced.lastSyncedAt,
                    conflictRemoteVisibility = synced.visibility.name,
                    conflictRemotePinned = synced.pinned,
                )
            }
            if (dao.upsertIfUnchanged(rebased, latest.lastModified)) return
        }
    }

    private suspend fun handleSpaceForbidden(dao: SpaceMemoDao, local: SpaceMemoEntity) {
        refreshCurrentUserFromRemoteStrict()
        if (!local.isDeleted && local.baseContent != null && local.content != local.baseContent) {
            preserveSpaceEditAsPrivateCopy(local)
        }
        val remote = (remoteRepository.getMemo(local.remoteId) as? ApiResult.Success)?.data
        val baseContent = local.baseContent
        if (remote != null) {
            dao.upsert(spaceEntityFromRemote(remote, local.space))
        } else if (baseContent != null) {
            dao.upsert(
                local.copy(
                    content = baseContent,
                    needsSync = false,
                    isDeleted = false,
                    hasConflict = false,
                    conflictRemoteContent = null,
                    conflictRemoteUpdatedAt = null,
                    conflictRemoteVisibility = null,
                    conflictRemotePinned = null,
                    baseContent = null,
                    syncError = null,
                )
            )
        } else {
            dao.delete(accountKey, local.remoteId)
        }
    }

    private suspend fun preserveSpaceEditAsPrivateCopy(local: SpaceMemoEntity) {
        val now = Clock.System.now()
        val copy = MemoEntity(
            identifier = Uuid.random().toString(),
            remoteId = null,
            accountKey = accountKey,
            content = local.content,
            date = now,
            visibility = MemoVisibility.PRIVATE,
            pinned = false,
            archived = false,
            needsSync = false,
            isDeleted = false,
            lastModified = now,
            lastSyncedAt = null,
            location = local.location,
            space = null,
        )
        memoDao.insertMemo(copy)
    }

    private fun spaceEntityFromRemote(
        remote: Memo,
        spaceName: String,
        lastModified: Instant = Clock.System.now(),
    ): SpaceMemoEntity {
        val syncedAt = remote.updatedAt ?: remote.date
        return SpaceMemoEntity(
            accountKey = accountKey,
            remoteId = remoteMemoId(remote),
            space = remote.space ?: spaceName,
            content = remote.content,
            date = remote.date,
            visibility = remote.visibility,
            pinned = remote.pinned,
            archived = remote.archived,
            creatorId = remote.creator?.identifier,
            creatorName = remote.creator?.name,
            location = remote.location,
            resourcesJson = encodeSpaceResources(remote.resources),
            needsSync = false,
            isDeleted = false,
            lastModified = lastModified,
            lastSyncedAt = syncedAt,
            baseContent = null,
            resourcesEdited = false,
            hasConflict = false,
            conflictRemoteContent = null,
            conflictRemoteUpdatedAt = null,
            conflictRemoteVisibility = null,
            conflictRemotePinned = null,
            syncError = null,
        )
    }

    private fun hasSpaceRemoteChanged(local: SpaceMemoEntity, remote: Memo): Boolean {
        val remoteUpdated = remote.updatedAt ?: remote.date
        val lastSynced = local.lastSyncedAt ?: return true
        return remoteUpdated != lastSynced
    }

    private fun spaceMemoEquivalent(local: SpaceMemoEntity, remote: Memo): Boolean {
        return local.content == remote.content &&
            local.visibility == remote.visibility &&
            local.pinned == remote.pinned &&
            local.archived == remote.archived &&
            local.location == remote.location &&
            (!local.hasEdited(SpaceMemoField.SPACE) ||
                (local.space.ifEmpty { null }) == (remote.space?.ifEmpty { null }))
    }

    private fun nextSpaceLastModified(existing: SpaceMemoEntity): Instant {
        val now = Clock.System.now()
        val minimum = existing.lastModified + 1.milliseconds
        return if (now < minimum) minimum else now
    }

    override suspend fun close() {
        // Cancel first so an onUserSynced waiting on AccountService's mutex can exit.
        // Account cleanup must not purge rows until all old session writes have stopped.
        withContext(NonCancellable) { operationScope.coroutineContext.job.cancelAndJoin() }
    }

    companion object {
        private const val HTTP_CONFLICT = 409
    }

}

private fun MemoWithResources.toMemoEntity(): MemoEntity {
    return memo.copy().also { it.resources = resources }
}

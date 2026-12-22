package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.SyncStatus
import io.github.slopcommunistcooperative.meowmos.data.model.User

internal val ResourceEntity.isDraftPhoto: Boolean get() = memoId == null && remoteId == null

/** A draft can only claim its own unassigned files. Never silently post a partial selection. */
internal inline fun resolveDraftResources(
    accountKey: String,
    ids: List<String>,
    lookup: (String) -> ResourceEntity?,
): List<ResourceEntity>? = ids.distinct().map { id ->
    lookup(id)?.takeIf {
        it.accountKey == accountKey && it.identifier == id && it.isDraftPhoto
    } ?: return null
}

abstract class AbstractMemoRepository {
    internal abstract val accountKey: String
    private val _syncStatus = MutableStateFlow(SyncStatus())
    open val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    abstract suspend fun listMemos(): ApiResult<List<MemoEntity>>
    abstract suspend fun listArchivedMemos(): ApiResult<List<MemoEntity>>
    abstract suspend fun getMemo(identifier: String): MemoEntity?
    abstract suspend fun createMemo(content: String, visibility: MemoVisibility, resources: List<ResourceEntity>, tags: List<String>? = null, deferPush: Boolean = false, location: MemoLocation? = null, space: String? = null, draftIdentifier: String? = null): ApiResult<MemoEntity>
    abstract suspend fun updateMemo(identifier: String, content: String? = null, resources: List<ResourceEntity>? = null, visibility: MemoVisibility? = null, tags: List<String>? = null, pinned: Boolean? = null, deferPush: Boolean = false, location: MemoLocationChange? = null, space: String? = null, appendResources: Boolean = false, original: MemoEntity? = null): ApiResult<MemoEntity>
    open suspend fun flushPendingPush(identifier: String) = Unit
    abstract suspend fun deleteMemo(identifier: String): ApiResult<Unit>
    abstract suspend fun archiveMemo(identifier: String): ApiResult<Unit>
    abstract suspend fun restoreMemo(identifier: String): ApiResult<Unit>

    abstract suspend fun listTags(): ApiResult<List<String>>

    abstract suspend fun listResources(): ApiResult<List<ResourceEntity>>
    abstract suspend fun createResource(filename: String, mimeType: String?, contentUri: PlatformUri, memoIdentifier: String? = null, deferUpload: Boolean = false): ApiResult<ResourceEntity>
    abstract suspend fun deleteResource(identifier: String): ApiResult<Unit>

    abstract suspend fun getCurrentUser(): ApiResult<User>

    open fun observeMemos(): Flow<List<MemoEntity>> = emptyFlow()

    open suspend fun cacheResourceFile(identifier: String, downloadedUri: PlatformUri): ApiResult<Unit> {
        return ApiResult.Success(Unit)
    }

    open suspend fun sync(): ApiResult<Unit> {
        return ApiResult.Success(Unit)
    }

    open suspend fun close() = Unit
}

package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import io.github.slopcommunistcooperative.meowmos.data.local.dao.MemoDao
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoWithResources
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.User
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.DefaultAppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformFileStorage
import io.github.slopcommunistcooperative.meowmos.util.extractCustomTags
import kotlin.time.Clock
import kotlin.uuid.Uuid

class LocalDatabaseRepository(
    private val memoDao: MemoDao,
    private val fileStorage: PlatformFileStorage,
    private val account: Account.Local = Account.Local(),
    private val strings: AppStrings = DefaultAppStrings,
) : AbstractMemoRepository() {
    internal override val accountKey = account.accountKey()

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
            val memos = memoDao.getArchivedMemos(accountKey).map { withResources(it) }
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
    ): ApiResult<MemoEntity> {
        return try {
            val now = Clock.System.now()
            val memo = MemoEntity(
                identifier = Uuid.random().toString(),
                accountKey = accountKey,
                content = content,
                location = location,
                date = now,
                visibility = visibility,
                pinned = false,
                archived = false,
                needsSync = false,
                isDeleted = false,
                lastModified = now,
                lastSyncedAt = now
            )
            memoDao.insertMemo(memo)

            resources.forEach { resource ->
                memoDao.insertResource(
                    resource.copy(
                        accountKey = accountKey,
                        memoId = memo.identifier
                    )
                )
            }

            ApiResult.Success(withResources(memo))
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
    ): ApiResult<MemoEntity> {
        return try {
            val existingMemo = memoDao.getMemoById(identifier, accountKey)
                ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))

            val updatedAt = Clock.System.now()
            val updatedMemo = existingMemo.copy(
                content = content ?: existingMemo.content,
                location = if (location != null) location.value else existingMemo.location,
                visibility = visibility ?: existingMemo.visibility,
                pinned = pinned ?: existingMemo.pinned,
                lastModified = updatedAt,
                lastSyncedAt = updatedAt,
                needsSync = false,
                isDeleted = false
            )
            memoDao.insertMemo(updatedMemo)

            if (resources != null) {
                val existingResources = if (appendResources) emptyList() else memoDao.getMemoResources(identifier, accountKey)
                val incomingIds = resources.mapTo(hashSetOf()) { it.identifier }
                existingResources.forEach { existing ->
                    if (existing.identifier !in incomingIds) {
                        deleteLocalFile(existing)
                        memoDao.deleteResource(existing)
                    }
                }
                resources.forEach { resource ->
                    memoDao.insertResource(
                        resource.copy(
                            accountKey = accountKey,
                            memoId = identifier
                        )
                    )
                }
            }

            ApiResult.Success(withResources(updatedMemo))
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun deleteMemo(identifier: String): ApiResult<Unit> {
        return try {
            val memo = memoDao.getMemoById(identifier, accountKey)
                ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))
            memoDao.getMemoResources(identifier, accountKey).forEach { resource ->
                deleteLocalFile(resource)
                memoDao.deleteResource(resource)
            }
            memoDao.deleteMemo(memo)
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun archiveMemo(identifier: String): ApiResult<Unit> {
        return try {
            val memo = memoDao.getMemoById(identifier, accountKey)
                ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))
            val now = Clock.System.now()
            memoDao.insertMemo(
                memo.copy(
                    archived = true,
                    needsSync = false,
                    lastModified = now,
                    lastSyncedAt = now
                )
            )
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun restoreMemo(identifier: String): ApiResult<Unit> {
        return try {
            val memo = memoDao.getMemoById(identifier, accountKey)
                ?: return ApiResult.Failure.Exception(Exception(strings.memoNotFound))
            val now = Clock.System.now()
            memoDao.insertMemo(
                memo.copy(
                    archived = false,
                    needsSync = false,
                    lastModified = now,
                    lastSyncedAt = now
                )
            )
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
            ApiResult.Success(resource)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun deleteResource(identifier: String): ApiResult<Unit> {
        return try {
            val resource = memoDao.getResourceById(identifier, accountKey)
                ?: return ApiResult.Failure.Exception(Exception(strings.resourceNotFound))
            deleteLocalFile(resource)
            memoDao.deleteResource(resource)
            ApiResult.Success(Unit)
        } catch (e: Exception) {
            ApiResult.Failure.Exception(e)
        }
    }

    override suspend fun getCurrentUser(): ApiResult<User> {
        return ApiResult.Success(account.toUser())
    }

    private suspend fun withResources(memo: MemoEntity): MemoEntity {
        val resources = memoDao.getMemoResources(memo.identifier, accountKey)
        return memo.copy().also { it.resources = resources }
    }

    private fun deleteLocalFile(resource: ResourceEntity) {
        val local = resource.localUri ?: resource.uri
        if (local.startsWith("file:")) {
            fileStorage.deleteFile(PlatformUri(local))
        }
    }

}

private fun MemoWithResources.toMemoEntity(): MemoEntity {
    return memo.copy().also { it.resources = resources }
}

package io.github.slopcommunistcooperative.meowmos.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoWithResources
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import kotlin.time.Instant

data class SavedMemo(val memo: MemoEntity, val removed: List<ResourceEntity>)

@Dao
interface MemoDao {
    @Query("SELECT * FROM memos WHERE accountKey = :accountKey AND archived = 1 ORDER BY date DESC")
    suspend fun getArchivedMemos(accountKey: String): List<MemoEntity>

    @Query("""
        SELECT * FROM memos 
        WHERE accountKey = :accountKey AND archived = 0 AND isDeleted = 0
        ORDER BY pinned DESC, date DESC
    """)
    suspend fun getAllMemos(accountKey: String): List<MemoEntity>

    @Transaction
    @Query("""
        SELECT * FROM memos
        WHERE accountKey = :accountKey AND archived = 0 AND isDeleted = 0
        ORDER BY pinned DESC, date DESC
    """)
    fun observeAllMemos(accountKey: String): Flow<List<MemoWithResources>>

    @Query("SELECT * FROM memos WHERE accountKey = :accountKey")
    suspend fun getAllMemosForSync(accountKey: String): List<MemoEntity>

    @Query("SELECT COUNT(*) FROM memos WHERE accountKey = :accountKey AND needsSync = 1")
    suspend fun countUnsyncedMemos(accountKey: String): Int

    @Query("SELECT * FROM memos WHERE identifier = :identifier AND accountKey = :accountKey")
    suspend fun getMemoById(identifier: String, accountKey: String): MemoEntity?

    @Query("SELECT * FROM memos WHERE remoteId = :remoteId AND accountKey = :accountKey")
    suspend fun getMemoByRemoteId(remoteId: String, accountKey: String): MemoEntity?

    @Upsert
    suspend fun insertMemo(memo: MemoEntity)

    // Imports and draft submissions must never replace an existing row.
    @Insert
    suspend fun insertImportedMemo(memo: MemoEntity)

    @Insert
    suspend fun insertImportedResource(resource: ResourceEntity)

    /**
     * Upserts [memo] only if its stored row still has [expectedLastModified], i.e. nothing wrote the
     * row since the caller read it. Returns false (and writes nothing) otherwise or if the row is gone.
     */
    @Transaction
    suspend fun insertMemoIfUnchanged(memo: MemoEntity, expectedLastModified: Instant): Boolean {
        val current = getMemoById(memo.identifier, memo.accountKey) ?: return false
        if (current.lastModified != expectedLastModified) {
            return false
        }
        insertMemo(memo)
        return true
    }

    @Delete
    suspend fun deleteMemo(memo: MemoEntity)

    @Query("SELECT * FROM resources WHERE memoId = :memoId AND accountKey = :accountKey")
    suspend fun getMemoResources(memoId: String, accountKey: String): List<ResourceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertResource(resource: ResourceEntity)

    /** A null result is a conflict. Never retry an editor snapshot against a newer revision. */
    /** Like [insertMemoIfUnchanged], but a server link recorded since [current] was read also counts as a change. */
    @Transaction
    suspend fun replaceMemo(current: MemoEntity, changed: MemoEntity): Boolean {
        val stored = getMemoById(current.identifier, current.accountKey) ?: return false
        if (stored.lastModified != current.lastModified || stored.remoteId != current.remoteId ||
            stored.lastSyncedAt != current.lastSyncedAt
        ) return false
        insertMemo(changed)
        return true
    }

    @Transaction
    suspend fun saveMemoWithResources(
        edited: MemoEntity,
        resources: List<ResourceEntity>?,
        append: Boolean,
        expectedLastModified: Instant? = null,
        original: MemoEntity? = null,
    ): SavedMemo? {
        // A push may record the server link after the caller read the row, without touching lastModified.
        val stored = if (expectedLastModified != null) getMemoById(edited.identifier, edited.accountKey) else null
        val memo = if (stored == null) edited else edited.copy(remoteId = stored.remoteId, lastSyncedAt = stored.lastSyncedAt)
        if (original != null) {
            val current = getMemoById(memo.identifier, memo.accountKey) ?: return null
            // Servers may give two different versions the same timestamp.
            if (original.identifier != current.identifier || original.accountKey != current.accountKey ||
                (expectedLastModified != null && current.lastModified != expectedLastModified) ||
                current.isDeleted || current.lastModified.toEpochMilliseconds() != original.lastModified.toEpochMilliseconds() ||
                current.content != original.content || current.visibility != original.visibility ||
                current.space != original.space || current.archived != original.archived
            ) return null
            insertMemo(memo)
        } else if (expectedLastModified == null) {
            insertImportedMemo(memo)
        } else if (!insertMemoIfUnchanged(memo, expectedLastModified)) {
            return null
        }

        val removed = if (resources != null && !append) {
            val incoming = resources.mapTo(hashSetOf()) { it.identifier }
            getMemoResources(memo.identifier, memo.accountKey).filterNot { it.identifier in incoming }
        } else emptyList()
        removed.forEach { deleteResource(it) }

        for (resource in resources.orEmpty()) {
            // A concurrent upload may have updated remoteId and uri since the editor opened.
            val current = checkNotNull(getResourceById(resource.identifier, memo.accountKey))
            check(current.memoId == null || current.memoId == memo.identifier)
            if (current.memoId == null) insertResource(current.copy(memoId = memo.identifier))
        }
        memo.resources = getMemoResources(memo.identifier, memo.accountKey)
        return SavedMemo(memo, removed)
    }

    @Transaction
    suspend fun recordResourceUpload(
        identifier: String,
        accountKey: String,
        remoteId: String,
        uri: String
    ): ResourceEntity? {
        // The resource may have been attached or removed while the upload was in flight.
        val current = getResourceById(identifier, accountKey) ?: return null
        val uploaded = current.copy(remoteId = remoteId, uri = uri, localUri = current.localUri ?: current.uri)
        insertResource(uploaded)
        return uploaded
    }

    @Delete
    suspend fun deleteResource(resource: ResourceEntity)

    @Query("SELECT * FROM resources WHERE accountKey = :accountKey ORDER BY date DESC")
    suspend fun getAllResources(accountKey: String): List<ResourceEntity>

    @Query("SELECT * FROM resources WHERE accountKey = :accountKey ORDER BY date DESC")
    fun observeResources(accountKey: String): Flow<List<ResourceEntity>>

    @Query("SELECT * FROM resources WHERE identifier = :identifier AND accountKey = :accountKey")
    suspend fun getResourceById(identifier: String, accountKey: String): ResourceEntity?

    @Query("SELECT * FROM resources WHERE remoteId = :remoteId AND accountKey = :accountKey")
    suspend fun getResourceByRemoteId(remoteId: String, accountKey: String): ResourceEntity?

    @Query("DELETE FROM resources WHERE accountKey = :accountKey")
    suspend fun deleteResourcesByAccount(accountKey: String)

    @Query("DELETE FROM memos WHERE accountKey = :accountKey")
    suspend fun deleteMemosByAccount(accountKey: String)

}

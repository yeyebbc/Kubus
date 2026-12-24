package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.local.dao.MemoDao
import io.github.slopcommunistcooperative.meowmos.data.local.dao.SpaceMemoDao
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoWithResources
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.Resource
import io.github.slopcommunistcooperative.meowmos.data.model.User
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformFileStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** An edit made on another device must survive whatever this device does next. */
class SyncSafetyTest {
    private val account = Account.MemosV1(MemosAccount(remoteIdentifier = "users/a"))
    private val key = account.accountKey()

    @Test fun immediatePushKeepsNewerServerEditAndLocalEdit() = scenario {
        val memo = syncedMemo("base")
        server.edit("m1") { it.copy(content = "from desktop") }

        repo.updateMemo(memo.identifier, content = "from phone")
        settle()

        assertEquals(setOf("from desktop", "from phone"), server.contents())
        // An open editor keeps writing to the same row, so that row must hold the phone's version.
        assertEquals("from phone", memos.rows.getValue(memo.identifier).content)
        assertTrue(memos.rows.values.none { it.needsSync })
    }

    @Test fun ordinaryPushStillUpdatesInPlace() = scenario {
        val memo = syncedMemo("base")
        repo.updateMemo(memo.identifier, content = "one")
        settle()
        repo.updateMemo(memo.identifier, content = "two")
        settle()
        assertEquals("two", server.memos.values.single().content)
        assertEquals("m1", memos.rows.values.single().remoteId)
    }

    @Test fun unreachableProbeLeavesTheEditPending() = scenario {
        val memo = syncedMemo("base")
        server.offline = true
        repo.updateMemo(memo.identifier, content = "from phone")
        settle(expectClean = false)
        assertEquals("base", server.memos.values.single().content)
        assertTrue(memos.rows.values.single().needsSync)
    }

    @Test fun deleteDoesNotDiscardNewerServerEdit() = scenario {
        val memo = syncedMemo("base")
        server.edit("m1") { it.copy(content = "from desktop") }
        repo.deleteMemo(memo.identifier)
        settle()
        assertEquals("from desktop", server.memos.values.single().content)
        assertFalse(memos.rows.values.single().isDeleted)
    }

    @Test fun conflictKeepsPendingAttachmentAndLeavesServerAttachmentsAlone() = scenario {
        val memo = syncedMemo("base", listOf(resource("cached", "r1"), resource("remote-only", "r2")))
        files.contents["file:///cached"] = "cached"
        files.contents["file:///new"] = "new"
        memos.insertResource(resourceRow("local-cached", memo.identifier, "r1", "file:///cached"))
        memos.insertResource(resourceRow("local-remote", memo.identifier, "r2", null))
        memos.insertResource(resourceRow("pending", memo.identifier, null, "file:///new"))
        memos.insertMemo(memo.copy(content = "from phone", needsSync = true))
        server.edit("m1") { it.copy(content = "from desktop") }

        assertTrue(repo.sync() is ApiResult.Success)

        assertTrue(files.fileExists(PlatformUri("file:///new")))
        assertEquals(listOf("r1", "r2"), server.memos.getValue("m1").resources.map { it.remoteId })
        val copy = server.memos.values.single { it.content == "from phone" }
        assertEquals(setOf("cached", "new"), copy.resources.map { it.filename }.toSet())
        assertTrue(copy.resources.none { it.remoteId in setOf("r1", "r2") })
        assertTrue(repo.sync() is ApiResult.Success)
        assertEquals(2, server.memos.size)
    }

    @Test fun spaceTextEditDoesNotWidenNarrowedAudience() = scenario {
        spaceMemo("a\nb\nc", MemoVisibility.PUBLIC)
        server.edit("s1") { it.copy(visibility = MemoVisibility.PRIVATE, pinned = true) }
        repo.updateSpaceMemo("s1", content = "a\nb\nphone")
        settle()
        val result = server.memos.getValue("s1")
        assertEquals("a\nb\nphone", result.content)
        assertEquals(MemoVisibility.PRIVATE, result.visibility)
        assertTrue(result.pinned)
        assertEquals(MemoVisibility.PRIVATE, spaces.rows.getValue("s1").visibility)
    }

    @Test fun deliberateSpaceAudienceChangeIsPushed() = scenario {
        spaceMemo("text", MemoVisibility.PUBLIC)
        repo.updateSpaceMemo("s1", visibility = MemoVisibility.PRIVATE)
        settle()
        assertEquals(MemoVisibility.PRIVATE, server.memos.getValue("s1").visibility)
        assertEquals(0, spaces.rows.getValue("s1").editedFields)
    }

    @Test fun secondSpaceEditDuringPushKeepsMergedLines() = scenario {
        spaceMemo("a\nb\nc\nd\ne", MemoVisibility.SPACE)
        server.edit("s1") { it.copy(content = "desktop\nb\nc\nd\ne") }
        var again = true
        server.onUpdate = {
            if (again) {
                again = false
                repo.updateSpaceMemo("s1", content = "a\nb\nphone\nd\nphone again")
            }
        }
        repo.updateSpaceMemo("s1", content = "a\nb\nphone\nd\ne")
        settle()
        assertEquals("desktop\nb\nphone\nd\nphone again", server.memos.getValue("s1").content)
    }

    @Test fun overlappingSecondSpaceEditAsksInsteadOfOverwriting() = scenario {
        spaceMemo("a\nb\nc", MemoVisibility.SPACE)
        server.edit("s1") { it.copy(content = "desktop\nb\nc") }
        var again = true
        server.onUpdate = {
            if (again) {
                again = false
                repo.updateSpaceMemo("s1", content = "phone\nb\nphone")
            }
        }
        repo.updateSpaceMemo("s1", content = "a\nb\nphone")
        settle(expectClean = false)
        val row = spaces.rows.getValue("s1")
        assertTrue(row.hasConflict)
        assertEquals("phone\nb\nphone", row.content)
        assertEquals("desktop\nb\nphone", server.memos.getValue("s1").content)
    }

    @Test fun staleSpaceEditorMergesWithWhatWasPulledMeanwhile() = scenario {
        spaceMemo("a\nb\nc", MemoVisibility.PUBLIC)
        val opened = spaces.rows.getValue("s1")
        server.edit("s1") { it.copy(content = "desktop\nb\nc", visibility = MemoVisibility.PRIVATE) }
        spaces.upsert(opened.copy(content = "desktop\nb\nc", visibility = MemoVisibility.PRIVATE,
            lastSyncedAt = server.memos.getValue("s1").updatedAt))

        repo.updateSpaceMemo("s1", content = "a\nb\nphone", visibility = opened.visibility, original = opened)
        settle()

        assertEquals("desktop\nb\nphone", server.memos.getValue("s1").content)
        assertEquals(MemoVisibility.PRIVATE, server.memos.getValue("s1").visibility)
    }

    @Test fun staleOverlappingSpaceEditorRaisesConflict() = scenario {
        spaceMemo("a", MemoVisibility.SPACE)
        val opened = spaces.rows.getValue("s1")
        server.edit("s1") { it.copy(content = "desktop") }
        spaces.upsert(opened.copy(content = "desktop", lastSyncedAt = server.memos.getValue("s1").updatedAt))
        repo.updateSpaceMemo("s1", content = "phone", original = opened)
        settle(expectClean = false)
        assertEquals("desktop", server.memos.getValue("s1").content)
        assertTrue(spaces.rows.getValue("s1").hasConflict)
    }

    @Test fun lostCreateAnswerDoesNotDuplicateTheMemo() = scenario {
        server.loseAnswers = 1
        val memo = (repo.createMemo("text", MemoVisibility.PRIVATE, emptyList()) as ApiResult.Success).data
        settle(expectClean = false)
        assertTrue(memos.rows.values.single().needsSync)
        repo.updateMemo(memo.identifier, content = "text and more")
        settle()
        assertEquals("text and more", server.memos.values.single().content)
        assertEquals(memo.identifier, memos.rows.values.single().identifier)
    }

    @Test fun createRepeatedAfterRestartIsRecognised() = scenario {
        val row = unsentMemo("text")
        server.put(checkNotNull(server.remoteIdForNewMemo(row.identifier)), "text", MemoVisibility.PRIVATE, emptyList())
        repo.updateMemo(row.identifier, pinned = true)
        settle()
        assertEquals("text", server.memos.values.single().content)
        assertTrue(server.memos.values.single().pinned)
    }

    @Test fun syncLinksAnUnconfirmedCreateInsteadOfAddingARow() = scenario {
        val row = unsentMemo("text")
        server.put(checkNotNull(server.remoteIdForNewMemo(row.identifier)), "text", MemoVisibility.PRIVATE, emptyList())
        assertTrue(repo.sync() is ApiResult.Success)
        assertEquals(1, server.memos.size)
        assertEquals(row.identifier, memos.rows.values.single().identifier)
        assertFalse(memos.rows.values.single().needsSync)
    }

    @Test fun unconfirmedCreateChangedElsewhereKeepsBothVersions() = scenario {
        val row = unsentMemo("phone")
        server.put(checkNotNull(server.remoteIdForNewMemo(row.identifier)), "desktop", MemoVisibility.PRIVATE, emptyList())
        assertTrue(repo.sync() is ApiResult.Success)
        assertEquals(setOf("phone", "desktop"), server.contents())
        assertTrue(repo.sync() is ApiResult.Success)
        assertEquals(2, server.memos.size)
        assertEquals(2, memos.rows.size)
    }

    @Test fun deletingAnUnconfirmedCreateDeletesItOnTheServer() = scenario {
        server.loseAnswers = 1
        val memo = (repo.createMemo("text", MemoVisibility.PRIVATE, emptyList()) as ApiResult.Success).data
        settle(expectClean = false)
        repo.deleteMemo(memo.identifier)
        settle()
        assertTrue(server.memos.isEmpty())
        assertTrue(memos.rows.isEmpty())
    }

    @Test fun lostUpdateAnswerIsNotAConflict() = scenario {
        val memo = syncedMemo("base")
        server.loseAnswers = 1
        repo.updateMemo(memo.identifier, content = "one")
        settle(expectClean = false)
        repo.updateMemo(memo.identifier, content = "two")
        settle()
        assertEquals("two", server.memos.values.single().content)
        assertEquals(1, memos.rows.size)
    }

    @Test fun saveKeepsAServerLinkRecordedAfterItReadTheRow() = scenario {
        val row = unsentMemo("text")
        val linked = row.copy(remoteId = "m9", lastSyncedAt = row.date)
        memos.insertMemo(linked)
        val edited = row.copy(content = "typed", lastModified = row.lastModified + 1.seconds)
        val saved = memos.saveMemoWithResources(edited, null, append = true, expectedLastModified = row.lastModified)
        assertEquals("m9", saved?.memo?.remoteId)
        assertEquals("m9", memos.rows.values.single().remoteId)
        assertFalse(memos.replaceMemo(row, row.copy(archived = true)))
    }

    @Test fun editThenDeleteWhileOfflineStillDeletes() = scenario {
        val memo = syncedMemo("base")
        memos.insertMemo(memo.copy(content = "edited", needsSync = true, isDeleted = true))
        assertTrue(repo.sync() is ApiResult.Success)
        assertTrue(server.memos.isEmpty())
        assertTrue(memos.rows.isEmpty())
    }

    @Test fun spaceAttachmentsAreLinkedAndRetriedWithoutRepeating() = scenario {
        spaceMemo("text", MemoVisibility.SPACE)
        listOf("one", "two").forEach {
            files.contents["file:///$it"] = it
            memos.insertResource(resourceRow(it, "", null, "file:///$it").copy(memoId = null))
        }
        server.failUploadsOf = "two"
        assertTrue(repo.attachToSpaceMemo("s1", listOf("one", "two")) is ApiResult.Failure)
        assertEquals(setOf("two"), memos.resources.keys)

        server.failUploadsOf = null
        assertTrue(repo.attachToSpaceMemo("s1", listOf("one", "two")) is ApiResult.Success)
        assertTrue(repo.updateSpaceMemo("s1", content = "text 2") is ApiResult.Success)
        settle()

        assertEquals(listOf("one", "two"), server.memos.getValue("s1").resources.map { it.filename })
        assertEquals(listOf("one", "two"), spaces.rows.getValue("s1").parsedResources.map { it.filename })
        assertEquals("text 2", server.memos.getValue("s1").content)
        assertTrue(memos.resources.isEmpty())
        assertTrue(files.contents.isEmpty())
    }

    @Test fun backgroundSyncWithoutUploadsSendsTextAndHoldsMemosWithNewFiles() = scenario {
        val memo = syncedMemo("base")
        files.contents["file:///new"] = "new"
        memos.insertResource(resourceRow("pending", memo.identifier, null, "file:///new"))
        memos.insertMemo(memo.copy(content = "with file", needsSync = true))
        unsentMemo("text only")
        server.edit("m1") { it.copy(content = "from desktop") }

        assertTrue(repo.syncInBackground(uploadAttachments = false) is ApiResult.Success)
        assertEquals(setOf("from desktop", "text only"), server.contents())
        assertEquals("with file", memos.rows.getValue(memo.identifier).content)
        assertTrue(memos.rows.getValue(memo.identifier).needsSync)
        assertEquals(1, repo.syncStatus.value.unsyncedCount)
        assertEquals(setOf("pending"), memos.resources.keys)

        // The hold ends with that sync.
        assertTrue(repo.sync() is ApiResult.Success)
        assertEquals(setOf("from desktop", "text only", "with file"), server.contents())
        assertEquals(listOf("new"), server.memos.values.single { it.content == "with file" }.resources.map { it.filename })
        assertEquals(0, repo.syncStatus.value.unsyncedCount)
    }

    @Test fun backgroundFailureIsReturnedButNotShown() = scenario {
        server.offline = true
        assertTrue(repo.syncInBackground(uploadAttachments = true) is ApiResult.Failure)
        assertEquals(null, repo.syncStatus.value.errorMessage)
        assertFalse(repo.syncStatus.value.syncing)
        assertTrue(repo.sync() is ApiResult.Failure)
        assertEquals("offline", repo.syncStatus.value.errorMessage)
    }

    @Test fun statusTellsUploadingFromDownloading() = scenario {
        val memo = syncedMemo("base")
        var seen = repo.syncStatus.value
        server.onUpdate = { seen = repo.syncStatus.value }
        memos.insertMemo(memo.copy(content = "edited", needsSync = true))
        assertTrue(repo.sync() is ApiResult.Success)
        assertTrue(seen.syncing && seen.uploading)
        assertEquals(1, seen.unsyncedCount)
        assertFalse(repo.syncStatus.value.syncing || repo.syncStatus.value.uploading)
    }

    // --- fixture

    private fun scenario(block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture()
        try {
            fixture.block()
        } finally {
            fixture.repo.close()
        }
    }

    private inner class Fixture {
        val memos = FakeMemoDao()
        val spaces = FakeSpaceDao()
        val files = FakeFiles()
        val server = FakeServer(key)
        val repo = SyncingRepository(memos, files, server, account, spaceMemoDao = spaces)

        suspend fun syncedMemo(content: String, resources: List<Resource> = emptyList()): MemoEntity {
            val remote = server.put("m1", content, MemoVisibility.PRIVATE, resources)
            return MemoEntity("local", "m1", key, content, remote.date, MemoVisibility.PRIVATE, false,
                needsSync = false, lastModified = remote.date, lastSyncedAt = remote.updatedAt).also { memos.insertMemo(it) }
        }

        /** A memo whose create was sent by an earlier run of the app, which never got the answer. */
        suspend fun unsentMemo(content: String): MemoEntity = MemoEntity("unsent", null, key, content, Clock.System.now(),
            MemoVisibility.PRIVATE, false, needsSync = true, lastModified = Clock.System.now()).also { memos.insertMemo(it) }

        suspend fun spaceMemo(content: String, visibility: MemoVisibility) {
            val remote = server.put("s1", content, visibility, emptyList(), "spaces/home")
            spaces.upsert(SpaceMemoEntity(key, "s1", "spaces/home", content, remote.date, visibility, false,
                lastModified = remote.date, lastSyncedAt = remote.updatedAt))
        }

        /** Waits for the background pushes; with [expectClean] nothing may be left unsynced. */
        suspend fun settle(expectClean: Boolean = true) = withContext(Dispatchers.Default) {
            if (expectClean) {
                withTimeout(5.seconds) {
                    while (memos.rows.values.any { it.needsSync } || spaces.rows.values.any { it.needsSync }) delay(5)
                }
            }
            delay(150)
        }

        fun resource(name: String, id: String) = Resource(id, server.now(), name, uri = "https://x/$id", mimeType = null)

        fun resourceRow(id: String, memo: String, remoteId: String?, file: String?) = ResourceEntity(
            id, remoteId, key, Clock.System.now(), file?.substringAfterLast('/') ?: id,
            uri = if (remoteId == null) checkNotNull(file) else "https://x/$remoteId", localUri = file,
            mimeType = null, memoId = memo,
        )
    }
}

private class FakeServer(override val accountKey: String) : RemoteRepository() {
    var memos = linkedMapOf<String, Memo>()
    private val uploads = linkedMapOf<String, Resource>()
    var offline = false
    /** This many writes take effect but report a network error. */
    var loseAnswers = 0
    var failUploadsOf: String? = null
    var onUpdate: suspend () -> Unit = {}
    private var clock = Clock.System.now() - 1.hours
    private var nextId = 100

    fun now(): Instant = (clock + 1.seconds).also { clock = it }
    fun contents() = memos.values.map { it.content }.toSet()

    fun put(id: String, content: String, visibility: MemoVisibility, resources: List<Resource>, space: String? = null): Memo {
        val time = now()
        return Memo(remoteId = id, content = content, date = time, pinned = false, visibility = visibility,
            resources = resources, tags = emptyList(), updatedAt = time, space = space).also { memos = LinkedHashMap(memos + (id to it)) }
    }

    fun edit(id: String, change: (Memo) -> Memo): Memo =
        change(memos.getValue(id)).copy(updatedAt = now()).also { memos = LinkedHashMap(memos + (id to it)) }

    private fun <T> reply(block: () -> T): ApiResult<T> =
        if (offline) ApiResult.Failure.Exception(Exception("offline")) else ApiResult.Success(block())

    private fun <T> lossy(result: ApiResult<T>): ApiResult<T> =
        if (loseAnswers-- > 0) ApiResult.Failure.Exception(Exception("timeout")) else result

    private fun attach(ids: List<String>): List<Resource> = ids.map { id ->
        uploads[id] ?: memos.values.flatMap { it.resources }.first { it.remoteId == id }
    }.also { moved ->
        // Memos moves an attachment to the memo that names it.
        memos = LinkedHashMap(memos.mapValues { (_, memo) -> memo.copy(resources = memo.resources - moved.toSet()) })
    }

    override suspend fun getMemo(remoteId: String): ApiResult<Memo> = when {
        offline -> ApiResult.Failure.Exception(Exception("offline"))
        else -> memos[remoteId]?.let { ApiResult.Success(it) } ?: ApiResult.Failure.Error(404, "gone")
    }

    override suspend fun listMemos() = reply { memos.values.filter { !it.archived && it.space == null } }
    override suspend fun listArchivedMemos() = reply { memos.values.filter { it.archived && it.space == null } }
    override suspend fun getCurrentUser() = reply { User("users/a", "a") }

    override suspend fun createMemo(content: String, visibility: MemoVisibility, resourceRemoteIds: List<String>,
        tags: List<String>?, createdAt: Instant?, location: MemoLocation?, space: String?, remoteId: String?): ApiResult<Memo> =
        if (remoteId in memos) ApiResult.Failure.Error(409, "exists")
        else lossy(reply { put(remoteId ?: "m${nextId++}", content, visibility, attach(resourceRemoteIds), space) })

    override fun remoteIdForNewMemo(localIdentifier: String) = "new-$localIdentifier"

    override suspend fun updateMemo(remoteId: String, content: String?, resourceRemoteIds: List<String>?,
        visibility: MemoVisibility?, tags: List<String>?, pinned: Boolean?, archived: Boolean?,
        location: MemoLocationChange?, space: String?): ApiResult<Memo> {
        val result = reply {
            val resources = resourceRemoteIds?.let(::attach)
            edit(remoteId) { old ->
                old.copy(content = content ?: old.content, visibility = visibility ?: old.visibility,
                    pinned = pinned ?: old.pinned, archived = archived ?: old.archived,
                    location = if (location != null) location.value else old.location,
                    space = if (space != null) space.ifEmpty { null } else old.space,
                    resources = resources ?: old.resources)
            }
        }
        onUpdate()
        return lossy(result)
    }

    override suspend fun deleteMemo(remoteId: String) = reply { memos = LinkedHashMap(memos - remoteId) }

    override suspend fun createResource(filename: String, mimeType: String?, contentLength: Long?,
        readBytes: suspend () -> ByteArray, memoRemoteId: String?): ApiResult<Resource> {
        readBytes()
        if (filename == failUploadsOf) return ApiResult.Failure.Error(500, "disk full")
        return reply {
            Resource("r${nextId++}", now(), filename, uri = "https://x", mimeType = mimeType).also { file ->
                uploads[file.remoteId] = file
                // As on the server: linking leaves the memo's update time alone.
                memos[memoRemoteId]?.let { memos = LinkedHashMap(memos + (it.remoteId to it.copy(resources = it.resources + file))) }
            }
        }
    }

    override suspend fun listResources(): ApiResult<List<Resource>> = reply { emptyList() }
    override suspend fun deleteResource(remoteId: String): ApiResult<Unit> = reply { }
    override suspend fun listComments(parent: String, pageSize: Int, pageToken: String?): ApiResult<Pair<List<Memo>, String?>> = error("Unexpected")
    override suspend fun createComment(parent: String, content: String, visibility: MemoVisibility, space: String?): ApiResult<Memo> = error("Unexpected")
}

private class FakeFiles : PlatformFileStorage {
    val contents = mutableMapOf<String, String>()
    override fun saveBytes(accountKey: String, content: ByteArray, filename: String) = error("Unexpected")
    override fun saveFromUri(accountKey: String, sourceUri: PlatformUri, filename: String) = error("Unexpected")
    override fun deleteFile(uri: PlatformUri) { contents.remove(uri.value) }
    override fun deleteAccountFiles(accountKey: String) = contents.clear()
    override fun fileExists(uri: PlatformUri) = uri.value in contents
    override fun fileLength(uri: PlatformUri) = contents[uri.value]?.length?.toLong()
    override fun readBytes(uri: PlatformUri) = contents[uri.value]?.encodeToByteArray()
}

// The maps are replaced, never mutated, so a test can read them while a push runs.
private class FakeMemoDao : MemoDao {
    private val lock = Mutex()
    var rows = mapOf<String, MemoEntity>()
    var resources = mapOf<String, ResourceEntity>()

    override suspend fun insertMemoIfUnchanged(memo: MemoEntity, expectedLastModified: Instant): Boolean = lock.withLock {
        if (rows[memo.identifier]?.lastModified != expectedLastModified) return@withLock false
        rows = rows + (memo.identifier to memo)
        true
    }

    override suspend fun getArchivedMemos(accountKey: String) = rows.values.filter { it.archived }
    override suspend fun getAllMemos(accountKey: String) = rows.values.filter { !it.archived && !it.isDeleted }
    override fun observeAllMemos(accountKey: String): Flow<List<MemoWithResources>> = emptyFlow()
    override suspend fun getAllMemosForSync(accountKey: String) = rows.values.toList()
    override suspend fun countUnsyncedMemos(accountKey: String) = rows.values.count { it.needsSync }
    override suspend fun getMemoById(identifier: String, accountKey: String) = rows[identifier]
    override suspend fun getMemoByRemoteId(remoteId: String, accountKey: String) = rows.values.firstOrNull { it.remoteId == remoteId }
    override suspend fun insertMemo(memo: MemoEntity) = lock.withLock { rows = rows + (memo.identifier to memo) }
    override suspend fun insertImportedMemo(memo: MemoEntity) = insertMemo(memo)
    override suspend fun insertImportedResource(resource: ResourceEntity) = insertResource(resource)
    override suspend fun deleteMemo(memo: MemoEntity) = lock.withLock {
        rows = rows - memo.identifier
        resources = resources.filterValues { it.memoId != memo.identifier }
    }
    override suspend fun getMemoResources(memoId: String, accountKey: String) = resources.values.filter { it.memoId == memoId }
    override suspend fun insertResource(resource: ResourceEntity) = lock.withLock { resources = resources + (resource.identifier to resource) }
    override suspend fun deleteResource(resource: ResourceEntity) = lock.withLock { resources = resources - resource.identifier }
    override suspend fun getAllResources(accountKey: String) = resources.values.toList()
    override fun observeResources(accountKey: String): Flow<List<ResourceEntity>> = emptyFlow()
    override suspend fun getResourceById(identifier: String, accountKey: String) = resources[identifier]
    override suspend fun getResourceByRemoteId(remoteId: String, accountKey: String) = resources.values.firstOrNull { it.remoteId == remoteId }
    override suspend fun deleteResourcesByAccount(accountKey: String) { resources = emptyMap() }
    override suspend fun deleteMemosByAccount(accountKey: String) { rows = emptyMap() }
}

private class FakeSpaceDao : SpaceMemoDao {
    private val lock = Mutex()
    var rows = mapOf<String, SpaceMemoEntity>()

    override suspend fun upsertIfUnchanged(memo: SpaceMemoEntity, expectedLastModified: Instant): Boolean = lock.withLock {
        if (rows[memo.remoteId]?.lastModified != expectedLastModified) return@withLock false
        rows = rows + (memo.remoteId to memo)
        true
    }

    override fun observeActiveSpaceMemos(accountKey: String): Flow<List<SpaceMemoEntity>> = emptyFlow()
    override fun observeSpaceMemos(accountKey: String, space: String): Flow<List<SpaceMemoEntity>> = emptyFlow()
    override suspend fun getSpaceMemosForSync(accountKey: String, space: String) = rows.values.filter { it.space == space }
    override suspend fun getUnsyncedSpaceMemos(accountKey: String) = rows.values.filter { it.needsSync }
    override suspend fun countUnsyncedSpaceMemos(accountKey: String) = rows.values.count { it.needsSync || it.hasConflict }
    override suspend fun getByRemoteId(accountKey: String, remoteId: String) = rows[remoteId]
    override suspend fun upsert(memo: SpaceMemoEntity) = lock.withLock { rows = rows + (memo.remoteId to memo) }
    override suspend fun delete(accountKey: String, remoteId: String) = lock.withLock { rows = rows - remoteId }
    override suspend fun deleteByAccount(accountKey: String) { rows = emptyMap() }
}

package io.github.slopcommunistcooperative.meowmos.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import io.github.slopcommunistcooperative.meowmos.data.api.*
import io.github.slopcommunistcooperative.meowmos.data.local.FileStorage
import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformHttpClientFactory
import io.github.slopcommunistcooperative.meowmos.data.platform.TokenStorage
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class LocationSyncTest {
    private lateinit var database: KubusDatabase
    private lateinit var repository: SyncingRepository
    private lateinit var api: MemosV1Api
    private var serverVersion = "0.31.0"
    private val account = Account.MemosV1(MemosAccount(remoteIdentifier = "users/a"))
    private val remote = linkedMapOf<String, MemosV1Memo>()
    private var beforeList: () -> Unit = {}
    private var onUserSynced: suspend () -> Unit = {}
    // Memos stores memo timestamps as Unix seconds; Room stores them as milliseconds.
    private var tick = Instant.fromEpochSeconds(Clock.System.now().epochSeconds)
    private fun nextTime(): Instant = (tick + 1.seconds).also { tick = it }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KubusDatabase::class.java).build()
        api = Proxy.newProxyInstance(MemosV1Api::class.java.classLoader, arrayOf(MemosV1Api::class.java)) { _, method, args ->
            when (method.name) {
                "getProfile" -> ApiResult.Success(MemosProfile(serverVersion))
                "getCurrentUser" -> ApiResult.Success(GetCurrentUserResponse(MemosV1User("users/a", username = "a")))
                "getUserSetting" -> ApiResult.Success(MemosV1UserSetting(MemosV1UserSettingGeneralSetting(memoVisibility = MemosVisibility.PRIVATE)))
                "listMemos" -> {
                    beforeList()
                    ApiResult.Success(ListMemosResponse(remote.values.filter { it.state == args[2] }, null))
                }
                "createMemo" -> {
                    val request = args[0] as MemosV1CreateMemoRequest
                    val memo = MemosV1Memo(
                        name = "memos/${remote.size + 1}", state = MemosV1State.NORMAL,
                        content = request.content, visibility = request.visibility,
                        createTime = request.createTime, updateTime = nextTime(), location = request.location,
                        space = request.space,
                    )
                    remote[memo.name] = memo
                    ApiResult.Success(memo)
                }
                "updateMemo" -> {
                    val name = "memos/${args[0]}"
                    val request = args[1] as UpdateMemoRequest
                    val mask = (args[2] as String?).orEmpty().split(',')
                    val previous = remote.getValue(name)
                    val memo = previous.copy(
                        content = request.content ?: previous.content,
                        visibility = request.visibility ?: previous.visibility,
                        pinned = request.pinned ?: previous.pinned,
                        state = request.state ?: previous.state,
                        updateTime = nextTime(),
                        location = if ("location" in mask) request.location else previous.location,
                        space = if ("space" in mask) request.space else previous.space,
                    )
                    remote[name] = memo
                    ApiResult.Success(memo)
                }
                "listResources" -> ApiResult.Success(ListResourceResponse(emptyList()))
                else -> error("Unexpected API call: ${method.name}")
            }
        } as MemosV1Api
        repository = SyncingRepository(database.memoDao(), FileStorage(context), MemosV1Repository(api, account), account,
            deferredPushDelayMillis = 600_000, spaceMemoDao = database.spaceMemoDao()) { onUserSynced() }
    }

    @After fun tearDown() = runBlocking {
        repository.close()
        database.close()
    }

    private fun <T> success(response: ApiResult<T>): T {
        assertTrue("Expected success, got $response", response is ApiResult.Success)
        return (response as ApiResult.Success).data
    }

    @Test fun attachmentFailureRollsBackCreateAndEditForBothRepositories() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val local = LocalDatabaseRepository(database.memoDao(), FileStorage(context))
        verifyAttachmentRollback(local, Account.Local().accountKey())
        verifyAttachmentRollback(repository, account.accountKey())
    }

    @Test fun staleEditorCannotOverwriteContentVisibilityOrDestination() = runBlocking {
        val local = LocalDatabaseRepository(database.memoDao(), FileStorage(ApplicationProvider.getApplicationContext()))
        for (repo in listOf(local, repository)) {
            val memo = success(repo.createMemo("original", MemoVisibility.PUBLIC, emptyList(), deferPush = true))
            val original = requireNotNull(repo.getMemo(memo.identifier))
            // Server timestamps may be identical for two updates in the same second.
            for (newer in listOf(
                original.copy(content = "server edit"),
                original.copy(visibility = MemoVisibility.PRIVATE),
                original.copy(space = "spaces/new"),
                original.copy(isDeleted = true),
                original.copy(lastModified = original.lastModified + 1.seconds),
            )) {
                database.memoDao().insertMemo(newer)
                val result = repo.updateMemo(original.identifier, content = "stale", visibility = MemoVisibility.PUBLIC,
                    original = original, deferPush = true)
                assertEquals(409, (result as? ApiResult.Failure.Error)?.statusCode)
                assertEquals(newer, database.memoDao().getMemoById(original.identifier, original.accountKey))
            }
            val fresh = requireNotNull(repo.getMemo(memo.identifier))
            assertEquals("fresh", success(repo.updateMemo(fresh.identifier, content = "fresh",
                original = fresh, deferPush = true)).content)
        }
    }

    @Test fun closedRepositoryIgnoresLatePersonalSync() = checkLateSync(null)

    @Test fun probeReadsNormalArchivedAndSpaceWithoutApplyingEitherSide() = runBlocking {
        val space = MemoSpace("spaces/home", "Home")
        val pending = success(repository.createMemo("local", MemoVisibility.PRIVATE, emptyList(), deferPush = true))
        val dao = database.memoDao()
        val before = dao.getAllMemosForSync(account.accountKey())
        remote["memos/server"] = MemosV1Memo("memos/server", MemosV1State.NORMAL, content = "remote", space = space.name)
        val original = remote.toMap()
        var reads = 0
        beforeList = { reads++ }
        var published = false
        onUserSynced = { published = true }
        success(repository.probeSync())
        success(repository.probeSync(space))
        assertEquals(3, reads)
        assertFalse(published)
        assertEquals(original, remote)
        assertEquals(before, dao.getAllMemosForSync(account.accountKey()))
        assertTrue(requireNotNull(repository.getMemo(pending.identifier)).needsSync)
        assertTrue(database.spaceMemoDao().getSpaceMemosForSync(account.accountKey(), space.name).isEmpty())
    }

    @Test fun autoSyncChecksCompatibilityAndDoesNotThrottleAfterReadOnlyProbe() = runBlocking {
        val settings = object : DataStore<Settings> {
            override val data = MutableStateFlow(Settings())
            override suspend fun updateData(transform: suspend (Settings) -> Settings): Settings =
                transform(data.value).also { data.value = it }
        }
        val clients = object : PlatformHttpClientFactory {
            override fun createMemosV1Api(host: String, accessToken: String?) = api
            override fun createMemosV0Api(host: String, accessToken: String?) = error("Unexpected V0 request")
        }
        val tokens = object : TokenStorage {
            override fun saveToken(accountKey: String, accessToken: String) = Unit
            override fun getToken(accountKey: String) = "test"
            override fun removeToken(accountKey: String) = Unit
        }
        val accounts = AccountService(settings, clients, database, FileStorage(ApplicationProvider.getApplicationContext()), tokens)
        accounts.addAccount(account)
        val service = MemoService(accounts)
        val repo = service.getRepository() as SyncingRepository
        try {
            // Seed the pending row without starting a separate deferred push timer.
            database.memoDao().insertMemo(MemoEntity(
                identifier = "queued", accountKey = account.accountKey(), content = "queued",
                date = tick, visibility = MemoVisibility.PRIVATE, pinned = false,
            ))
            for (version in listOf("0.20.0", "99.1.0", "")) {
                serverVersion = version
                assertEquals(MemoService.SyncMode.READ_ONLY, success(service.sync(false)))
                assertEquals(MemoService.SyncMode.READ_ONLY, success(service.syncSpace(repo, MemoSpace("spaces/a", "A"))))
                assertTrue(remote.isEmpty())
            }
            beforeList = { error("Unexpected server response") }
            assertTrue(service.sync(false) is ApiResult.Failure)
            assertTrue(remote.isEmpty())
            beforeList = {}
            serverVersion = "0.31.0"
            assertEquals(MemoService.SyncMode.FULL, success(service.sync(false)))
            assertEquals("queued", remote.values.single().content)
        } finally {
            repo.close()
        }
    }

    @Test fun replayedDraftCannotDuplicateOrOverwriteCommittedMemo() = runBlocking {
        val local = LocalDatabaseRepository(database.memoDao(), FileStorage(ApplicationProvider.getApplicationContext()))
        for ((index, repo) in listOf(local, repository).withIndex()) {
            val id = "draft-$index"
            success(repo.createMemo("posted", MemoVisibility.PRIVATE, emptyList(), deferPush = true, draftIdentifier = id))
            val replay = repo.createMemo("stale", MemoVisibility.PUBLIC, emptyList(), deferPush = true, draftIdentifier = id)
            assertTrue(replay is ApiResult.Failure)
            assertEquals("posted", success(repo.listMemos()).single().content)
            assertEquals(MemoVisibility.PRIVATE, repo.getMemo(id)?.visibility)
        }
    }

    @Test fun closedRepositoryIgnoresLateSpaceSync() = checkLateSync(MemoSpace("spaces/home", "Home"))

    @Test fun closingWhileUserRefreshWaitsForAccountLockDoesNotDeadlock() = runBlocking {
        val accountLock = Mutex()
        val requested = CompletableDeferred<Unit>()
        onUserSynced = {
            requested.complete(Unit)
            accountLock.withLock { fail("Callback entered the closed account") }
        }
        val sync = accountLock.withLock {
            val pending = async { repository.sync() }
            withTimeout(10_000) { requested.await() }
            val closing = async { repository.close() }
            withTimeout(10_000) { closing.await() }
            pending
        }
        sync.join()
        assertTrue(sync.isCancelled)
    }

    private fun checkLateSync(space: MemoSpace?) = runBlocking {
        val requested = CountDownLatch(1)
        val resume = CountDownLatch(1)
        remote["memos/late"] = MemosV1Memo("memos/late", MemosV1State.NORMAL, content = "late",
            createTime = tick, updateTime = tick, space = space?.name)
        beforeList = {
            requested.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
        }
        val sync = async(Dispatchers.Default) {
            if (space == null) repository.sync() else repository.syncSpace(space)
        }
        assertTrue(requested.await(10, TimeUnit.SECONDS))
        val closing = async(start = CoroutineStart.UNDISPATCHED) { repository.close() }
        try {
            assertFalse("Close returned while the request was blocked", closing.isCompleted)
        } finally {
            resume.countDown()
        }
        withTimeout(10_000) { closing.await() }
        assertTrue(database.memoDao().getAllMemosForSync(account.accountKey()).isEmpty())
        if (space != null) assertTrue(database.spaceMemoDao().getSpaceMemosForSync(account.accountKey(), space.name).isEmpty())
        database.memoDao().deleteMemosByAccount(account.accountKey())
        database.spaceMemoDao().deleteByAccount(account.accountKey())
        sync.join()
        assertTrue(sync.isCancelled)
        // Stale callers that already captured this repository cannot start another sync.
        val retry = async { if (space == null) repository.sync() else repository.syncSpace(space) }
        retry.join()
        assertTrue(retry.isCancelled)
        assertTrue(database.memoDao().getAllMemosForSync(account.accountKey()).isEmpty())
        if (space != null) assertTrue(database.spaceMemoDao().getSpaceMemosForSync(account.accountKey(), space.name).isEmpty())
    }

    private suspend fun verifyAttachmentRollback(repo: AbstractMemoRepository, key: String) {
        val dao = database.memoDao()
        val sql = database.openHelper.writableDatabase
        val photos = listOf("first", "second").map { name ->
            ResourceEntity("$key-$name", accountKey = key, date = Clock.System.now(), filename = name,
                uri = "file:///$name", mimeType = "image/png").also { dao.insertResource(it) }
        }
        val failSecond = """
            CREATE TRIGGER fail_second BEFORE INSERT ON resources
            WHEN NEW.filename = 'second' AND NEW.memoId IS NOT NULL
            BEGIN SELECT RAISE(ABORT, 'second attachment failed'); END
        """.trimIndent()
        sql.execSQL(failSecond)
        assertTrue(repo.createMemo("new", MemoVisibility.PRIVATE, photos, deferPush = true) is ApiResult.Failure)
        assertTrue(dao.getAllMemosForSync(key).isEmpty())
        assertTrue(dao.getAllResources(key).all { it.memoId == null })
        sql.execSQL("DROP TRIGGER fail_second")

        val memo = success(repo.createMemo("new", MemoVisibility.PRIVATE, photos, deferPush = true))
        assertEquals(2, memo.resources.size)
        assertEquals(1, dao.getAllMemosForSync(key).size)
        val more = photos.map { it.copy(identifier = it.identifier + "-extra").also { row -> dao.insertResource(row) } }
        sql.execSQL(failSecond)
        assertTrue(repo.updateMemo(memo.identifier, content = "edit", resources = more,
            appendResources = true, deferPush = true) is ApiResult.Failure)
        assertEquals("new", repo.getMemo(memo.identifier)?.content)
        assertEquals(2, dao.getMemoResources(memo.identifier, key).size)
        assertTrue(more.all { dao.getResourceById(it.identifier, key)?.memoId == null })
        sql.execSQL("DROP TRIGGER fail_second")
        val saved = success(repo.updateMemo(memo.identifier, content = "edit", resources = more,
            appendResources = true, deferPush = true))
        assertEquals("edit", saved.content)
        assertEquals((photos + more).map { it.identifier }.toSet(), saved.resources.map { it.identifier }.toSet())
    }

    @Test fun locationCreatesPullsEditsAndRemovesAcrossSync() = runBlocking {
        val home = MemoLocation("Home", -1.234567, 2.345678)
        val memo = success(repository.createMemo("note", MemoVisibility.PRIVATE, emptyList(), deferPush = true, location = home))
        success(repository.sync())
        assertEquals(home, remote.values.single().location)
        assertEquals(home, repository.getMemo(memo.identifier)?.location)
        assertFalse(requireNotNull(repository.getMemo(memo.identifier)).needsSync)

        val office = MemoLocation("Office", 0.0, 0.0)
        val serverMemo = remote.values.single()
        remote[serverMemo.name] = serverMemo.copy(location = office, updateTime = nextTime())
        success(repository.sync())
        assertEquals(office, repository.getMemo(memo.identifier)?.location)

        success(repository.updateMemo(memo.identifier, pinned = true, deferPush = true))
        success(repository.sync())
        assertEquals(office, remote.values.single().location)

        success(repository.updateMemo(memo.identifier, location = MemoLocationChange(home), deferPush = true))
        success(repository.sync())
        assertEquals(home, remote.values.single().location)

        success(repository.updateMemo(memo.identifier, location = MemoLocationChange(null), deferPush = true))
        success(repository.sync())
        assertNull(remote.values.single().location)
        assertNull(repository.getMemo(memo.identifier)?.location)
        assertEquals(1, remote.size)
    }

    @Test fun spacePlacementSurvivesOfflineEditsAndCanBeRemoved() = runBlocking {
        val family = "spaces/family"
        val project = "spaces/project"
        val memo = success(repository.createMemo("shared note", MemoVisibility.SPACE, emptyList(), deferPush = true, space = family))
        assertEquals(family, repository.getMemo(memo.identifier)?.space)

        success(repository.sync())
        val serverMemo = remote.values.single()
        assertEquals(family, serverMemo.space)
        assertEquals(MemosVisibility.SPACE, serverMemo.visibility)
        remote[serverMemo.name] = serverMemo.copy(space = project, updateTime = nextTime())
        success(repository.sync())
        assertEquals(project, repository.getMemo(memo.identifier)?.space)

        success(repository.updateMemo(memo.identifier, visibility = MemoVisibility.PRIVATE, deferPush = true, space = ""))
        success(repository.sync())
        assertNull(remote.values.single().space)
        assertEquals(MemosVisibility.PRIVATE, remote.values.single().visibility)
        assertNull(repository.getMemo(memo.identifier)?.space)
    }

    @Test fun conflictingLocationEditsPreserveBothVersions() = runBlocking {
        val memo = success(repository.createMemo("note", MemoVisibility.PRIVATE, emptyList(), deferPush = true, location = MemoLocation("Initial", 1.0, 2.0)))
        success(repository.sync())
        val localLocation = MemoLocation("Phone", 3.0, 4.0)
        val serverLocation = MemoLocation("Web", 5.0, 6.0)
        success(repository.updateMemo(memo.identifier, location = MemoLocationChange(localLocation), deferPush = true))
        val serverMemo = remote.values.single()
        remote[serverMemo.name] = serverMemo.copy(location = serverLocation, updateTime = nextTime())
        success(repository.sync())
        assertEquals(setOf(localLocation, serverLocation), remote.values.map { it.location }.toSet())
        assertEquals(setOf(localLocation, serverLocation), success(repository.listMemos()).map { it.location }.toSet())
    }
}

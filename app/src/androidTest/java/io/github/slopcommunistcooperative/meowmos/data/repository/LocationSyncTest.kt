package io.github.slopcommunistcooperative.meowmos.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import kotlinx.coroutines.runBlocking
import io.github.slopcommunistcooperative.meowmos.data.api.*
import io.github.slopcommunistcooperative.meowmos.data.local.FileStorage
import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class LocationSyncTest {
    private lateinit var database: KubusDatabase
    private lateinit var repository: SyncingRepository
    private val account = Account.MemosV1(MemosAccount(remoteIdentifier = "users/a"))
    private val remote = linkedMapOf<String, MemosV1Memo>()
    // Memos stores memo timestamps as Unix seconds; Room stores them as milliseconds.
    private var tick = Instant.fromEpochSeconds(Clock.System.now().epochSeconds)
    private fun nextTime(): Instant = (tick + 1.seconds).also { tick = it }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KubusDatabase::class.java).build()
        val api = Proxy.newProxyInstance(MemosV1Api::class.java.classLoader, arrayOf(MemosV1Api::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentUser" -> ApiResult.Success(GetCurrentUserResponse(MemosV1User("users/a", username = "a")))
                "getUserSetting" -> ApiResult.Success(MemosV1UserSetting(MemosV1UserSettingGeneralSetting(memoVisibility = MemosVisibility.PRIVATE)))
                "listMemos" -> ApiResult.Success(ListMemosResponse(remote.values.filter { it.state == args[2] }, null))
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
            deferredPushDelayMillis = 600_000)
    }

    @After fun tearDown() {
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

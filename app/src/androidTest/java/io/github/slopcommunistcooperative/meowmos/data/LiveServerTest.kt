package io.github.slopcommunistcooperative.meowmos.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.slopcommunistcooperative.meowmos.data.local.FileStorage
import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.model.getOrThrow
import io.github.slopcommunistcooperative.meowmos.data.module.AndroidHttpClientFactory
import io.github.slopcommunistcooperative.meowmos.data.platform.TokenStorage
import io.github.slopcommunistcooperative.meowmos.data.repository.MemosV1Repository
import io.github.slopcommunistcooperative.meowmos.data.repository.SyncingRepository
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Runs against a real, disposable Memos server (0.27 or later) and is skipped without one:
 * `-e memosUrl http://10.0.2.2:5230 -e memosToken <access token>`. It only touches memos it created.
 */
class LiveServerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val url = InstrumentationRegistry.getArguments().getString("memosUrl")
    private val token = InstrumentationRegistry.getArguments().getString("memosToken")
    private val run = UUID.randomUUID().toString().take(8)
    private val source = File(context.cacheDir, "live-server-test.txt")

    /** Requests for which the server's answer is dropped after it has done the work. */
    @Volatile private var loseAnswer: (method: String, path: String) -> Boolean = { _, _ -> false }

    private lateinit var database: KubusDatabase
    private lateinit var files: FileStorage
    private lateinit var account: Account.MemosV1
    private lateinit var phone: SyncingRepository
    private lateinit var desktop: MemosV1Repository

    @Before fun setUp() {
        assumeTrue("No test server given", url != null && token != null)
        source.writeText("attachment $run")
        database = Room.inMemoryDatabaseBuilder(context, KubusDatabase::class.java).build()
        files = FileStorage(context)
        val clients = AndroidHttpClientFactory(OkHttpClient.Builder().addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (loseAnswer(chain.request().method, chain.request().url.encodedPath)) {
                response.close()
                throw IOException("answer lost")
            }
            response
        }.build())
        val settings = object : DataStore<Settings> {
            override val data = MutableStateFlow(Settings())
            override suspend fun updateData(transform: suspend (Settings) -> Settings): Settings =
                transform(data.value).also { data.value = it }
        }
        val accounts = AccountService(settings, clients, database, files, object : TokenStorage {
            override fun saveToken(accountKey: String, accessToken: String) = Unit
            override fun getToken(accountKey: String) = token
            override fun removeToken(accountKey: String) = Unit
        })
        runBlocking {
            val user = clients.createMemosV1Api(url!!, token).getCurrentUser().getOrThrow().user!!
            account = Account.MemosV1(MemosAccount(host = url, accessToken = token!!, remoteIdentifier = user.name))
            accounts.addAccount(account)
            phone = accounts.getRepository() as SyncingRepository
        }
        desktop = MemosV1Repository(AndroidHttpClientFactory(OkHttpClient()).createMemosV1Api(url!!, token), account)
    }

    @After fun tearDown() {
        if (!::desktop.isInitialized) return
        loseAnswer = { _, _ -> false }
        runBlocking {
            phone.close()
            (mine() + mineInSpaces()).forEach { desktop.deleteMemo(it.remoteId) }
            files.deleteAccountFiles(account.accountKey())
        }
        database.close()
        source.delete()
    }

    private suspend fun mine(): List<Memo> =
        (desktop.listMemos().getOrThrow() + desktop.listArchivedMemos().getOrThrow()).filter { run in it.content }

    private suspend fun mineInSpaces(): List<Memo> = desktop.listSpaces().getOrNull().orEmpty()
        .flatMap { desktop.listSpaceMemos(it).getOrThrow() }.filter { run in it.content }

    private fun <T> io.github.slopcommunistcooperative.meowmos.data.model.ApiResult<T>.getOrNull(): T? =
        (this as? io.github.slopcommunistcooperative.meowmos.data.model.ApiResult.Success)?.data

    private suspend fun create(text: String): MemoEntity =
        phone.createMemo("$run $text", MemoVisibility.PRIVATE, emptyList()).getOrThrow()

    /** Waits for the background pushes; returns whether everything was uploaded. */
    private suspend fun settled(): Boolean {
        repeat(100) {
            delay(100)
            if (!phone.syncStatus.value.syncing && phone.syncStatus.value.unsyncedCount == 0) return true
        }
        return false
    }

    private suspend fun awaitFailedPush() {
        repeat(100) {
            delay(100)
            if (phone.syncStatus.value.errorMessage != null && !phone.syncStatus.value.syncing) return
        }
        error("The push did not fail")
    }

    @Test fun lostCreateAnswerLeavesOneMemo() = runBlocking {
        loseAnswer = { method, path -> method == "POST" && path.endsWith("/memos") }
        val memo = create("one")
        awaitFailedPush()
        assertEquals(1, mine().size)
        loseAnswer = { _, _ -> false }
        phone.updateMemo(memo.identifier, content = "$run one, continued")
        assertTrue(settled())
        assertEquals(listOf("$run one, continued"), mine().map { it.content })
    }

    @Test fun lostUpdateAnswerIsNotAConflict() = runBlocking {
        val memo = create("base")
        assertTrue(settled())
        loseAnswer = { method, _ -> method == "PATCH" }
        phone.updateMemo(memo.identifier, content = "$run first")
        awaitFailedPush()
        loseAnswer = { _, _ -> false }
        phone.updateMemo(memo.identifier, content = "$run second")
        assertTrue(settled())
        assertEquals(listOf("$run second"), mine().map { it.content })
    }

    @Test fun editsOnBothSidesAreBothKept() = runBlocking {
        val memo = create("base")
        assertTrue(settled())
        delay(1100) // Servers keep whole seconds.
        desktop.updateMemo(mine().single().remoteId, content = "$run desktop").getOrThrow()
        phone.updateMemo(memo.identifier, content = "$run phone")
        assertTrue(settled())
        phone.sync().getOrThrow()
        assertEquals(setOf("$run desktop", "$run phone"), mine().map { it.content }.toSet())
        assertEquals(2, phone.listMemos().getOrThrow().count { run in it.content })
    }

    @Test fun attachmentAndDeleteReachTheServer() = runBlocking {
        val memo = create("file")
        assertTrue(settled())
        phone.createResource("note.txt", "text/plain", PlatformUri(Uri.fromFile(source).toString()), memo.identifier).getOrThrow()
        assertTrue(settled())
        assertEquals(listOf("note.txt"), mine().single().resources.map { it.filename })
        phone.updateMemo(memo.identifier, content = "$run edited")
        assertTrue(settled())
        assertEquals(listOf("note.txt"), mine().single().resources.map { it.filename })
        phone.deleteMemo(memo.identifier).getOrThrow()
        assertTrue(settled())
        assertTrue(mine().isEmpty())
        assertNull(phone.getMemo(memo.identifier))
    }

    @Test fun attachmentPickedForASpaceMemoIsLinked() = runBlocking {
        val space = desktop.listSpaces().getOrNull()?.firstOrNull()
        assumeTrue("The server has no space", space != null)
        val remote = desktop.createMemo("$run space", MemoVisibility.SPACE, emptyList(), space = space!!.name).getOrThrow()
        phone.syncSpace(space).getOrThrow()
        val staged = phone.createResource("note.txt", "text/plain", PlatformUri(Uri.fromFile(source).toString()), null, deferUpload = true).getOrThrow()
        delay(1100)
        phone.attachToSpaceMemo(remote.remoteId, listOf(staged.identifier)).getOrThrow()
        val touched = desktop.getMemo(remote.remoteId).getOrThrow()
        assertEquals(listOf("note.txt"), touched.resources.map { it.filename })
        assertTrue("Other devices must see a change", touched.updatedAt!! > remote.updatedAt!!)
        phone.updateSpaceMemo(remote.remoteId, content = "$run space edited").getOrThrow()
        assertTrue(settled())
        val saved = desktop.getMemo(remote.remoteId).getOrThrow()
        assertEquals("$run space edited", saved.content)
        assertEquals(listOf("note.txt"), saved.resources.map { it.filename })
        assertEquals(listOf("note.txt"), phone.getSpaceMemo(remote.remoteId)!!.parsedResources.map { it.filename })
    }
}

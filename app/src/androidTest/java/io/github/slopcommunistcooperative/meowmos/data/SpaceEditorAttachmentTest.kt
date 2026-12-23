package io.github.slopcommunistcooperative.meowmos.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.slopcommunistcooperative.meowmos.data.api.CreateResourceRequest
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Resource
import io.github.slopcommunistcooperative.meowmos.data.local.FileStorage
import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.model.getOrThrow
import io.github.slopcommunistcooperative.meowmos.data.platform.AttachmentMetadataResolver
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformHttpClientFactory
import io.github.slopcommunistcooperative.meowmos.data.platform.ResolvedAttachmentMetadata
import io.github.slopcommunistcooperative.meowmos.data.platform.TokenStorage
import io.github.slopcommunistcooperative.meowmos.data.platform.WidgetRefresher
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import io.github.slopcommunistcooperative.meowmos.viewmodel.MemoInputViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import kotlin.time.Clock

class SpaceEditorAttachmentTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val account = Account.MemosV1(MemosAccount(host = "https://example.invalid", accessToken = "t", remoteIdentifier = "users/1"))
    private val uploads = mutableListOf<CreateResourceRequest>()
    private var uploadWorks = false

    private val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MemosV1Api::class.java)) { _, method, args ->
        val body = args?.firstOrNull()
        if (method.name.startsWith("createResource") && body is CreateResourceRequest && uploadWorks) {
            uploads += body
            ApiResult.Success(MemosV1Resource(name = "attachments/1", filename = body.filename, createTime = Clock.System.now()))
        } else {
            ApiResult.Failure.Error(500, "refused")
        }
    } as MemosV1Api

    @Test fun pickedFileEndsUpOnTheSpaceMemo() = runBlocking {
        val source = File(context.cacheDir, "space-editor-test.txt").apply { writeText("attachment") }
        val database = Room.inMemoryDatabaseBuilder(context, KubusDatabase::class.java).build()
        val files = FileStorage(context)
        val settings = object : DataStore<Settings> {
            override val data = MutableStateFlow(Settings())
            override suspend fun updateData(transform: suspend (Settings) -> Settings): Settings =
                transform(data.value).also { data.value = it }
        }
        val accounts = AccountService(settings, object : PlatformHttpClientFactory {
            override fun createMemosV1Api(host: String, accessToken: String?) = api
            override fun createMemosV0Api(host: String, accessToken: String?) = error("Unexpected request")
        }, database, files, object : TokenStorage {
            override fun saveToken(accountKey: String, accessToken: String) = Unit
            override fun getToken(accountKey: String) = "t"
            override fun removeToken(accountKey: String) = Unit
        })
        try {
            accounts.addAccount(account)
            val now = Clock.System.now()
            database.spaceMemoDao().upsert(SpaceMemoEntity(account.accountKey(), "memos/s", "spaces/home", "text", now,
                MemoVisibility.SPACE, false, lastModified = now, lastSyncedAt = now))
            val state = SavedStateHandle()
            withContext(Dispatchers.Main) {
                val editor = editor(accounts, settings, state)
                editor.beginSpaceEditing(checkNotNull(database.spaceMemoDao().getByRemoteId(account.accountKey(), "memos/s")))
                editor.upload(PlatformUri(Uri.fromFile(source).toString()), null).getOrThrow()

                assertTrue(editor.attachToSpaceMemo("memos/s") is ApiResult.Failure)
                assertEquals(1, editor.uploadResources.value.size)

                uploadWorks = true
                editor.attachToSpaceMemo("memos/s").getOrThrow()
                assertFalse(editor.hasAttachmentChanges)
            }
            assertEquals(listOf("memos/s"), uploads.map { it.memo })
            val row = checkNotNull(database.spaceMemoDao().getByRemoteId(account.accountKey(), "memos/s"))
            assertEquals(listOf("note.txt"), row.parsedResources.map { it.filename })
            assertTrue(database.memoDao().getAllResources(account.accountKey()).isEmpty())

            // After process death the text still counts as written on the version first opened.
            withContext(Dispatchers.Main) {
                val restored = editor(accounts, settings, state)
                restored.beginSpaceEditing(row.copy(content = "newer"))
                assertEquals("text", restored.spaceMemoOriginal?.content)
            }
        } finally {
            accounts.getRepository().close()
            files.deleteAccountFiles(account.accountKey())
            database.close()
            source.delete()
        }
    }

    private fun editor(accounts: AccountService, settings: DataStore<Settings>, state: SavedStateHandle) = MemoInputViewModel(
        MemoService(accounts), accounts, settings,
        object : WidgetRefresher { override suspend fun refresh() = Unit },
        object : AttachmentMetadataResolver {
            override fun resolve(uri: PlatformUri) = ResolvedAttachmentMetadata("note.txt", "text/plain")
        },
        state,
    )
}

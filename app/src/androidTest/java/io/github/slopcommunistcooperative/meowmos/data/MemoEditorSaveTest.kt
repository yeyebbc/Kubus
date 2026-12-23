package io.github.slopcommunistcooperative.meowmos.data

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.slopcommunistcooperative.meowmos.data.local.FileStorage
import io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.LocalAccount
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.model.getOrThrow
import io.github.slopcommunistcooperative.meowmos.data.platform.ResolvedAttachmentMetadata
import io.github.slopcommunistcooperative.meowmos.data.platform.AttachmentMetadataResolver
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformHttpClientFactory
import io.github.slopcommunistcooperative.meowmos.data.platform.TokenStorage
import io.github.slopcommunistcooperative.meowmos.data.platform.WidgetRefresher
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import io.github.slopcommunistcooperative.meowmos.viewmodel.MemoInputViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.time.Clock

/** The editor against a real database: Discard must undo everything, Save must lose nothing. */
class MemoEditorSaveTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val key = Account.Local().accountKey()
    private lateinit var database: KubusDatabase
    private lateinit var service: MemoService
    private lateinit var accounts: AccountService
    private val settings = object : DataStore<Settings> {
        override val data = MutableStateFlow(Settings())
        override suspend fun updateData(transform: suspend (Settings) -> Settings): Settings =
            transform(data.value).also { data.value = it }
    }
    private val source = File(context.cacheDir, "editor-test.txt")

    @Before fun setUp() = runBlocking {
        source.writeText("attachment")
        database = Room.inMemoryDatabaseBuilder(context, KubusDatabase::class.java).build()
        val clients = object : PlatformHttpClientFactory {
            override fun createMemosV1Api(host: String, accessToken: String?) = error("Unexpected request")
            override fun createMemosV0Api(host: String, accessToken: String?) = error("Unexpected request")
        }
        val tokens = object : TokenStorage {
            override fun saveToken(accountKey: String, accessToken: String) = Unit
            override fun getToken(accountKey: String): String? = null
            override fun removeToken(accountKey: String) = Unit
        }
        accounts = AccountService(settings, clients, database, FileStorage(context), tokens)
        accounts.addAccount(Account.Local(LocalAccount()))
        service = MemoService(accounts)
    }

    @After fun tearDown() {
        database.close()
        source.delete()
    }

    private fun editor(state: SavedStateHandle = SavedStateHandle()) = MemoInputViewModel(
        service, accounts, settings,
        object : WidgetRefresher { override suspend fun refresh() = Unit },
        object : AttachmentMetadataResolver {
            override fun resolve(uri: PlatformUri) = ResolvedAttachmentMetadata("note.txt", "text/plain")
        },
        state,
    )

    private suspend fun storedMemo(): MemoEntity {
        val repository = service.getRepository()
        val memo = repository.createMemo("base", MemoVisibility.PRIVATE, emptyList()).getOrThrow()
        repository.createResource("old.txt", "text/plain", PlatformUri(Uri.fromFile(source).toString()), memo.identifier)
        return requireNotNull(repository.getMemo(memo.identifier))
    }

    private fun fileOf(resource: ResourceEntity) = File(requireNotNull(Uri.parse(resource.localUri).path))

    private suspend fun MemoInputViewModel.attach() =
        upload(PlatformUri(Uri.fromFile(source).toString()), null).getOrThrow()

    private fun onMain(block: suspend () -> Unit) = runBlocking { withContext(Dispatchers.Main) { block() } }

    @Test fun discardKeepsRemovedAttachmentAndDropsNewOne() = onMain {
        val memo = storedMemo()
        val editor = editor()
        editor.beginEditing(memo)
        editor.loadAttachments(memo.resources)
        editor.deleteResource(memo.resources.single().identifier).join()
        val added = editor.attach()
        assertEquals(listOf(added.identifier), editor.uploadResources.value.map { it.identifier })
        assertTrue(editor.hasAttachmentChanges)

        editor.discardAttachmentChanges()
        kotlinx.coroutines.delay(500)

        assertEquals(memo.resources, service.getRepository().getMemo(memo.identifier)?.resources)
        assertTrue(fileOf(memo.resources.single()).exists())
        assertNull(database.memoDao().getResourceById(added.identifier, key))
        assertFalse(fileOf(added).exists())
    }

    @Test fun saveAppliesAttachmentChangesEvenAfterProcessDeath() = onMain {
        val memo = storedMemo()
        val state = SavedStateHandle()
        val before = editor(state)
        before.beginEditing(memo)
        before.loadAttachments(memo.resources)
        before.deleteResource(memo.resources.single().identifier).join()
        val added = before.attach()

        val restored = editor(state)
        restored.loadAttachments(memo.resources)
        assertEquals(listOf(added.identifier), restored.uploadResources.value.map { it.identifier })
        val saved = restored.editMemo(memo.identifier, "edited", MemoVisibility.PRIVATE, emptyList()).getOrThrow()

        assertEquals(memo.identifier, saved.identifier)
        val stored = requireNotNull(service.getRepository().getMemo(memo.identifier))
        assertEquals("edited", stored.content)
        assertEquals(listOf(added.identifier), stored.resources.map { it.identifier })
        assertFalse(restored.hasAttachmentChanges)
    }

    @Test fun textPulledWhileEditingIsKeptAndEditBecomesACopy() = onMain {
        val memo = storedMemo()
        val editor = editor()
        editor.beginEditing(memo)
        editor.loadAttachments(memo.resources)
        database.memoDao().insertMemo(memo.copy(content = "pulled", lastModified = Clock.System.now()))

        val saved = editor.editMemo(memo.identifier, "typed", MemoVisibility.PRIVATE, emptyList()).getOrThrow()

        assertNotEquals(memo.identifier, saved.identifier)
        assertEquals("typed", saved.content)
        val original = requireNotNull(service.getRepository().getMemo(memo.identifier))
        assertEquals("pulled", original.content)
        assertEquals(memo.resources, original.resources)
        // Autosave continues in the copy instead of making another one on every key press.
        editor.autosaveIdentifier = saved.identifier
        assertEquals(saved.identifier, editor.autosave("typed more", MemoVisibility.PRIVATE, emptyList()).getOrThrow().identifier)
        assertEquals(2, database.memoDao().getAllMemos(key).size)
    }

    @Test fun visibilityNarrowedWhileEditingStaysNarrow() = onMain {
        val memo = storedMemo().copy(visibility = MemoVisibility.PUBLIC)
        database.memoDao().insertMemo(memo)
        val editor = editor()
        editor.beginEditing(memo)
        database.memoDao().insertMemo(memo.copy(visibility = MemoVisibility.PRIVATE, lastModified = Clock.System.now()))
        val saved = editor.editMemo(memo.identifier, "typed", MemoVisibility.PUBLIC, emptyList()).getOrThrow()
        assertEquals("typed", saved.content)
        assertEquals(MemoVisibility.PRIVATE, saved.visibility)
    }
}

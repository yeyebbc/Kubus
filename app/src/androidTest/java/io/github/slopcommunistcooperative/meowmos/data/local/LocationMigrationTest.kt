package io.github.slopcommunistcooperative.meowmos.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoField
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LocationMigrationTest {
    @Test fun migratesExistingNotesAndAttachmentsWithoutLosingData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "location-migration-${UUID.randomUUID()}"
        createDatabase(context, name, version = 1) { db ->
            db.execSQL("INSERT INTO memos(identifier, accountKey, content, date, visibility, pinned, archived, needsSync, isDeleted, lastModified) VALUES ('old', 'local', 'keep me', 1000, 'PRIVATE', 1, 0, 0, 0, 1000)")
            db.execSQL("INSERT INTO resources(identifier, accountKey, date, filename, uri, memoId) VALUES ('file', 'local', 1000, 'file.txt', 'file:///test', 'old')")
        }
        val database = Room.databaseBuilder(context, KubusDatabase::class.java, name)
            .addMigrations(*KubusDatabase.ALL_MIGRATIONS).build()
        try {
            val memo = requireNotNull(database.memoDao().getMemoById("old", "local"))
            assertEquals("keep me", memo.content)
            assertTrue(memo.pinned)
            assertNull(memo.location)
            assertNull(memo.space)
            assertEquals("file", database.memoDao().getMemoResources("old", "local").single().identifier)
            val location = MemoLocation("Origin", 0.0, 0.0)
            database.memoDao().insertMemo(memo.copy(location = location))
            assertEquals(location, database.memoDao().getMemoById("old", "local")?.location)
            database.memoDao().insertMemo(memo.copy(location = null))
            assertNull(database.memoDao().getMemoById("old", "local")?.location)
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun pendingSpaceEditsStillPushEveryFieldAfterUpgrade() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "space-migration-${UUID.randomUUID()}"
        createDatabase(context, name, version = 4) { db ->
            for ((id, pending) in listOf("clean" to 0, "pending" to 1)) db.execSQL(
                "INSERT INTO space_memos(accountKey, remoteId, space, content, date, visibility, pinned, archived, resourcesJson, " +
                    "needsSync, isDeleted, lastModified, resourcesEdited, hasConflict) " +
                    "VALUES ('k', '$id', 'spaces/a', 'keep me', 1000, 'PRIVATE', 0, 0, '[]', $pending, 0, 1000, 0, 0)"
            )
        }
        val database = Room.databaseBuilder(context, KubusDatabase::class.java, name)
            .addMigrations(*KubusDatabase.ALL_MIGRATIONS).build()
        try {
            val dao = database.spaceMemoDao()
            assertEquals(0, requireNotNull(dao.getByRemoteId("k", "clean")).editedFields)
            val pending = requireNotNull(dao.getByRemoteId("k", "pending"))
            assertEquals("keep me", pending.content)
            assertTrue(listOf(SpaceMemoField.VISIBILITY, SpaceMemoField.PINNED, SpaceMemoField.ARCHIVED,
                SpaceMemoField.LOCATION, SpaceMemoField.SPACE).all(pending::hasEdited))
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    private fun createDatabase(context: Context, name: String, version: Int, insert: (SQLiteDatabase) -> Unit) {
        val testContext = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
        val schema = testContext.assets.open("io.github.slopcommunistcooperative.meowmos.data.local.KubusDatabase/$version.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject.getValue("database").jsonObject
        }
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            schema.getValue("entities").jsonArray.forEach { entity ->
                val definition = entity.jsonObject
                val tableName = definition.getValue("tableName").jsonPrimitive.content
                db.execSQL(definition.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
                definition.getValue("indices").jsonArray.forEach { index ->
                    db.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
                }
            }
            insert(db)
            db.version = version
        }
    }
}

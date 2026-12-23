package io.github.slopcommunistcooperative.meowmos.data.local

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import io.github.slopcommunistcooperative.meowmos.data.local.dao.MemoDao
import io.github.slopcommunistcooperative.meowmos.data.local.dao.SpaceMemoDao
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity

@Database(
    entities = [MemoEntity::class, ResourceEntity::class, SpaceMemoEntity::class],
    version = 5,
)
@TypeConverters(Converters::class)
@ConstructedBy(KubusDatabaseConstructor::class)
abstract class KubusDatabase : RoomDatabase() {
    abstract fun memoDao(): MemoDao
    abstract fun spaceMemoDao(): SpaceMemoDao

    companion object {
        const val DATABASE_NAME = "meowmos_database_localfirst"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE memos ADD COLUMN location_placeholder TEXT")
                connection.execSQL("ALTER TABLE memos ADD COLUMN location_latitude REAL")
                connection.execSQL("ALTER TABLE memos ADD COLUMN location_longitude REAL")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE memos ADD COLUMN space TEXT")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `space_memos` (
                        `accountKey` TEXT NOT NULL,
                        `remoteId` TEXT NOT NULL,
                        `space` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `date` INTEGER NOT NULL,
                        `visibility` TEXT NOT NULL,
                        `pinned` INTEGER NOT NULL,
                        `archived` INTEGER NOT NULL,
                        `creatorId` TEXT,
                        `creatorName` TEXT,
                        `resourcesJson` TEXT NOT NULL,
                        `needsSync` INTEGER NOT NULL,
                        `isDeleted` INTEGER NOT NULL,
                        `lastModified` INTEGER NOT NULL,
                        `lastSyncedAt` INTEGER,
                        `baseContent` TEXT,
                        `resourcesEdited` INTEGER NOT NULL,
                        `hasConflict` INTEGER NOT NULL,
                        `conflictRemoteContent` TEXT,
                        `conflictRemoteUpdatedAt` INTEGER,
                        `conflictRemoteVisibility` TEXT,
                        `conflictRemotePinned` INTEGER,
                        `syncError` TEXT,
                        `location_placeholder` TEXT,
                        `location_latitude` REAL,
                        `location_longitude` REAL,
                        PRIMARY KEY(`accountKey`, `remoteId`)
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_space_memos_accountKey_space` ON `space_memos` (`accountKey`, `space`)"
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE space_memos ADD COLUMN editedFields INTEGER NOT NULL DEFAULT 0")
                // Version 4 did not record which fields changed, so keep every pending one.
                connection.execSQL("UPDATE space_memos SET editedFields = 31 WHERE needsSync = 1")
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
        )
    }
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object KubusDatabaseConstructor : RoomDatabaseConstructor<KubusDatabase> {
    override fun initialize(): KubusDatabase
}

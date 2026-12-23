package io.github.slopcommunistcooperative.meowmos.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.Resource
import io.github.slopcommunistcooperative.meowmos.data.model.User
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Instant

object SpaceMemoField {
    const val VISIBILITY = 1
    const val PINNED = 2
    const val ARCHIVED = 4
    const val LOCATION = 8
    const val SPACE = 16
}

@Entity(
    tableName = "space_memos",
    primaryKeys = ["accountKey", "remoteId"],
    indices = [
        Index(value = ["accountKey", "space"]),
    ],
)
data class SpaceMemoEntity(
    val accountKey: String,
    val remoteId: String,
    val space: String,
    val content: String,
    val date: Instant,
    val visibility: MemoVisibility,
    val pinned: Boolean,
    val archived: Boolean = false,
    val creatorId: String? = null,
    val creatorName: String? = null,
    @Embedded(prefix = "location_")
    val location: MemoLocation? = null,
    val resourcesJson: String = "[]",
    val needsSync: Boolean = false,
    val isDeleted: Boolean = false,
    val lastModified: Instant = Clock.System.now(),
    val lastSyncedAt: Instant? = null,
    val baseContent: String? = null,
    val resourcesEdited: Boolean = false,
    val hasConflict: Boolean = false,
    val conflictRemoteContent: String? = null,
    val conflictRemoteUpdatedAt: Instant? = null,
    val conflictRemoteVisibility: String? = null,
    val conflictRemotePinned: Boolean? = null,
    val syncError: String? = null,
    /** [SpaceMemoField] bits the user changed since the last sync; only these may be pushed. */
    @ColumnInfo(defaultValue = "0")
    val editedFields: Int = 0,
) {
    fun hasEdited(field: Int): Boolean = editedFields and field != 0

    @delegate:Ignore
    val parsedResources: List<Resource> by lazy { decodeSpaceResources(resourcesJson) }

    val parsedConflictVisibility: MemoVisibility?
        get() = conflictRemoteVisibility?.let { name ->
            MemoVisibility.entries.firstOrNull { it.name == name }
        }

    fun toMemo(): Memo = Memo(
        remoteId = remoteId,
        content = content,
        date = date,
        pinned = pinned,
        visibility = visibility,
        resources = parsedResources,
        tags = emptyList(),
        creator = creatorName?.let { name ->
            User(identifier = creatorId ?: name, name = name)
        },
        archived = archived,
        updatedAt = lastSyncedAt,
        location = location,
        space = space.ifEmpty { null },
        accountKey = accountKey,
    )
}

@Serializable
private data class PersistedSpaceResource(
    val remoteId: String,
    val dateEpochMilli: Long,
    val filename: String,
    val mimeType: String? = null,
    val uri: String,
    val localUri: String? = null,
)

private val spaceResourceJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal fun encodeSpaceResources(resources: List<Resource>): String {
    if (resources.isEmpty()) return "[]"
    return spaceResourceJson.encodeToString(
        resources.map {
            PersistedSpaceResource(
                remoteId = it.remoteId,
                dateEpochMilli = it.date.toEpochMilliseconds(),
                filename = it.filename,
                mimeType = it.mimeType,
                uri = it.uri,
                localUri = it.localUri,
            )
        }
    )
}

internal fun decodeSpaceResources(raw: String): List<Resource> {
    if (raw.isBlank() || raw == "[]") return emptyList()
    return runCatching {
        spaceResourceJson.decodeFromString<List<PersistedSpaceResource>>(raw).map {
            Resource(
                remoteId = it.remoteId,
                date = Instant.fromEpochMilliseconds(it.dateEpochMilli),
                filename = it.filename,
                mimeType = it.mimeType,
                uri = it.uri,
                localUri = it.localUri,
            )
        }
    }.getOrDefault(emptyList())
}

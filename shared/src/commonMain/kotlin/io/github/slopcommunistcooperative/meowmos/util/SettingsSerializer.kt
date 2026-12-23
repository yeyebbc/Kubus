package io.github.slopcommunistcooperative.meowmos.util

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import kotlinx.serialization.json.Json
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.SYSTEM

object SettingsSerializer : OkioSerializer<Settings> {
    override val defaultValue: Settings = Settings()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        // A value this version does not know falls back to its default instead of failing the file.
        coerceInputValues = true
    }

    override suspend fun readFrom(source: BufferedSource): Settings {
        return try {
            val content = source.readUtf8()
            if (content.isBlank()) {
                defaultValue
            } else {
                json.decodeFromString<Settings>(content)
            }
        } catch (exception: IllegalArgumentException) { // includes SerializationException
            throw CorruptionException("Cannot read settings data.", exception)
        }
    }

    override suspend fun writeTo(
        t: Settings,
        sink: BufferedSink,
    ) {
        sink.writeUtf8(json.encodeToString(t))
    }
}

/** Unreadable settings are replaced by defaults, after keeping a copy beside them as `*.corrupt`. */
fun createSettingsDataStore(producePath: () -> Path): DataStore<Settings> =
    DataStoreFactory.create(
        storage = OkioStorage(
            fileSystem = FileSystem.SYSTEM,
            serializer = SettingsSerializer,
            producePath = producePath,
        ),
        corruptionHandler = ReplaceFileCorruptionHandler {
            val file = producePath()
            runCatching { FileSystem.SYSTEM.copy(file, file.parent!! / "${file.name}.corrupt") }
            Settings()
        },
    )

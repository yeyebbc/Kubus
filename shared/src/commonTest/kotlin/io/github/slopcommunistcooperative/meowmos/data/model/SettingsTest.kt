package io.github.slopcommunistcooperative.meowmos.data.model

import io.github.slopcommunistcooperative.meowmos.util.SettingsSerializer
import io.github.slopcommunistcooperative.meowmos.util.createSettingsDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import okio.SYSTEM
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsTest {
    @Test fun oldSettingsDefaultToStaticKubusColors() = runTest {
        val buffer = Buffer().writeUtf8("""{"currentUser":"local"}""")
        val settings = SettingsSerializer.readFrom(buffer)
        assertFalse(settings.dynamicColorEnabled)
        assertEquals("local", settings.currentUser)
    }

    @Test fun optingInToDynamicColorSurvivesReload() = runTest {
        val settings = Settings(currentUser = "local", appLockEnabled = true, dynamicColorEnabled = true)
        val buffer = Buffer()
        SettingsSerializer.writeTo(settings, buffer)
        assertEquals(settings, SettingsSerializer.readFrom(buffer))
    }

    @Test fun unknownValuesDoNotLoseTheAccounts() = runTest {
        val buffer = Buffer().writeUtf8("""{"usersList":[{"accountKey":"a","settings":null}],"currentUser":"a","appLockEnabled":null,"later":1}""")
        val settings = SettingsSerializer.readFrom(buffer)
        assertEquals("a", settings.usersList.single().accountKey)
        assertFalse(settings.appLockEnabled)
    }

    @Test fun damagedFileIsKeptBesideTheReplacement() = runTest {
        val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kubus-settings-${Random.nextLong()}"
        FileSystem.SYSTEM.createDirectories(dir)
        try {
            val file = dir / "settings_v3.json"
            val damaged = """{"usersList":[{"accountKey":"a"}],"""
            FileSystem.SYSTEM.write(file) { writeUtf8(damaged) }
            val store = createSettingsDataStore { file }
            assertEquals(Settings(), store.data.first())
            assertEquals(damaged, FileSystem.SYSTEM.read(dir / "settings_v3.json.corrupt") { readUtf8() })
            store.updateData { it.copy(currentUser = "b") }
            assertEquals("b", store.data.first().currentUser)
        } finally {
            FileSystem.SYSTEM.deleteRecursively(dir)
        }
    }
}

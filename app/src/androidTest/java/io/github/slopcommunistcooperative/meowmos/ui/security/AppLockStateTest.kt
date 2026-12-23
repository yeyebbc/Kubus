package io.github.slopcommunistcooperative.meowmos.ui.security

import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import io.github.slopcommunistcooperative.meowmos.ext.settingsDataStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AppLockStateTest {
    @get:Rule val compose = createComposeRule()
    private val store = InstrumentationRegistry.getInstrumentation().targetContext.settingsDataStore

    @Before fun enableLock() {
        runBlocking { store.updateData { it.copy(appLockEnabled = true) } }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { AppLockSession.markAuthenticated() }
    }

    @After fun disableLock() {
        runBlocking { store.updateData { it.copy(appLockEnabled = false) } }
    }

    @Test fun lockingHidesTheEditorAndUnlockingRestoresItsText() {
        lateinit var nav: NavHostController
        compose.setContent {
            AppLockGate {
                nav = rememberNavController()
                NavHost(nav, startDestination = "home") {
                    composable("home") { Text("home") }
                    composable("editor") {
                        var text by rememberSaveable { mutableStateOf("") }
                        OutlinedTextField(text, { text = it }, Modifier.testTag("editor"))
                    }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("editor").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("home").assertIsDisplayed()
        compose.runOnIdle { nav.navigate("editor") }
        compose.onNodeWithTag("editor").performTextInput("not saved yet")
        val entry = compose.runOnIdle { nav.currentBackStackEntry?.id }

        compose.runOnIdle { AppLockSession.lock() }
        compose.onAllNodesWithTag("editor").assertCountEquals(0)

        compose.runOnIdle { AppLockSession.markAuthenticated() }
        compose.onNodeWithText("not saved yet").assertIsDisplayed()
        // The same entry id means the editor also gets its view model back.
        assertEquals(entry, compose.runOnIdle { nav.currentBackStackEntry?.id })
    }
}

package io.github.slopcommunistcooperative.meowmos.widget

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.slopcommunistcooperative.meowmos.R
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.ext.settingsDataStore
import io.github.slopcommunistcooperative.meowmos.util.AppLanguage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class WidgetPrivacyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var before: Settings

    @Before fun setUp() = runBlocking { before = context.settingsDataStore.data.first() }
    @After fun tearDown() { runBlocking { context.settingsDataStore.updateData { before } } }

    @Test fun notesAreHiddenWhileAppLockIsOnUnlessAllowed() {
        val message = AppLanguage.wrap(context).getString(R.string.widget_notes_hidden)
        for ((lock, allowed) in listOf(true to false, true to true, false to false)) {
            runBlocking {
                context.settingsDataStore.updateData { it.copy(appLockEnabled = lock, widgetNotesWithAppLock = allowed) }
            }
            for (widget in listOf(KubusGlanceWidget(), MemoryGlanceWidget())) {
                assertEquals("lock=$lock allowed=$allowed", lock && !allowed, message in texts(widget))
            }
        }
    }

    private fun texts(widget: GlanceAppWidget): List<String> {
        val views = runBlocking { widget.compose(context, size = DpSize(300.dp, 300.dp)) }
        val found = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            fun visit(view: View) {
                if (view is TextView) found += view.text.toString()
                if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
            visit(views.apply(context, FrameLayout(context)))
        }
        return found
    }
}

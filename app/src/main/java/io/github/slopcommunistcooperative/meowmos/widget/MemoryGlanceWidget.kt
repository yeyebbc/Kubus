package io.github.slopcommunistcooperative.meowmos.widget

import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import io.github.slopcommunistcooperative.meowmos.data.model.suspendOnSuccess
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import io.github.slopcommunistcooperative.meowmos.MainActivity
import io.github.slopcommunistcooperative.meowmos.R
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.MemoEditGesture
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import io.github.slopcommunistcooperative.meowmos.ext.settingsDataStore
import io.github.slopcommunistcooperative.meowmos.util.AppLanguage
import timber.log.Timber
import kotlin.time.Clock

class MemoryGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgetEntryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            WidgetEntryPoint::class.java
        )
        val memoService = widgetEntryPoint.memoService()
        val settings = context.settingsDataStore.data.first()

        provideContent(createContent(AppLanguage.wrap(context), memoService, context.settingsDataStore.data, settings))
    }

    // Keep composable lambda captures outside the coroutine state machine so Compose
    // can collect stack trace mappings for the widget content.
    private fun createContent(
        context: Context,
        memoService: MemoService,
        settingsFlow: Flow<Settings>,
        initialSettings: Settings,
    ): @Composable () -> Unit = {
        // Followed live: turning on app lock or signing out must not leave notes on the home screen.
        val settings by settingsFlow.collectAsState(initialSettings)
        GlanceTheme {
            WidgetContent(context, memoService, settings)
        }
    }

    @Composable
    private fun WidgetContent(context: Context, memoService: MemoService, settings: Settings) {
        val openInEditor = settings.usersList
            .firstOrNull { it.accountKey == settings.currentUser }
            ?.settings?.editGesture == MemoEditGesture.SINGLE
        val hidden = settings.hidesWidgetNotes
        var memo by remember { mutableStateOf<MemoEntity?>(null) }
        var isLoading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(settings.currentUser, hidden) {
            memo = null
            if (hidden) return@LaunchedEffect
            isLoading = true
            withContext(Dispatchers.IO) {
                try {
                    memoService.getRepository().listMemos().suspendOnSuccess {
                        memo = data.shuffled().firstOrNull()
                        error = null
                    }
                } catch (e: Exception) {
                    error = e.message ?: context.getString(R.string.error_unknown)
                    Timber.tag("MemoryWidget").e(e, "Exception in memory widget")
                } finally {
                    isLoading = false
                }
            }
        }

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.background)
                .clickable(actionStartActivity(createOpenAppIntent(context)))
                .padding(12.dp)
        ) {
            when {
                hidden -> {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = context.getString(R.string.widget_notes_hidden),
                            style = TextStyle(color = GlanceTheme.colors.onBackground)
                        )
                    }
                }
                isLoading -> {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = context.getString(R.string.loading),
                            style = TextStyle(color = GlanceTheme.colors.onBackground)
                        )
                    }
                }
                error != null -> {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = error ?: context.getString(R.string.error_unknown),
                            style = TextStyle(color = GlanceTheme.colors.error)
                        )
                    }
                }
                memo == null -> {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = context.getString(R.string.no_memos),
                            style = TextStyle(color = GlanceTheme.colors.onBackground)
                        )
                    }
                }
                else -> {
                    val loadedMemo = memo ?: return@Column
                    Column(
                        modifier = GlanceModifier
                            .fillMaxSize()
                            .clickable(actionStartActivity(createMemoIntent(context, loadedMemo.identifier, openInEditor)))
                    ) {
                        Text(
                            text = DateUtils.getRelativeTimeSpanString(
                                loadedMemo.date.toEpochMilliseconds(),
                                Clock.System.now().toEpochMilliseconds(),
                                DateUtils.MINUTE_IN_MILLIS
                            ).toString(),
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        )
                        Spacer(modifier = GlanceModifier.height(8.dp))
                        Text(
                            text = loadedMemo.content.take(560) +
                                    if (loadedMemo.content.length > 560) "..." else "",
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurface,
                                fontSize = 14.sp
                            ),
                            maxLines = 20
                        )
                    }
                }
            }
        }
    }
}

private fun createOpenAppIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

private fun createMemoIntent(context: Context, memoId: String, openInEditor: Boolean): Intent =
    Intent(context, MainActivity::class.java).apply {
        action = if (openInEditor) MainActivity.ACTION_EDIT_MEMO else MainActivity.ACTION_VIEW_MEMO
        putExtra(MainActivity.EXTRA_MEMO_ID, memoId)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

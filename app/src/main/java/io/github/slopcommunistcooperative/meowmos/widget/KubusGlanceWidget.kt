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
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.itemsIndexed
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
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
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import io.github.slopcommunistcooperative.meowmos.ext.settingsDataStore
import io.github.slopcommunistcooperative.meowmos.util.AppLanguage
import io.github.slopcommunistcooperative.meowmos.util.hasCustomTag
import timber.log.Timber
import kotlin.time.Clock

class KubusGlanceWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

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
        val prefs = currentState<Preferences>()
        GlanceTheme {
            WidgetContent(context, memoService, prefs, settings)
        }
    }

    @Composable
    private fun WidgetContent(context: Context, memoService: MemoService, prefs: Preferences, settings: Settings) {
        val openInEditor = settings.usersList
            .firstOrNull { it.accountKey == settings.currentUser }
            ?.settings?.editGesture == MemoEditGesture.SINGLE
        val hidden = settings.hidesWidgetNotes
        var memos by remember { mutableStateOf<List<MemoEntity>>(emptyList()) }
        var isLoading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }

        val filterTag = prefs[KubusWidgetKeys.filterTag]
        val pinnedOnly = prefs[KubusWidgetKeys.pinnedOnly] ?: false
        val maxItems = prefs[KubusWidgetKeys.maxItems] ?: 10
        val refreshKey = prefs[KubusWidgetKeys.refreshKey] ?: 0L

        LaunchedEffect(filterTag, pinnedOnly, maxItems, refreshKey, settings.currentUser, hidden) {
            if (hidden) {
                memos = emptyList()
                return@LaunchedEffect
            }
            withContext(Dispatchers.IO) {
                try {
                    isLoading = true
                    memoService.getRepository().listMemos().suspendOnSuccess {
                        // Filter and sort memos
                        val filteredMemos = data.filter { memo ->
                            val matchesTag = filterTag == null || hasCustomTag(memo.content, filterTag)
                            val matchesPinned = !pinnedOnly || memo.pinned
                            matchesTag && matchesPinned
                        }
                        
                        val sortedMemos = filteredMemos.sortedWith(
                            compareByDescending<MemoEntity> { it.pinned }
                                .thenByDescending { it.date }
                        ).take(maxItems)
                        
                        memos = sortedMemos
                        error = null
                    }
                } catch (e: Exception) {
                    error = e.message ?: context.getString(R.string.error_unknown)
                    Timber.tag("KubusWidget").e(e, "Exception in widget")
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
                .padding(16.dp)
        ) {
            // Header
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // App icon
                Image(
                    provider = ImageProvider(R.mipmap.ic_launcher),
                    contentDescription = null,
                    modifier = GlanceModifier.size(24.dp)
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                Column {
                    Text(
                        text = context.getString(R.string.memos),
                        style = TextStyle(
                            color = GlanceTheme.colors.primary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    if (filterTag != null && !hidden) {
                        Text(
                            text = "#$filterTag",
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        )
                    }
                }
                Spacer(modifier = GlanceModifier.defaultWeight())
                // Refresh button
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .clickable(actionRunCallback<RefreshAction>())
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.symbol_refresh),
                        contentDescription = context.getString(R.string.refresh),
                        modifier = GlanceModifier.size(24.dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    )
                }
                Spacer(modifier = GlanceModifier.width(8.dp))
                // Add new memo button
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .clickable(actionStartActivity(createNewMemoIntent(context)))
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.symbol_add),
                        contentDescription = context.getString(R.string.edit),
                        modifier = GlanceModifier.size(24.dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    )
                }
            }

            Spacer(modifier = GlanceModifier.height(8.dp))

            // Content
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
                memos.isEmpty() -> {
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
                    LazyColumn(
                        modifier = GlanceModifier.fillMaxSize()
                    ) {
                        itemsIndexed(memos) { index, memo ->
                            val isLastMemo = index == memos.size - 1

                            MemoItem(context, memo, openInEditor, isLastMemo)

                            if (!isLastMemo) {
                                Spacer(modifier = GlanceModifier.height(2.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MemoItem(context: Context, memo: MemoEntity, openInEditor: Boolean, isLastMemo: Boolean = false) {
        // Card-like container with rounded corners
        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(2.dp, 4.dp, 2.dp, if (isLastMemo) 0.dp else 4.dp)
        ) {
            // Card content with rounded corners and borders (via XML drawables)
            Column(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(
                        ImageProvider(
                            if (memo.pinned) R.drawable.widget_card_pinned_background 
                            else R.drawable.widget_card_background
                        )
                    )
                    .clickable(actionStartActivity(createMemoIntent(context, memo.identifier, openInEditor)))
                    .padding(12.dp, 12.dp, 12.dp, if (isLastMemo) 8.dp else 12.dp)
            ) {
                // Memo header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = GlanceModifier.fillMaxWidth()
                ) {
                    // Date
                    Text(
                        text = DateUtils.getRelativeTimeSpanString(
                            memo.date.toEpochMilliseconds(),
                            Clock.System.now().toEpochMilliseconds(),
                            DateUtils.MINUTE_IN_MILLIS
                        ).toString(),
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 12.sp
                        )
                    )
                    
                    if (memo.visibility != MemoVisibility.PUBLIC){
                        Spacer(modifier = GlanceModifier.width(4.dp))
                        Image(
                            provider = ImageProvider(R.drawable.symbol_lock),
                            contentDescription = context.getString(R.string.widget_private),
                            modifier = GlanceModifier.size(14.dp),
                            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                        )
                    }
                    
                    // Pinned indicator
                    if (memo.pinned) {
                        Spacer(modifier = GlanceModifier.width(4.dp))
                        Image(
                            provider = ImageProvider(R.drawable.symbol_push_pin_fill1),
                            contentDescription = context.getString(R.string.widget_pinned),
                            modifier = GlanceModifier.size(14.dp),
                            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant)
                        )
                    }
                    
                    Spacer(modifier = GlanceModifier.defaultWeight())
                }
                
                Spacer(modifier = GlanceModifier.height(if (isLastMemo) 4.dp else 8.dp))
                
                // Memo content
                Text(
                    text = memo.content.take(if (isLastMemo) 80 else 100) + 
                           if (memo.content.length > (if (isLastMemo) 80 else 100)) "..." else "",
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 14.sp
                    ),
                    maxLines = if (isLastMemo) 2 else 3
                )
            }
        }
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        updateAppWidgetState(context, glanceId) { prefs ->
            val current = prefs[KubusWidgetKeys.refreshKey] ?: 0L
            prefs[KubusWidgetKeys.refreshKey] = current + 1
        }
        KubusGlanceWidget().update(context, glanceId)
    }
}

object KubusWidgetKeys {
    val filterTag = stringPreferencesKey("filter_tag")
    val pinnedOnly = booleanPreferencesKey("pinned_only")
    val maxItems = intPreferencesKey("max_items")
    val refreshKey = longPreferencesKey("refresh_key")
}

private fun createOpenAppIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

private fun createNewMemoIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java).apply {
        action = MainActivity.ACTION_NEW_MEMO
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }


private fun createMemoIntent(context: Context, memoId: String, openInEditor: Boolean): Intent =
    Intent(context, MainActivity::class.java).apply {
        action = if (openInEditor) MainActivity.ACTION_EDIT_MEMO else MainActivity.ACTION_VIEW_MEMO
        putExtra(MainActivity.EXTRA_MEMO_ID, memoId)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

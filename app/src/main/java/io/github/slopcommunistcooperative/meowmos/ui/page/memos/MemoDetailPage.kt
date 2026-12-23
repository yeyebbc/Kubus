package io.github.slopcommunistcooperative.meowmos.ui.page.memos

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusConflictLabel
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusIconButton
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusMemoTimestamp
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusPinnedLabel
import io.github.slopcommunistcooperative.meowmos.ui.component.isFamilyMemo
import io.github.slopcommunistcooperative.meowmos.ui.component.memoPinIcon
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusCardShape
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusPillShape
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusCobalt
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusTheme
import io.github.slopcommunistcooperative.meowmos.ui.theme.rememberPressedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import kotlinx.coroutines.launch
import io.github.slopcommunistcooperative.meowmos.R
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.MemoPermissions
import io.github.slopcommunistcooperative.meowmos.ext.icon
import io.github.slopcommunistcooperative.meowmos.ext.navigateToMemoEditor
import io.github.slopcommunistcooperative.meowmos.ext.popBackStackIfLifecycleIsResumed
import io.github.slopcommunistcooperative.meowmos.ext.string
import io.github.slopcommunistcooperative.meowmos.ext.titleResource
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusMediumInfoBadge
import io.github.slopcommunistcooperative.meowmos.ui.component.MemoContent
import io.github.slopcommunistcooperative.meowmos.ui.component.MemoCardTransformKey
import io.github.slopcommunistcooperative.meowmos.ui.component.kubusLowInfoColor
import io.github.slopcommunistcooperative.meowmos.ui.component.MemosCardActionButton
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusEmptyState
import java.util.Locale
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalRootNavController
import io.github.slopcommunistcooperative.meowmos.ui.util.SharedBackground
import io.github.slopcommunistcooperative.meowmos.ui.util.SharedBackgroundDefaults
import io.github.slopcommunistcooperative.meowmos.ui.util.rememberSharedBackgroundEnterReveal
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalMemos
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalUserState
import io.github.slopcommunistcooperative.meowmos.viewmodel.spaceMemoIdentifier

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoDetailPage(
    navController: NavHostController,
    memoIdentifier: String,
    fromMosaic: Boolean = false,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    MemoDetailContent(memoIdentifier, fromMosaic) {
        navController.popBackStackIfLifecycleIsResumed(lifecycleOwner)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MemoDetailContent(memoIdentifier: String, fromMosaic: Boolean = false, onBack: () -> Unit) {
    val layoutDirection = LocalLayoutDirection.current
    val memosViewModel = LocalMemos.current
    val userStateViewModel = LocalUserState.current
    val currentAccount by userStateViewModel.currentAccount.collectAsStateWithLifecycle()
    val currentUser by userStateViewModel.currentUser.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val accountKey = currentAccount?.accountKey()
    val localMemos by memosViewModel.memos.collectAsStateWithLifecycle()
    val cachedSpaceEntities by memosViewModel.cachedSpaceEntities.collectAsStateWithLifecycle()
    val spaceTimeline by memosViewModel.spaceTimeline.collectAsStateWithLifecycle()
    val spacesState by memosViewModel.spacesState.collectAsStateWithLifecycle()
    val localMemo = remember(localMemos, memoIdentifier, accountKey) {
        localMemos.firstOrNull { it.identifier == memoIdentifier && it.accountKey == accountKey }
    }
    val remoteMemo = remember(localMemo, cachedSpaceEntities, spaceTimeline, accountKey, memoIdentifier) {
        if (localMemo == null) memosViewModel.findSpaceMemo(accountKey, memoIdentifier) else null
    }
    val spaceEntity = remember(localMemo, remoteMemo, cachedSpaceEntities, accountKey) {
        if (localMemo == null && remoteMemo != null && accountKey != null) {
            cachedSpaceEntities.firstOrNull { it.accountKey == accountKey && it.remoteId == remoteMemo.remoteId }
        } else null
    }
    val hasConflict = spaceEntity?.hasConflict == true
    val memo = localMemo ?: remoteMemo
    val memoSpace = localMemo?.space ?: remoteMemo?.space
    val familyMemo = localMemo?.isFamilyMemo() ?: (memoSpace != null)
    var hadMemo by rememberSaveable(memoIdentifier) { mutableStateOf(false) }
    var replying by rememberSaveable(memoIdentifier) { mutableStateOf(false) }
    var resolvingConflict by rememberSaveable(memoIdentifier) { mutableStateOf(false) }
    val capabilities = memo?.let {
        MemoPermissions.forMemo(it, currentUser, currentAccount, hasConflict = hasConflict)
    }
    val canReply = capabilities?.canReply == true
    val rootNavController = LocalRootNavController.current

    LaunchedEffect(memoIdentifier, memo != null) {
        when {
            memo != null -> hadMemo = true
            hadMemo -> onBack()
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val spaceLabel = remember(spacesState, memoSpace) {
        spacesState?.second?.firstOrNull { it.name == memoSpace }?.title?.takeIf { it.isNotBlank() }
    }
    val scheme = MaterialTheme.colorScheme
    val transformKey = localMemo?.let { MemoCardTransformKey(it.accountKey, it.identifier) }
    val spec = if (fromMosaic) SharedBackgroundDefaults.MosaicMemoDetailSpec else SharedBackgroundDefaults.MemoDetailSpec
    val detailReveal = rememberSharedBackgroundEnterReveal(spec)

    Scaffold(
        modifier = Modifier
            .imePadding()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = scheme.surface,
        topBar = {
            TopAppBar(
                modifier = detailReveal,
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(12.dp).background(scheme.tertiary))
                        Text(R.string.memo.string, style = MaterialTheme.typography.headlineSmall)
                    }
                },
                navigationIcon = {
                    KubusIconButton(onBack, Modifier.padding(start = 12.dp, end = 4.dp)) {
                        Icon(ImageVector.vectorResource(R.drawable.symbol_arrow_back), contentDescription = R.string.back.string)
                    }
                },
                actions = {
                    if (memo != null && capabilities != null) {
                        if (capabilities.canPin) {
                            KubusIconButton(onClick = {
                                scope.launch {
                                    if (localMemo != null) {
                                        memosViewModel.updateMemoPinned(localMemo.identifier, !localMemo.pinned)
                                    } else if (remoteMemo != null) {
                                        memosViewModel.updateSpaceMemoPinned(remoteMemo.remoteId, !remoteMemo.pinned)
                                    }
                                }
                            }) {
                                Icon(
                                    ImageVector.vectorResource(memoPinIcon(memo.pinned)),
                                    contentDescription = stringResource(if (memo.pinned) R.string.unpin else R.string.pin),
                                    tint = if (memo.pinned) KubusCobalt else scheme.onSurface,
                                )
                            }
                        }
                        if (capabilities.canEdit) {
                            KubusIconButton(onClick = {
                                if (hasConflict && spaceEntity != null) {
                                    resolvingConflict = true
                                } else {
                                    val targetId = localMemo?.identifier ?: remoteMemo?.let { spaceMemoIdentifier(it.remoteId) }
                                    if (targetId != null) rootNavController.navigateToMemoEditor(targetId)
                                }
                            }) {
                                Icon(ImageVector.vectorResource(R.drawable.symbol_edit), contentDescription = stringResource(R.string.edit))
                            }
                        }
                        MemosCardActionButton(
                            memo = memo,
                            capabilities = capabilities,
                            includeEditActions = false,
                            onResolveConflict = if (hasConflict && spaceEntity != null) ({ resolvingConflict = true }) else null,
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        bottomBar = {
            if (canReply) {
                Surface(modifier = detailReveal, color = KubusTheme.colors.cardSurface) {
                    Row(
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val replyInteraction = remember { MutableInteractionSource() }
                        Surface(
                            onClick = { replying = true },
                            modifier = Modifier.weight(1f),
                            shape = rememberPressedShape(replyInteraction, KubusPillShape),
                            interactionSource = replyInteraction,
                            color = scheme.surfaceContainerLow,
                            contentColor = scheme.onSurfaceVariant,
                        ) {
                            Box(Modifier.heightIn(min = 44.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                                Text(stringResource(if (familyMemo) R.string.kubus_reply_to_family else R.string.memo_comment_write))
                            }
                        }
                        FilledIconButton(
                            onClick = { replying = true },
                            shapes = IconButtonDefaults.shapes(),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = scheme.tertiary,
                                contentColor = scheme.onTertiary,
                            ),
                        ) {
                            Icon(ImageVector.vectorResource(R.drawable.symbol_send), stringResource(R.string.memo_comment_reply))
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        if (memo == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                KubusEmptyState(
                    icon = ImageVector.vectorResource(R.drawable.symbol_sticky_note_2),
                    title = R.string.memo_not_found.string,
                )
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection)
                )
                .verticalScroll(rememberScrollState())
        ) {
            SharedBackground(
                key = transformKey,
                isDestination = true,
                spec = spec,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                shape = KubusCardShape,
                color = KubusTheme.colors.cardSurface,
            ) {
                Column(Modifier.clip(KubusCardShape)) {
                    val showPendingSync = currentAccount !is Account.Local && !hasConflict &&
                        (localMemo?.needsSync == true || spaceEntity?.needsSync == true)
                    val timestamp = DateUtils.getRelativeTimeSpanString(
                        memo.date.toEpochMilliseconds(), System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS,
                        DateUtils.FORMAT_ABBREV_RELATIVE,
                    ).toString()
                    val author = remoteMemo?.creator?.name ?: currentUser?.name?.takeIf {
                        localMemo != null && currentAccount !is Account.Local && it.isNotBlank()
                    }
                    val footerMeta = listOfNotNull(author, timestamp).joinToString(" · ")
                    if (memo.pinned || hasConflict || showPendingSync || familyMemo) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 12.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // Lv1: important markers frontmost
                            if (memo.pinned) KubusPinnedLabel()
                            if (hasConflict) KubusConflictLabel()
                            if (showPendingSync) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(R.drawable.symbol_cloud_off),
                                    contentDescription = R.string.memo_sync_pending.string,
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                            // Lv2: medium informational indicator after Lv1
                            if (familyMemo) {
                                KubusMediumInfoBadge(
                                    text = (spaceLabel ?: stringResource(R.string.kubus_family_space)).uppercase(Locale.ROOT),
                                    modifier = Modifier.widthIn(max = 160.dp),
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                    if (hasConflict && spaceEntity != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 12.dp)
                                .background(scheme.errorContainer)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.kubus_conflict_subtitle),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onErrorContainer,
                            )
                            Surface(
                                onClick = { resolvingConflict = true },
                                shape = KubusPillShape,
                                color = scheme.error,
                                contentColor = scheme.onError,
                            ) {
                                Text(
                                    stringResource(R.string.kubus_resolve_conflict),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    MemoContent(
                        memo = memo,
                        selectable = true,
                        detail = true,
                        checkboxChange = if (capabilities?.canToggleCheckboxes == true) {
                            { checked, startOffset, endOffset ->
                                scope.launch {
                                    memosViewModel.setMemoCheckbox(memo, startOffset, endOffset, checked)
                                }
                            }
                        } else null,
                    )
                    // Lv3: low informational metadata at bottom of content
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KubusMemoTimestamp(footerMeta, Modifier.weight(1f))
                        if (currentUser?.defaultVisibility != memo.visibility) {
                            Icon(
                                imageVector = memo.visibility.icon,
                                contentDescription = stringResource(memo.visibility.titleResource),
                                modifier = Modifier.size(16.dp),
                                tint = kubusLowInfoColor(),
                            )
                        }
                    }
                }
            }

            if (accountKey != null) {
                MemoComments(
                    memo, accountKey, memoSpace,
                    showNewReply = replying,
                    onCloseNewReply = { replying = false },
                    modifier = detailReveal,
                )
            }

            Spacer(modifier = Modifier.height(innerPadding.calculateBottomPadding()))
        }
    }

    if (resolvingConflict && spaceEntity != null) {
        SpaceConflictResolverSheet(
            entity = spaceEntity,
            onEditMerged = { id -> rootNavController.navigateToMemoEditor(id) },
            onClose = { resolvingConflict = false },
        )
    }
}

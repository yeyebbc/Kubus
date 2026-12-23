package io.github.slopcommunistcooperative.meowmos.ui.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.slopcommunistcooperative.meowmos.data.model.suspendOnSuccess
import kotlinx.coroutines.launch
import io.github.slopcommunistcooperative.meowmos.R
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoCapabilities
import io.github.slopcommunistcooperative.meowmos.data.model.MemoEditGesture
import io.github.slopcommunistcooperative.meowmos.data.model.MemoPermissions
import io.github.slopcommunistcooperative.meowmos.data.model.MemoRepresentable
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.ext.icon
import io.github.slopcommunistcooperative.meowmos.ext.navigateToMemoEditor
import io.github.slopcommunistcooperative.meowmos.ext.string
import io.github.slopcommunistcooperative.meowmos.ext.titleResource
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalRootNavController
import io.github.slopcommunistcooperative.meowmos.ui.page.common.RouteName
import io.github.slopcommunistcooperative.meowmos.ui.page.memos.SpaceConflictResolverSheet
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusCardShape
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusCobalt
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusPillShape
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusSpacing
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusTheme
import io.github.slopcommunistcooperative.meowmos.ui.util.LocalContainerTransformScene
import io.github.slopcommunistcooperative.meowmos.ui.util.SharedBackground
import io.github.slopcommunistcooperative.meowmos.ui.util.SharedBackgroundDefaults
import io.github.slopcommunistcooperative.meowmos.ui.theme.rememberPressedShape
import io.github.slopcommunistcooperative.meowmos.util.extractCustomTags
import java.net.URLEncoder
import java.util.Locale
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalMemos
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalUserState
import io.github.slopcommunistcooperative.meowmos.viewmodel.spaceMemoIdentifier

internal data class MemoCardTransformKey(val accountKey: String, val identifier: String)

@Composable
fun MemosCard(
    memo: MemoRepresentable,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    editGesture: MemoEditGesture = MemoEditGesture.NONE,
    previewMode: Boolean = false,
    showSyncStatus: Boolean = false,
    onTagClick: ((String) -> Unit)? = null,
    mosaic: Boolean = false,
    footer: (@Composable () -> Unit)? = null,
) {
    val memosViewModel = LocalMemos.current
    val userStateViewModel = LocalUserState.current
    val currentAccount by userStateViewModel.currentAccount.collectAsStateWithLifecycle()
    val user by userStateViewModel.currentUser.collectAsStateWithLifecycle()
    val cachedSpaceEntities by memosViewModel.cachedSpaceEntities.collectAsStateWithLifecycle()
    val spacesState by memosViewModel.spacesState.collectAsStateWithLifecycle()
    val rootNavController = LocalRootNavController.current
    val scope = rememberCoroutineScope()
    val localMemo = memo as? MemoEntity
    val remoteMemo = memo as? Memo
    val accountKey = currentAccount?.accountKey()
    val spaceEntity: SpaceMemoEntity? = if (localMemo == null && remoteMemo != null && accountKey != null) {
        cachedSpaceEntities.firstOrNull { it.accountKey == accountKey && it.remoteId == remoteMemo.remoteId }
    } else null
    val hasConflict = spaceEntity?.hasConflict == true
    val capabilities = MemoPermissions.forMemo(memo, user, currentAccount, hasConflict = hasConflict)
    var resolvingConflict by remember { mutableStateOf(false) }

    val isFromHomeCard = localMemo != null && LocalContainerTransformScene.current != null
    val editTargetId = localMemo?.identifier ?: remoteMemo?.let { spaceMemoIdentifier(it.remoteId) }
    val edit: (() -> Unit)? = if (capabilities.canEdit && editTargetId != null) {
        {
            if (hasConflict && spaceEntity != null) {
                resolvingConflict = true
            } else {
                rootNavController.navigateToMemoEditor(
                    memoId = editTargetId,
                    fromCard = isFromHomeCard,
                    fromMosaic = mosaic,
                )
            }
        }
    } else null

    val transformKey = localMemo?.let { MemoCardTransformKey(it.accountKey, it.identifier) }
    val interactionSource = remember { MutableInteractionSource() }
    val cardShape = rememberPressedShape(interactionSource, KubusCardShape)
    val cardModifier = Modifier
        .clip(cardShape)
        .combinedClickable(
            interactionSource = interactionSource,
            indication = LocalIndication.current,
            onClick = if (editGesture == MemoEditGesture.SINGLE && edit != null) edit else onClick,
            onLongClick = edit.takeIf { editGesture == MemoEditGesture.LONG },
            onDoubleClick = edit.takeIf { editGesture == MemoEditGesture.DOUBLE },
        )

    val tags = remember(memo.content) { extractCustomTags(memo.content).take(2).toSet() }
    val author = remoteMemo?.creator?.name
        ?: user?.name?.takeIf { localMemo != null && showSyncStatus && it.isNotBlank() }
    val spaceLabel = remember(spacesState, localMemo?.space) {
        localMemo?.space?.takeIf { it.isNotBlank() }?.let { spaceName ->
            spacesState?.second?.firstOrNull { it.name == spaceName }?.title?.takeIf { it.isNotBlank() }
                ?: spaceName.substringAfterLast('/').takeIf { it.isNotBlank() }
        }
    }
    val handleTagClick = remember(rootNavController, onTagClick) {
        onTagClick ?: { tag ->
            rootNavController.navigate("${RouteName.TAG}/${URLEncoder.encode(tag, "UTF-8")}") {
                launchSingleTop = true
                restoreState = true
            }
        }
    }
    val showPendingSync = showSyncStatus && !hasConflict && (localMemo?.needsSync == true || spaceEntity?.needsSync == true)
    val showVisibility = localMemo != null && localMemo.space == null &&
        memo.visibility != (user?.defaultVisibility ?: MemoVisibility.PRIVATE)
    val timestamp = DateUtils.getRelativeTimeSpanString(
        memo.date.toEpochMilliseconds(), System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
    val footerMeta = remember(author, timestamp) {
        listOfNotNull(author, timestamp).joinToString(" · ")
    }

    SharedBackground(
        key = transformKey,
        shape = cardShape,
        color = KubusTheme.colors.cardSurface,
        spec = if (mosaic) SharedBackgroundDefaults.MosaicMemoDetailSpec else SharedBackgroundDefaults.MemoDetailSpec,
        modifier = modifier.padding(horizontal = KubusSpacing.PageInset, vertical = KubusSpacing.Sm).fillMaxWidth(),
    ) {
        Column(cardModifier.padding(top = KubusSpacing.Lg)) {
            if (memo.pinned || hasConflict || showPendingSync || spaceLabel != null) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(
                        start = KubusSpacing.Lg, end = KubusSpacing.Lg, bottom = KubusSpacing.Sm,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(KubusSpacing.Sm),
                    verticalArrangement = Arrangement.spacedBy(KubusSpacing.Xs),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    // Lv1: important markers frontmost with coloured fill
                    if (memo.pinned) KubusPinnedLabel()
                    if (hasConflict) KubusConflictLabel()
                    if (showPendingSync) {
                        Icon(
                            ImageVector.vectorResource(R.drawable.symbol_cloud_off),
                            contentDescription = R.string.memo_sync_pending.string,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                    // Lv2: medium informational indicator after Lv1
                    if (spaceLabel != null) {
                        KubusMediumInfoBadge(
                            text = spaceLabel.uppercase(Locale.ROOT),
                            modifier = Modifier.widthIn(max = 140.dp),
                        )
                    }
                }
            }
            MemoContent(
                memo,
                previewMode = previewMode,
                displayedTags = tags,
                checkboxChange = if (capabilities.canToggleCheckboxes) {
                    { checked, startOffset, endOffset ->
                        scope.launch {
                            memosViewModel.setMemoCheckbox(memo, startOffset, endOffset, checked)
                        }
                    }
                } else null,
                onViewMore = onClick,
                onTagClick = handleTagClick,
            )
            // Lv3: low informational metadata (tags & date) at bottom of content
            if (tags.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = KubusSpacing.Lg, end = KubusSpacing.Lg, top = KubusSpacing.Xs, bottom = KubusSpacing.Xs),
                    horizontalArrangement = Arrangement.spacedBy(KubusSpacing.Md),
                    verticalArrangement = Arrangement.spacedBy(KubusSpacing.Xs),
                ) {
                    tags.forEach { tag ->
                        KubusLowInfoText(
                            text = "#$tag",
                            modifier = Modifier
                                .clickable { handleTagClick(tag) }
                                .padding(vertical = 2.dp),
                        )
                    }
                }
            }
            if (hasConflict && spaceEntity != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(
                        start = KubusSpacing.Lg, end = KubusSpacing.Lg, top = KubusSpacing.Xs,
                    ),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Surface(
                        onClick = { resolvingConflict = true },
                        shape = KubusPillShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            stringResource(R.string.kubus_resolve_conflict),
                            modifier = Modifier.padding(horizontal = KubusSpacing.Md, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(
                    start = KubusSpacing.Lg, end = KubusSpacing.Xs, bottom = KubusSpacing.Xs,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(KubusSpacing.Sm),
            ) {
                KubusMemoTimestamp(footerMeta, Modifier.weight(1f))
                if (showVisibility) {
                    Icon(
                        memo.visibility.icon,
                        contentDescription = stringResource(memo.visibility.titleResource),
                        modifier = Modifier.size(15.dp),
                        tint = kubusLowInfoColor(),
                    )
                }
                footer?.invoke()
                MemosCardActionButton(
                    memo = memo,
                    capabilities = capabilities,
                    onResolveConflict = if (hasConflict && spaceEntity != null) ({ resolvingConflict = true }) else null,
                    onEdit = edit,
                )
            }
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

@DrawableRes
internal fun memoPinIcon(pinned: Boolean): Int =
    if (pinned) R.drawable.symbol_keep_off else R.drawable.symbol_push_pin

@Composable
internal fun KubusPinnedLabel() {
    Surface(color = KubusCobalt, contentColor = androidx.compose.ui.graphics.Color.White) {
        Text(
            stringResource(R.string.pinned).uppercase(Locale.ROOT),
            Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
internal fun KubusConflictLabel() {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                ImageVector.vectorResource(R.drawable.symbol_cloud_off),
                contentDescription = null,
                modifier = Modifier.size(12.dp),
            )
            Text(
                stringResource(R.string.kubus_sync_conflict).uppercase(Locale.ROOT),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
internal fun KubusMemoTimestamp(text: String, modifier: Modifier = Modifier) {
    KubusLowInfoText(text, modifier)
}

@Composable
fun MemosCardActionButton(
    memo: MemoRepresentable,
    capabilities: MemoCapabilities = MemoCapabilities(
        canEdit = memo is MemoEntity,
        canToggleCheckboxes = memo is MemoEntity,
        canPin = memo is MemoEntity,
        canArchive = memo is MemoEntity,
        canDelete = memo is MemoEntity,
        canReply = false,
    ),
    includeEditActions: Boolean = true,
    onResolveConflict: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val clipboardManager = context.getSystemService(ClipboardManager::class.java)
    val memosViewModel = LocalMemos.current
    val userStateViewModel = LocalUserState.current
    val currentAccount by userStateViewModel.currentAccount.collectAsStateWithLifecycle()
    val rootNavController = LocalRootNavController.current
    val scope = rememberCoroutineScope()
    var showDeleteDialog by remember { mutableStateOf(false) }
    val memoLabel = stringResource(R.string.memo)
    val localMemo = memo as? MemoEntity
    val remoteMemo = memo as? Memo

    MemoOverflowMenu(
        onDelete = if (capabilities.canDelete) ({ showDeleteDialog = true }) else null,
        onArchive = if (capabilities.canArchive) {
            {
                scope.launch {
                    if (localMemo != null) {
                        memosViewModel.archiveMemo(localMemo.identifier)
                    } else if (remoteMemo != null) {
                        memosViewModel.archiveSpaceMemo(remoteMemo.remoteId)
                    }
                }
            }
        } else null,
    ) {
        buildList {
            if (includeEditActions) {
                if (capabilities.canPin) {
                    add(
                        MemoMenuAction(
                            if (memo.pinned) R.string.unpin else R.string.pin,
                            memoPinIcon(memo.pinned),
                        ) {
                            scope.launch {
                                if (localMemo != null) {
                                    memosViewModel.updateMemoPinned(localMemo.identifier, !localMemo.pinned)
                                } else if (remoteMemo != null) {
                                    memosViewModel.updateSpaceMemoPinned(remoteMemo.remoteId, !remoteMemo.pinned)
                                }
                            }
                        }
                    )
                }
                if (capabilities.canEdit) {
                    add(MemoMenuAction(R.string.edit, R.drawable.symbol_edit) {
                        if (onEdit != null) {
                            onEdit()
                        } else if (onResolveConflict != null) {
                            onResolveConflict()
                        } else {
                            val targetId = localMemo?.identifier ?: remoteMemo?.let { spaceMemoIdentifier(it.remoteId) }
                            if (targetId != null) rootNavController.navigateToMemoEditor(targetId)
                        }
                    })
                }
            }
            add(MemoMenuAction(R.string.share, R.drawable.symbol_share) {
                val sendIntent = Intent().apply {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_TEXT, memo.content)
                    type = "text/plain"
                }
                context.startActivity(Intent.createChooser(sendIntent, null))
            })
            add(MemoMenuAction(R.string.copy, R.drawable.symbol_content_copy) {
                clipboardManager?.setPrimaryClip(ClipData.newPlainText(memoLabel, memo.content))
            })
            if (currentAccount !is Account.Local && (memo.remoteId != null || localMemo != null)) {
                add(MemoMenuAction(R.string.copy_link, R.drawable.symbol_link) {
                    memosViewModel.host.value?.let { host ->
                        val memoUrl = "$host/${memo.remoteId ?: localMemo?.identifier}"
                        val sendIntent = Intent().apply {
                            action = Intent.ACTION_SEND
                            putExtra(Intent.EXTRA_TEXT, memoUrl)
                            type = "text/plain"
                        }
                        context.startActivity(Intent.createChooser(sendIntent, null))
                    }
                })
            }
        }
    }

    if (showDeleteDialog) {
        KubusAlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(R.string.delete_this_memo.string) },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val result = if (localMemo != null) {
                                memosViewModel.deleteMemo(localMemo.identifier)
                            } else if (remoteMemo != null) {
                                memosViewModel.deleteSpaceMemo(remoteMemo.remoteId)
                            } else null
                            result?.suspendOnSuccess {
                                showDeleteDialog = false
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Text(R.string.confirm.string)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                    }
                ) {
                    Text(R.string.cancel.string)
                }
            }
        )
    }
}

package io.github.slopcommunistcooperative.meowmos.ui.page.memoinput

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.slopcommunistcooperative.meowmos.data.model.suspendOnSuccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import io.github.slopcommunistcooperative.meowmos.KubusFileProvider
import io.github.slopcommunistcooperative.meowmos.R
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.ShareContent
import io.github.slopcommunistcooperative.meowmos.ext.popBackStackIfLifecycleIsResumed
import io.github.slopcommunistcooperative.meowmos.ext.suspendOnErrorMessage
import io.github.slopcommunistcooperative.meowmos.ext.toPlatformUri
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusFilterChip
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusSegment
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusSegmentTrack
import io.github.slopcommunistcooperative.meowmos.ui.component.KubusSegments
import io.github.slopcommunistcooperative.meowmos.ui.component.MemoCardTransformKey
import io.github.slopcommunistcooperative.meowmos.ui.component.memoPinIcon
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusCardShape
import io.github.slopcommunistcooperative.meowmos.ui.util.LocalContainerTransformScene
import io.github.slopcommunistcooperative.meowmos.ui.page.common.NewMemoBackgroundKey
import io.github.slopcommunistcooperative.meowmos.ui.util.SharedBackground
import io.github.slopcommunistcooperative.meowmos.ui.util.SharedBackgroundDefaults
import io.github.slopcommunistcooperative.meowmos.ui.util.rememberSharedBackgroundEnterReveal
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusCobalt
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusSpacing
import io.github.slopcommunistcooperative.meowmos.ui.theme.KubusTheme
import io.github.slopcommunistcooperative.meowmos.ui.theme.kubusButtonShapes
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalRootNavController
import io.github.slopcommunistcooperative.meowmos.util.extractCustomTags
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalMemos
import io.github.slopcommunistcooperative.meowmos.ui.page.common.LocalUserState
import io.github.slopcommunistcooperative.meowmos.viewmodel.MemoInputViewModel
import io.github.slopcommunistcooperative.meowmos.viewmodel.isSpaceMemoIdentifier
import io.github.slopcommunistcooperative.meowmos.viewmodel.remoteIdFromSpaceMemoIdentifier

private const val MaxSelectableImages = 100

private sealed interface EditorSource {
    data class LocalMemo(val identifier: String) : EditorSource
    data class SpaceMemo(val identifier: String) : EditorSource
    data class SharedContent(val content: ShareContent) : EditorSource
    data object NewDraft : EditorSource
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MemoInputPage(
    viewModel: MemoInputViewModel = hiltViewModel(),
    memoIdentifier: String? = null,
    shareContent: ShareContent? = null,
    fromMosaic: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()
    val snackbarState = remember { SnackbarHostState() }
    val navController = LocalRootNavController.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val memosViewModel = LocalMemos.current
    val userStateViewModel = LocalUserState.current
    var currentAccount by remember { mutableStateOf<Account?>(null) }
    val source = remember(memoIdentifier, shareContent) {
        when {
            isSpaceMemoIdentifier(memoIdentifier) -> EditorSource.SpaceMemo(requireNotNull(memoIdentifier))
            memoIdentifier != null -> EditorSource.LocalMemo(memoIdentifier)
            shareContent != null -> EditorSource.SharedContent(shareContent)
            else -> EditorSource.NewDraft
        }
    }
    val isRemoteSpaceEdit = source is EditorSource.SpaceMemo
    var spaceMemoBaseline by remember { mutableStateOf<SpaceMemoEntity?>(null) }
    var resolvingConflictDraft by rememberSaveable { mutableStateOf(false) }
    val memo = remember(source) {
        if (source is EditorSource.LocalMemo) {
            memosViewModel.memos.value.find { it.identifier == source.identifier }
        } else null
    }
    // What the editor was loaded from: `memo`, replaced by the database row once it is read (the list
    // copy above is not refreshed while a push or sync runs, so it can be older).
    var baseline by remember { mutableStateOf(memo) }
    val rawAutosaveEnabled by viewModel.autosaveEnabled.collectAsStateWithLifecycle(initialValue = false)
    val uploadResources by viewModel.uploadResources.collectAsStateWithLifecycle()
    val currentUser by userStateViewModel.currentUser.collectAsStateWithLifecycle()
    val currentHost by userStateViewModel.host.collectAsStateWithLifecycle()
    val autosaveEnabled = rawAutosaveEnabled && !isRemoteSpaceEdit
    var autosaveIdentifier by rememberSaveable { mutableStateOf(if (isRemoteSpaceEdit) null else (memoIdentifier ?: memo?.identifier)) }
    var editorRestored by rememberSaveable { mutableStateOf(false) }
    var initialized by remember { mutableStateOf(false) }
    var autosaveDirty by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var initialContent by remember { mutableStateOf(memo?.content ?: "") }
    val initialDraft = remember { splitMemoTitle(initialContent) }
    var title by rememberSaveable { mutableStateOf(initialDraft.first) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var pinOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    fun dismissKeyboardAndPop(requireResumed: Boolean = false) {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (requireResumed) {
            navController.popBackStackIfLifecycleIsResumed(lifecycleOwner)
        } else {
            navController.popBackStack()
        }
    }
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialDraft.second, TextRange(initialDraft.second.length)))
    }
    fun currentContent(): String = if (title.isEmpty()) text.text else "# $title\n\n${text.text}"
    fun loadContent(content: String) {
        val (heading, body) = splitMemoTitle(content)
        title = heading
        text = TextFieldValue(body, TextRange(body.length))
    }
    var locationState by rememberSaveable(stateSaver = Saver<MemoLocationChange, String>(
        save = { Json.encodeToString(it.value) },
        restore = { MemoLocationChange(Json.decodeFromString<MemoLocation?>(it)) }
    )) { mutableStateOf(MemoLocationChange(memo?.location)) }
    var showLocationDialog by rememberSaveable { mutableStateOf(false) }
    var visibilityMenuExpanded by remember { mutableStateOf(false) }
    val pinned = pinOverride ?: spaceMemoBaseline?.pinned ?: baseline?.pinned ?: false
    val hasPendingPin = pinOverride != null && pinned != (spaceMemoBaseline?.pinned ?: baseline?.pinned ?: false)
    suspend fun savePin(identifier: String) {
        if (hasPendingPin) {
            memosViewModel.updateMemoPinned(identifier, pinned).suspendOnErrorMessage { snackbarState.showSnackbar(it) }
        }
    }
    var photoImageUri by remember { mutableStateOf<Uri?>(null) }
    var showExitConfirmation by remember { mutableStateOf(false) }

    val defaultVisibility = currentUser?.defaultVisibility
        ?.takeUnless { it == MemoVisibility.SPACE } ?: MemoVisibility.PRIVATE
    var currentVisibility by rememberSaveable { mutableStateOf(memo?.visibility ?: defaultVisibility) }
    var initialVisibility by rememberSaveable { mutableStateOf(currentVisibility) }
    var currentSpace by rememberSaveable { mutableStateOf(memo?.space?.ifEmpty { null }) }
    var spaceEdited by rememberSaveable { mutableStateOf(false) }
    var rememberedSpace by remember { mutableStateOf<MemoSpace?>(null) }
    var spaces by remember { mutableStateOf<List<MemoSpace>>(emptyList()) }

    fun spaceForUpdate(): String? =
        if (spaceEdited || memoIdentifier == null) currentSpace.orEmpty() else null

    fun selectSpace(space: MemoSpace?) {
        if (currentSpace == space?.name) return
        currentSpace = space?.name
        spaceEdited = true
        currentVisibility = when {
            space != null -> MemoVisibility.SPACE
            currentVisibility == MemoVisibility.SPACE -> MemoVisibility.PRIVATE
            else -> currentVisibility
        }
        if (memoIdentifier == null) {
            initialVisibility = currentVisibility
            rememberedSpace = space
            currentAccount?.let { viewModel.rememberMemoSpace(it.accountKey(), space) }
        }
    }

    val validMimeTypePrefixes = remember {
        setOf("text/")
    }

    // An existing memo nothing was changed in. Autosave must not write it back on Send/Back: if the
    // text is older than the database (see `baseline`), writing it would revert newer changes.
    fun isUntouchedExistingMemo(): Boolean {
        val base = baseline ?: return false
        return !autosaveDirty &&
            currentContent() == base.content &&
            currentVisibility == base.visibility &&
            locationState.value == base.location &&
            currentSpace == base.space?.ifEmpty { null } &&
            !viewModel.hasAttachmentChanges &&
            viewModel.uploadResources.value.size == base.resources.size
    }

    // The memo was also changed elsewhere, so the edit went into a memo of its own.
    fun announceCopy(edited: String?, saved: MemoEntity) {
        if (edited != null && edited != saved.identifier) {
            Toast.makeText(navController.context, R.string.memo_saved_as_copy, Toast.LENGTH_LONG).show()
        }
    }

    fun showError(message: String) {
        coroutineScope.launch { snackbarState.showSnackbar(message) }
    }

    suspend fun save() {
        val content = currentContent()
        val tags = extractCustomTags(content)

        val spaceTarget = spaceMemoBaseline
        if (isRemoteSpaceEdit && spaceTarget != null) {
            val attached = viewModel.attachToSpaceMemo(spaceTarget.remoteId)
            if (attached is ApiResult.Failure) {
                attached.suspendOnErrorMessage { message -> showError(message) }
                return
            }
            val response = if (resolvingConflictDraft || spaceTarget.hasConflict) {
                memosViewModel.resolveSpaceMemoConflict(
                    remoteId = spaceTarget.remoteId,
                    resolvedContent = content,
                    visibility = currentVisibility,
                    pinned = pinned,
                )
            } else {
                memosViewModel.updateSpaceMemo(
                    remoteId = spaceTarget.remoteId,
                    content = content,
                    visibility = currentVisibility,
                    pinned = pinned,
                    location = MemoLocationChange(locationState.value),
                    space = spaceForUpdate()?.ifEmpty { null } ?: spaceTarget.space,
                    original = viewModel.spaceMemoOriginal,
                )
            }
            response.suspendOnSuccess {
                exiting = true
                dismissKeyboardAndPop()
            }.suspendOnErrorMessage { message ->
                showError(message)
            }
            return
        }

        if (autosaveEnabled && isUntouchedExistingMemo()) {
            baseline?.let { savePin(it.identifier) }
            exiting = true
            dismissKeyboardAndPop()
            return
        }

        if (autosaveEnabled) {
            val edited = viewModel.autosaveIdentifier
            viewModel.flushAutosave(content, currentVisibility, tags.toList(), clearDraftOnCreate = shareContent == null, location = locationState.value, space = spaceForUpdate()).suspendOnSuccess {
                announceCopy(edited, data)
                savePin(data.identifier)
                exiting = true
                memosViewModel.refreshLocalSnapshot()
                dismissKeyboardAndPop()
            }.suspendOnErrorMessage { message ->
                showError(message)
            }
            return
        }

        baseline?.let {
            viewModel.editMemo(it.identifier, content, currentVisibility, tags.toList(), locationState.value, spaceForUpdate()).suspendOnSuccess {
                announceCopy(it.identifier, data)
                exiting = true
                savePin(data.identifier)
                memosViewModel.refreshLocalSnapshot()
                dismissKeyboardAndPop()
            }.suspendOnErrorMessage { message ->
                showError(message)
            }
            return
        }

        viewModel.createMemo(content, currentVisibility, tags.toList(), locationState.value, currentSpace).suspendOnSuccess {
            savePin(data.identifier)
            exiting = true
            loadContent("")
            locationState = MemoLocationChange(null)
            viewModel.updateDraft("")
            memosViewModel.refreshLocalSnapshot()
            dismissKeyboardAndPop()
        }.suspendOnErrorMessage { message ->
            showError(message)
        }
    }

    // A second tap while the first is still saving would create the memo twice.
    fun submit() {
        if (submitting) return
        submitting = true
        coroutineScope.launch {
            try {
                save()
            } finally {
                submitting = false
            }
        }
    }

    fun handleExit() {
        if (autosaveEnabled) {
            coroutineScope.launch {
                // Only a row this editor created may be discarded. `memo` is also null when editing a
                // memo the list has not loaded (e.g. after process death); that memo must not be deleted.
                val autosaveRow = viewModel.autosaveIdentifier
                val ownsAutosaveRow = autosaveRow == null || autosaveRow != memoIdentifier
                if (ownsAutosaveRow && currentContent().isEmpty() && viewModel.uploadResources.value.isEmpty()) {
                    viewModel.discardEmptyAutosave()
                } else if (!isUntouchedExistingMemo()) {
                    val edited = viewModel.autosaveIdentifier
                    viewModel.flushAutosave(
                        currentContent(),
                        currentVisibility,
                        extractCustomTags(currentContent()).toList(),
                        clearDraftOnCreate = shareContent == null,
                        location = locationState.value,
                        space = spaceForUpdate(),
                    ).suspendOnSuccess {
                        announceCopy(edited, data)
                        savePin(data.identifier)
                    }
                } else if (baseline != null) {
                    savePin(requireNotNull(baseline).identifier)
                }
                exiting = true
                memosViewModel.refreshLocalSnapshot()
                dismissKeyboardAndPop(requireResumed = true)
            }
            return
        }
        val existingLocation = spaceMemoBaseline?.location ?: baseline?.location
        val existingVisibility = spaceMemoBaseline?.visibility ?: baseline?.visibility ?: initialVisibility
        val existingSpace = spaceMemoBaseline?.space?.ifEmpty { null } ?: baseline?.space?.ifEmpty { null }
        if (currentContent() != initialContent || hasPendingPin || locationState.value != existingLocation ||
            currentVisibility != existingVisibility ||
            (memoIdentifier != null && currentSpace != existingSpace) ||
            viewModel.hasAttachmentChanges
        ) {
            showExitConfirmation = true
        } else {
            dismissKeyboardAndPop(requireResumed = true)
        }
    }

    fun uploadImages(uris: List<Uri>) = coroutineScope.launch {
        uris.take(MaxSelectableImages).forEach { uri ->
            viewModel.upload(uri.toPlatformUri(), autosaveIdentifier ?: memo?.identifier).suspendOnErrorMessage { message ->
                snackbarState.showSnackbar(message)
            }
        }
        delay(300)
        if (!preview) focusRequester.requestFocus()
    }

    fun uploadImage(uri: Uri) {
        uploadImages(listOf(uri))
    }

    val pickImages = rememberLauncherForActivityResult(
        PickMultipleVisualMedia(MaxSelectableImages)
    ) { uris ->
        if (uris.isNotEmpty()) {
            uploadImages(uris)
        }
    }

    val takePhoto = rememberLauncherForActivityResult(TakePicture()) { success ->
        if (success) {
            photoImageUri?.let { uploadImage(it) }
        }
    }

    val pickAttachment = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        uri?.let {
            coroutineScope.launch {
                viewModel.upload(it.toPlatformUri(), autosaveIdentifier ?: memo?.identifier).suspendOnErrorMessage { message ->
                    snackbarState.showSnackbar(message)
                }
            }
        }
    }

    val canSubmit = initialized && (title.isNotBlank() || text.text.isNotBlank() || uploadResources.isNotEmpty())
    val activeAccount = currentAccount ?: userStateViewModel.currentAccount.value
    val transitionSpec = when {
        memoIdentifier == null -> SharedBackgroundDefaults.NewMemoSpec
        fromMosaic -> SharedBackgroundDefaults.MosaicMemoDetailSpec
        else -> SharedBackgroundDefaults.MemoDetailSpec
    }
    val editorReveal = rememberSharedBackgroundEnterReveal(transitionSpec)
    val metadata = remember(text.text) { editorMetadata(text.text) }
    val tags by memosViewModel.tags.collectAsStateWithLifecycle()
    val shared = currentSpace != null || currentVisibility != MemoVisibility.PRIVATE
    val noFamilySpace = stringResource(R.string.kubus_no_family_space)
    val scheme = MaterialTheme.colorScheme
    val config = LocalConfiguration.current
    val compactLandscape = isCompactLandscapeEditor()
    val portraitTopOnStart = rememberPortraitTopOnStart()
    val stackHeader = config.screenWidthDp < 354 || config.fontScale > 1.3f
    val taskCount = if (metadata.tasks > 0) {
        pluralStringResource(R.plurals.kubus_task_count, metadata.tasks, metadata.tasks)
    } else null
    val submitLabelRes = when {
        memoIdentifier != null -> R.string.save
        currentVisibility == MemoVisibility.SPACE || currentVisibility == MemoVisibility.PROTECTED -> R.string.kubus_post_to_family
        else -> R.string.post
    }
    val selectPreview: (Boolean) -> Unit = { target ->
        if (initialized) {
            preview = target
            if (preview) focusManager.clearFocus()
        }
    }
    val modeSelector: @Composable () -> Unit = {
        KubusSegments(
            labels = listOf(stringResource(R.string.kubus_write), stringResource(R.string.kubus_preview)),
            selectedIndex = if (preview) 1 else 0,
            onSelect = { selectPreview(it == 1) },
            compact = true,
        )
    }
    val formattingBar: @Composable () -> Unit = {
        MemoInputBottomBar(
            currentAccount = activeAccount,
            currentVisibility = currentVisibility,
            showSpaceVisibility = currentSpace != null,
            visibilityMenuExpanded = visibilityMenuExpanded,
            onVisibilityExpandedChange = { if (initialized) visibilityMenuExpanded = it },
            onVisibilitySelected = { if (initialized) currentVisibility = it },
            preview = preview,
            onHashTagClick = { if (initialized) text = replaceSelection(text, "#") },
            onPickImage = { if (initialized) pickImages.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
            onPickAttachment = { if (initialized) pickAttachment.launch(arrayOf("*/*")) },
            onTakePhoto = {
                if (!initialized) return@MemoInputBottomBar
                try {
                    val uri = KubusFileProvider.getImageUri(navController.context)
                    photoImageUri = uri
                    takePhoto.launch(uri)
                } catch (e: ActivityNotFoundException) {
                    coroutineScope.launch {
                        snackbarState.showSnackbar(e.localizedMessage ?: navController.context.getString(R.string.unable_to_take_picture))
                    }
                }
            },
            showLocation = activeAccount is Account.Local || activeAccount is Account.MemosV1,
            onLocationClick = { if (initialized) showLocationDialog = true },
            onFormat = { if (initialized) text = applyMarkdownFormatToText(text, it) },
        )
    }
    val spacePickerSection: @Composable (Modifier) -> Unit = { trackModifier ->
        if (activeAccount != null && activeAccount !is Account.Local) {
            val personal = {
                if (initialized) {
                    selectSpace(null)
                    currentVisibility = MemoVisibility.PRIVATE
                }
            }
            if (activeAccount is Account.MemosV1) {
                KubusSegmentTrack(trackModifier) {
                    MemoSpacePicker(
                        spaces, currentSpace, rememberedSpace, active = shared,
                        modifier = Modifier.weight(1f),
                        onSelect = { if (initialized) selectSpace(it) },
                    )
                    KubusSegment(!shared, personal, Modifier.weight(1f)) {
                        Text(stringResource(R.string.kubus_personal), style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else {
                KubusSegments(
                    labels = listOf(stringResource(R.string.kubus_family_space), stringResource(R.string.kubus_personal)),
                    selectedIndex = if (shared) 0 else 1,
                    onSelect = { index ->
                        if (!initialized) return@KubusSegments
                        if (index == 1) personal()
                        else if (!shared) coroutineScope.launch { snackbarState.showSnackbar(noFamilySpace) }
                    },
                    modifier = trackModifier,
                )
            }
        }
    }
    val transformKey = if (LocalContainerTransformScene.current != null) {
        if (memoIdentifier != null) {
            activeAccount?.accountKey()?.let { MemoCardTransformKey(it, memoIdentifier) }
        } else {
            NewMemoBackgroundKey
        }
    } else null
    val editorCard: @Composable (Modifier, Dp) -> Unit = { cardModifier, availableHeight ->
        SharedBackground(
            key = transformKey,
            isDestination = true,
            shape = KubusCardShape,
            color = KubusTheme.colors.cardSurface,
            spec = transitionSpec,
            modifier = cardModifier,
        ) {
            if (!initialized) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (transformKey == null) CircularProgressIndicator()
                }
                return@SharedBackground
            }
            MemoInputEditor(
                modifier = Modifier.fillMaxSize().clip(KubusCardShape),
                text = text,
                onTextChange = { updated ->
                    if (
                        text.text != updated.text &&
                        updated.selection.start == updated.selection.end &&
                        updated.text.length == text.text.length + 1 &&
                        updated.selection.start > 0 &&
                        updated.text[updated.selection.start - 1] == '\n'
                    ) {
                        val handled = handleEnterInText(text)
                        if (handled != null) {
                            text = handled
                            return@MemoInputEditor
                        }
                    }
                    text = updated
                },
                focusRequester = focusRequester,
                validMimeTypePrefixes = validMimeTypePrefixes,
                onDroppedText = { text = text.copy(text = text.text + it) },
                uploadResources = uploadResources,
                inputViewModel = viewModel,
                location = locationState.value,
                onLocationClick = { showLocationDialog = true },
                title = title,
                onTitleChange = { title = it.replace('\n', ' ').replace('\r', ' ') },
                previewContent = text.text.takeIf { preview },
                host = currentHost,
                taskCount = taskCount,
                accessoryMaxHeight = maxOf(88.dp, availableHeight / 4),
                autoFocusEnabled = initialized && !preview,
                tags = {
                    if (tags.isNotEmpty() && !preview) LazyRow(
                        contentPadding = PaddingValues(
                            start = KubusSpacing.Lg,
                            top = KubusSpacing.Sm,
                            end = KubusSpacing.Lg,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(KubusSpacing.Sm),
                    ) {
                        items(tags, key = { it }) { tag ->
                            val selected = tag in metadata.tags
                            KubusFilterChip(
                                "#$tag", selected, { text = toggleEditorTag(text, tag, selected) },
                                unselectedColor = scheme.surfaceContainerLow,
                            )
                        }
                    }
                },
            )
        }
    }

    if (compactLandscape) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = scheme.surface,
            snackbarHost = { SnackbarHost(hostState = snackbarState) },
        ) { innerPadding ->
            if (!initialized && transformKey == null) {
                Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Scaffold
            }
            val submitLabel = stringResource(submitLabelRes)
            val sideAppBar: @Composable () -> Unit = {
                MemoInputSideAppBar(
                    isEditMode = memoIdentifier != null,
                    initialized = initialized,
                    preview = preview,
                    portraitTopOnStart = portraitTopOnStart,
                    onClose = { handleExit() },
                    onSelectPreview = selectPreview,
                    modifier = editorReveal,
                )
            }
            val sideActionRail: @Composable () -> Unit = {
                MemoInputSideActionRail(
                    pinned = pinned,
                    initialized = initialized,
                    canSubmit = canSubmit,
                    isEditMode = memoIdentifier != null,
                    submitLabel = submitLabel,
                    onTogglePin = { if (initialized) pinOverride = !pinned },
                    onSubmit = { submit() },
                    modifier = editorReveal,
                )
            }
            val verticalToolbar: @Composable () -> Unit = {
                MemoInputVerticalToolbar(
                    currentAccount = activeAccount,
                    currentVisibility = currentVisibility,
                    showSpaceVisibility = currentSpace != null,
                    visibilityMenuExpanded = visibilityMenuExpanded,
                    onVisibilityExpandedChange = { if (initialized) visibilityMenuExpanded = it },
                    onVisibilitySelected = { if (initialized) currentVisibility = it },
                    preview = preview,
                    onHashTagClick = { if (initialized) text = replaceSelection(text, "#") },
                    onPickImage = { if (initialized) pickImages.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    onPickAttachment = { if (initialized) pickAttachment.launch(arrayOf("*/*")) },
                    onTakePhoto = {
                        if (!initialized) return@MemoInputVerticalToolbar
                        try {
                            val uri = KubusFileProvider.getImageUri(navController.context)
                            photoImageUri = uri
                            takePhoto.launch(uri)
                        } catch (e: ActivityNotFoundException) {
                            coroutineScope.launch {
                                snackbarState.showSnackbar(e.localizedMessage ?: navController.context.getString(R.string.unable_to_take_picture))
                            }
                        }
                    },
                    showLocation = activeAccount is Account.Local || activeAccount is Account.MemosV1,
                    onLocationClick = { if (initialized) showLocationDialog = true },
                    onFormat = { if (initialized) text = applyMarkdownFormatToText(text, it) },
                    modifier = editorReveal.navigationBarsPadding().imePadding(),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .displayCutoutPadding()
                    .padding(horizontal = KubusSpacing.Xs),
                verticalAlignment = Alignment.Top,
            ) {
                if (portraitTopOnStart) {
                    sideAppBar()
                } else {
                    sideActionRail()
                    verticalToolbar()
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = KubusSpacing.Xs, vertical = KubusSpacing.Sm),
                ) {
                    spacePickerSection(editorReveal.padding(bottom = KubusSpacing.Xs))
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        editorCard(
                            Modifier.fillMaxSize(),
                            maxOf(maxHeight, 160.dp),
                        )
                    }
                }
                if (portraitTopOnStart) {
                    verticalToolbar()
                    sideActionRail()
                } else {
                    sideAppBar()
                }
            }
        }
    } else {
        Scaffold(
            modifier = Modifier.imePadding(),
            containerColor = scheme.surface,
            topBar = {
                Box(editorReveal) {
                    MemoInputTopBar(
                        isEditMode = memoIdentifier != null,
                        initialized = initialized,
                        onClose = { handleExit() },
                        mode = { if (!stackHeader) modeSelector() },
                    )
                }
            },
            bottomBar = {
                Column(Modifier.fillMaxWidth().then(editorReveal).background(KubusTheme.colors.cardSurface).navigationBarsPadding()) {
                    formattingBar()
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = { if (initialized) pinOverride = !pinned },
                            enabled = initialized,
                            shapes = kubusButtonShapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (pinned) KubusCobalt else scheme.surfaceContainerLow,
                                contentColor = if (pinned) Color.White else scheme.onSurface,
                            ),
                        ) {
                            Icon(ImageVector.vectorResource(memoPinIcon(pinned)), null, Modifier.size(16.dp))
                            Text(stringResource(if (pinned) R.string.unpin else R.string.pin), Modifier.padding(start = 4.dp))
                        }
                        Button(
                            onClick = { submit() },
                            enabled = canSubmit,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shapes = kubusButtonShapes(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.tertiary,
                                contentColor = MaterialTheme.colorScheme.onTertiary,
                            ),
                        ) {
                            Icon(ImageVector.vectorResource(if (memoIdentifier == null) R.drawable.symbol_send else R.drawable.symbol_check), null, Modifier.size(18.dp))
                            Text(stringResource(submitLabelRes), Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            snackbarHost = {
                SnackbarHost(hostState = snackbarState)
            }
        ) { innerPadding ->
            if (!initialized && transformKey == null) {
                Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Scaffold
            }
            BoxWithConstraints(Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding)) {
                val editorHeight = maxOf(maxHeight, 256.dp)
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).height(editorHeight),
                ) {
                    if (stackHeader) {
                        Row(Modifier.fillMaxWidth().then(editorReveal).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                            modeSelector()
                        }
                    }
                    spacePickerSection(editorReveal.padding(horizontal = 16.dp, vertical = 4.dp))
                    editorCard(
                        Modifier.weight(1f).fillMaxWidth()
                            .padding(horizontal = KubusSpacing.PageInset)
                            .padding(top = KubusSpacing.Sm, bottom = KubusSpacing.PageInset),
                        editorHeight,
                    )
                }
            }
        }
    }

    if (showLocationDialog) {
        MemoLocationDialog(
            location = locationState.value,
            onConfirm = {
                locationState = MemoLocationChange(it)
                showLocationDialog = false
            },
            onDismiss = { showLocationDialog = false }
        )
    }

    if (showExitConfirmation) {
        SaveChangesDialog(
            onSave = {
                showExitConfirmation = false
                submit()
            },
            onDiscard = {
                showExitConfirmation = false
                exiting = true
                viewModel.discardAttachmentChanges()
                loadContent("")
                locationState = MemoLocationChange(null)
                if (memoIdentifier == null && shareContent == null) viewModel.updateDraft("")
                dismissKeyboardAndPop(requireResumed = true)
            },
            onDismiss = {
                showExitConfirmation = false
            }
        )
    }

    LaunchedEffect(Unit) {
        // The view model outlives this page while the app lock hides it, and may know a newer row.
        viewModel.autosaveIdentifier = viewModel.autosaveIdentifier ?: autosaveIdentifier
        var initialRow: MemoEntity? = null
        when (source) {
            is EditorSource.SpaceMemo -> {
                val loadedSpace = memosViewModel.loadSpaceMemoEntity(source.identifier)
                val conflictDraft = memosViewModel.consumePendingConflictDraft(source.identifier)
                if (loadedSpace != null) {
                    spaceMemoBaseline = loadedSpace
                    viewModel.beginSpaceEditing(loadedSpace)
                    viewModel.loadAttachments(emptyList())
                    initialContent = loadedSpace.content
                    if (!editorRestored) {
                        val contentToLoad = conflictDraft?.content ?: loadedSpace.content
                        currentVisibility = conflictDraft?.visibility ?: loadedSpace.visibility
                        currentSpace = loadedSpace.space.ifEmpty { null }
                        locationState = MemoLocationChange(loadedSpace.location)
                        if (conflictDraft != null) {
                            resolvingConflictDraft = true
                            if (conflictDraft.pinned != loadedSpace.pinned) {
                                pinOverride = conflictDraft.pinned
                            }
                        }
                        loadContent(contentToLoad)
                    }
                }
            }

            is EditorSource.LocalMemo -> {
                val loaded = memo ?: (source.identifier).let { viewModel.loadMemo(it) }
                initialRow = loaded
                if (loaded != null) {
                    viewModel.loadAttachments(loaded.resources)
                    initialContent = loaded.content
                    // Adopt the database row if the list copy was stale and nothing was edited yet
                    val fresh = viewModel.loadMemo(loaded.identifier) ?: loaded
                    if (!editorRestored && (memo == null || isUntouchedExistingMemo())) {
                        baseline = fresh
                        initialContent = fresh.content
                        currentVisibility = fresh.visibility
                        currentSpace = fresh.space?.ifEmpty { null }
                        locationState = MemoLocationChange(fresh.location)
                        loadContent(fresh.content)
                        viewModel.beginEditing(fresh, restart = true)
                    }
                    // Text typed over the list copy, or restored, did not start from the fresh row.
                    viewModel.beginEditing(if (editorRestored) fresh else loaded)
                    viewModel.loadAttachments(fresh.resources)
                    baseline = fresh
                }
            }

            is EditorSource.SharedContent -> {
                val existingAutosave = viewModel.autosaveIdentifier?.let { viewModel.loadMemo(it) }
                viewModel.loadAttachments(existingAutosave?.resources.orEmpty())
                initialRow = existingAutosave
                if (existingAutosave != null) {
                    viewModel.beginEditing(existingAutosave)
                    initialContent = existingAutosave.content
                    baseline = existingAutosave
                } else if (!editorRestored) {
                    loadContent(source.content.text)
                    for (item in source.content.images) {
                        uploadImage(item)
                    }
                }
            }

            EditorSource.NewDraft -> {
                val existingAutosave = viewModel.autosaveIdentifier?.let { viewModel.loadMemo(it) }
                viewModel.loadAttachments(existingAutosave?.resources.orEmpty())
                initialRow = existingAutosave
                if (existingAutosave != null) {
                    viewModel.beginEditing(existingAutosave)
                    initialContent = existingAutosave.content
                    baseline = existingAutosave
                } else if (!editorRestored) {
                    // After process death with an autosaved row, the restored text is newer than the draft
                    if (locationState.value == null) locationState = MemoLocationChange(viewModel.draftLocation.first())
                    viewModel.draft.first()?.let {
                        loadContent(it)
                    }
                }
            }
        }
        val account = viewModel.currentAccount.first()
        if (account is Account.MemosV1) {
            val accountKey = account.accountKey()
            val lastSpace = viewModel.lastMemoSpace(accountKey)
            val available = memosViewModel.spacesForEditor(accountKey)
            spaces = available.orEmpty()
            rememberedSpace = lastSpace
            if (!editorRestored && memoIdentifier == null && initialRow == null && lastSpace != null) {
                currentSpace = lastSpace.name
                currentVisibility = MemoVisibility.SPACE
                if (available != null && available.none { it.name == lastSpace.name }) {
                    currentSpace = null
                    currentVisibility = MemoVisibility.PRIVATE
                    rememberedSpace = null
                    viewModel.rememberMemoSpace(accountKey, null)
                    launch {
                        snackbarState.showSnackbar(navController.context.getString(R.string.memo_space_unavailable))
                    }
                }
            }
        }
        if (!editorRestored) initialVisibility = currentVisibility
        editorRestored = true
        currentAccount = account
        initialized = true
    }

    // Restarts per change; a restart cancels a previous run still waiting for the autosave mutex,
    // so at most one write runs and one (the newest) waits.
    LaunchedEffect(initialized, autosaveEnabled, text.text, title, currentVisibility, currentSpace, locationState.value, uploadResources.size) {
        if (!initialized || !autosaveEnabled) {
            return@LaunchedEffect
        }
        autosaveIdentifier = autosaveIdentifier ?: viewModel.autosaveIdentifier
        if (autosaveIdentifier == null && currentContent().isEmpty() && uploadResources.isEmpty()) {
            return@LaunchedEffect
        }
        if (isUntouchedExistingMemo()) {
            return@LaunchedEffect
        }
        autosaveDirty = true
        val edited = viewModel.autosaveIdentifier
        viewModel.autosave(
            currentContent(),
            currentVisibility,
            extractCustomTags(currentContent()).toList(),
            clearDraftOnCreate = shareContent == null,
            location = locationState.value,
            space = spaceForUpdate(),
        ).suspendOnSuccess {
            autosaveIdentifier = data.identifier
            announceCopy(edited, data)
        }
    }

    // The effects below start before the setting is loaded and must not keep that first value.
    val latestAutosaveEnabled by rememberUpdatedState(autosaveEnabled)
    fun saveNewDraft() {
        if (!latestAutosaveEnabled && memoIdentifier == null && baseline == null && shareContent == null && initialized && !exiting) {
            viewModel.updateDraft(currentContent(), locationState.value)
        }
    }

    // Leaving the app: rewrite the latest text and push it now. The deferred push only lives as long
    // as the process, and the app lock tears this page down on return without calling handleExit.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) saveNewDraft()
            if (event == Lifecycle.Event.ON_STOP && initialized && latestAutosaveEnabled && autosaveDirty && !exiting) {
                viewModel.flushAutosaveInBackground(
                    currentContent(),
                    currentVisibility,
                    extractCustomTags(currentContent()).toList(),
                    clearDraftOnCreate = shareContent == null,
                    location = locationState.value,
                    space = spaceForUpdate(),
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // With autosave, submit/handleExit already flushed; a system-initiated dispose leaves
            // needsSync set, so the deferred push or the next sync uploads the row.
            saveNewDraft()
        }
    }
}

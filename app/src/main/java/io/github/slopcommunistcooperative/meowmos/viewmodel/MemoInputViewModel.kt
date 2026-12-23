package io.github.slopcommunistcooperative.meowmos.viewmodel

import androidx.datastore.core.DataStore
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.model.Settings
import io.github.slopcommunistcooperative.meowmos.data.model.UserSettings
import io.github.slopcommunistcooperative.meowmos.data.model.getOrNull
import io.github.slopcommunistcooperative.meowmos.data.model.suspendOnSuccess
import io.github.slopcommunistcooperative.meowmos.data.platform.AttachmentMetadataResolver
import io.github.slopcommunistcooperative.meowmos.data.platform.WidgetRefresher
import io.github.slopcommunistcooperative.meowmos.data.repository.AbstractMemoRepository
import io.github.slopcommunistcooperative.meowmos.data.repository.SyncingRepository
import io.github.slopcommunistcooperative.meowmos.data.service.AccountService
import io.github.slopcommunistcooperative.meowmos.data.service.MemoService
import io.github.slopcommunistcooperative.meowmos.ext.updateUserSettings
import kotlinx.serialization.json.Json
import javax.inject.Inject

@HiltViewModel
class MemoInputViewModel @Inject constructor(
    private val memoService: MemoService,
    private val accountService: AccountService,
    private val settingsDataStore: DataStore<Settings>,
    private val widgetRefresher: WidgetRefresher,
    private val attachmentMetadataResolver: AttachmentMetadataResolver,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    val currentAccount = accountService.currentAccount
    val draft = settingsDataStore.data.map { settings ->
        settings.usersList.firstOrNull { it.accountKey == settings.currentUser }?.settings?.draft
    }
    val draftLocation = settingsDataStore.data.map { settings ->
        settings.usersList.firstOrNull { it.accountKey == settings.currentUser }?.settings?.draftLocation
    }
    val autosaveEnabled = settingsDataStore.data.map { settings ->
        settings.usersList.firstOrNull { it.accountKey == settings.currentUser }?.settings?.autosave ?: false
    }

    suspend fun lastMemoSpace(accountKey: String): MemoSpace? =
        settingsDataStore.data.first().usersList.firstOrNull { it.accountKey == accountKey }?.settings?.lastMemoSpace

    fun rememberMemoSpace(accountKey: String, space: MemoSpace?) {
        updateUserSettings(accountKey) { it.copy(lastMemoSpace = space) }
    }

    private val _uploadResources = MutableStateFlow<List<ResourceEntity>>(emptyList())
    val uploadResources: StateFlow<List<ResourceEntity>> = _uploadResources.asStateFlow()

    // Attachments are only linked to or removed from a saved memo when the edit itself is saved.
    private var stagedAttachments: List<String>
        get() = savedState.get<ArrayList<String>>("stagedAttachments").orEmpty()
        set(value) { savedState["stagedAttachments"] = ArrayList(value) }
    private var removedAttachments: List<String>
        get() = savedState.get<ArrayList<String>>("removedAttachments").orEmpty()
        set(value) { savedState["removedAttachments"] = ArrayList(value) }

    val hasAttachmentChanges: Boolean
        get() = stagedAttachments.isNotEmpty() || removedAttachments.isNotEmpty()

    /** Shows the attachments of the stored memo together with any change that is not saved yet. */
    suspend fun loadAttachments(stored: List<ResourceEntity>) {
        val staged = stagedAttachments
        val unsaved = if (staged.isEmpty()) emptyList() else {
            val byId = memoService.getRepository().listResources().getOrNull().orEmpty().associateBy { it.identifier }
            staged.mapNotNull(byId::get)
        }
        val removed = removedAttachments
        _uploadResources.value = (stored.filterNot { it.identifier in removed } + unsaved).distinctBy { it.identifier }
    }

    fun discardAttachmentChanges() {
        val staged = stagedAttachments
        stagedAttachments = emptyList()
        removedAttachments = emptyList()
        viewModelScope.launch {
            withContext(NonCancellable) {
                staged.forEach { memoService.getRepository().deleteResource(it) }
            }
        }
    }

    /** Puts the picked attachments on the Space memo. After a failure only the rest stays staged. */
    suspend fun attachToSpaceMemo(remoteId: String): ApiResult<Unit> = withContext(viewModelScope.coroutineContext) {
        val staged = stagedAttachments
        if (staged.isEmpty()) return@withContext ApiResult.Success(Unit)
        val repository = memoService.getRepository() as? SyncingRepository
            ?: return@withContext ApiResult.Failure.Exception(KubusException.notLogin)
        repository.attachToSpaceMemo(remoteId, staged).also {
            repository.listResources().suspendOnSuccess {
                val left = data.mapTo(hashSetOf()) { it.identifier }
                stagedAttachments = staged.filter { it in left }
                _uploadResources.update { list -> list.filterNot { it.identifier in staged && it.identifier !in left } }
            }
        }
    }

    private var editBase: MemoEditBase?
        get() = savedState.get<String>("editBase")?.let { Json.decodeFromString<MemoEditBase>(it) }
        set(value) { savedState["editBase"] = value?.let { Json.encodeToString(it) } }

    /** Remembers what the shown text came from. A restored editor keeps its original starting point. */
    fun beginEditing(memo: MemoEntity, restart: Boolean = false) {
        if (restart || editBase == null) editBase = MemoEditBase(memo)
    }

    /** The Space memo as first opened. The restored text started from it, not from a newer row. */
    var spaceMemoOriginal: SpaceMemoEntity? = null
        private set

    fun beginSpaceEditing(loaded: SpaceMemoEntity) {
        if (spaceMemoOriginal != null) return
        val saved = savedState.get<String>("spaceEditBase")?.let { Json.decodeFromString<SpaceEditBase>(it) }
        spaceMemoOriginal = saved?.applyTo(loaded) ?: loaded
        if (saved == null) savedState["spaceEditBase"] = Json.encodeToString(SpaceEditBase(loaded))
    }

    // Identifier of the memo row that autosave writes to; null until the first autosave creates it.
    @Volatile
    var autosaveIdentifier: String? = null
    private val autosaveMutex = Mutex()

    suspend fun autosave(content: String, visibility: MemoVisibility, tags: List<String>, clearDraftOnCreate: Boolean = false, location: MemoLocation? = null, space: String? = null): ApiResult<MemoEntity> = autosaveMutex.withLock {
        withContext(NonCancellable) {
            val repository = memoService.getRepository()
            val identifier = autosaveIdentifier
            if (identifier == null) {
                createFromEditor(repository, content, visibility, tags, deferPush = true, location = location, space = space).also { response ->
                    response.suspendOnSuccess {
                        if (clearDraftOnCreate) {
                            updateDraft("")
                        }
                    }
                }
            } else {
                saveExisting(repository, identifier, content, visibility, tags, deferPush = true, location = location, space = space)
            }
        }
    }

    private suspend fun createFromEditor(
        repository: AbstractMemoRepository,
        content: String,
        visibility: MemoVisibility,
        tags: List<String>,
        deferPush: Boolean,
        location: MemoLocation?,
        space: String?,
        resources: List<ResourceEntity> = _uploadResources.value,
    ): ApiResult<MemoEntity> =
        repository.createMemo(content, visibility, resources, tags, deferPush = deferPush, location = location, space = space)
            .suspendOnSuccess {
                autosaveIdentifier = data.identifier
                stagedAttachments = emptyList()
                removedAttachments = emptyList()
                editBase = MemoEditBase(data)
            }

    /**
     * Writes only what the user changed. If a sync also changed the text, or the memo is gone, the
     * edit is saved as a new memo: the result then has a different identifier.
     */
    private suspend fun saveExisting(
        repository: AbstractMemoRepository,
        identifier: String,
        content: String,
        visibility: MemoVisibility,
        tags: List<String>,
        deferPush: Boolean,
        location: MemoLocation?,
        space: String?,
    ): ApiResult<MemoEntity> {
        while (true) {
            val current = repository.getMemo(identifier)?.takeUnless { it.isDeleted }
            val base = editBase?.takeIf { it.identifier == identifier } ?: current?.let(::MemoEditBase)
            val staged = _uploadResources.value.filter { it.identifier in stagedAttachments }
            val edit = if (current == null || base == null) null
                else planMemoEdit(base, current, content, visibility, location, space)
            if (current == null || edit == null) {
                return createFromEditor(repository, content, visibility, tags, deferPush, location, space ?: base?.space, staged)
                    .suspendOnSuccess { _uploadResources.value = data.resources }
            }
            val removed = removedAttachments
            val response = if (edit.isEmpty && staged.isEmpty()) ApiResult.Success(current) else repository.updateMemo(
                identifier, edit.content, staged, edit.visibility, tags, deferPush = deferPush,
                location = edit.location, space = edit.space, appendResources = true, original = current,
            )
            // The row moved on after it was read, for example a push finished. Look again.
            if (response is ApiResult.Failure.Error && response.statusCode == HTTP_CONFLICT) continue
            return response.suspendOnSuccess {
                editBase = MemoEditBase(identifier, content.hashCode(), visibility, location,
                    if (space == null) base?.space else space.ifEmpty { null })
                stagedAttachments = stagedAttachments - staged.map { it.identifier }.toSet()
                removed.forEach { repository.deleteResource(it) }
                removedAttachments = removedAttachments - removed.toSet()
            }
        }
    }

    suspend fun flushAutosave(content: String, visibility: MemoVisibility, tags: List<String>, clearDraftOnCreate: Boolean = false, location: MemoLocation? = null, space: String? = null): ApiResult<MemoEntity> {
        val response = autosave(content, visibility, tags, clearDraftOnCreate, location, space)
        response.suspendOnSuccess {
            // Not cancellable: flush drops the deferred push before enqueueing the real one
            withContext(NonCancellable) {
                autosaveIdentifier?.let { memoService.getRepository().flushPendingPush(it) }
            }
            widgetRefresher.refresh()
        }
        return response
    }

    // In viewModelScope, so it outlives the page's composition (leaving the app, app lock).
    fun flushAutosaveInBackground(content: String, visibility: MemoVisibility, tags: List<String>, clearDraftOnCreate: Boolean = false, location: MemoLocation? = null, space: String? = null) {
        viewModelScope.launch {
            flushAutosave(content, visibility, tags, clearDraftOnCreate, location, space)
        }
    }

    suspend fun discardEmptyAutosave() = autosaveMutex.withLock {
        withContext(NonCancellable) {
            val identifier = autosaveIdentifier ?: return@withContext
            memoService.getRepository().deleteMemo(identifier)
            autosaveIdentifier = null
        }
    }

    suspend fun loadMemo(identifier: String): MemoEntity? = memoService.getRepository().getMemo(identifier)

    suspend fun createMemo(content: String, visibility: MemoVisibility, tags: List<String>, location: MemoLocation? = null, space: String? = null): ApiResult<MemoEntity> = withContext(viewModelScope.coroutineContext) {
        val response = createFromEditor(memoService.getRepository(), content, visibility, tags, deferPush = false, location = location, space = space)
        // Update widgets when a new memo is created
        response.suspendOnSuccess {
            widgetRefresher.refresh()
        }
        response
    }

    suspend fun editMemo(identifier: String, content: String, visibility: MemoVisibility, tags: List<String>, location: MemoLocation? = null, space: String? = null): ApiResult<MemoEntity> = withContext(viewModelScope.coroutineContext) {
        val response = saveExisting(memoService.getRepository(), identifier, content, visibility, tags, deferPush = false, location = location, space = space)
        // Update widgets when a memo is edited
        response.suspendOnSuccess {
            widgetRefresher.refresh()
        }
        response
    }

    fun updateDraft(content: String, location: MemoLocation? = null) {
        updateUserSettings { it.copy(draft = content, draftLocation = location) }
    }

    private fun updateUserSettings(accountKey: String? = null, transform: (UserSettings) -> UserSettings) {
        viewModelScope.launch {
            settingsDataStore.updateUserSettings(accountKey, transform)
        }
    }

    suspend fun upload(uri: PlatformUri, memoIdentifier: String?): ApiResult<ResourceEntity> = withContext(Dispatchers.Main.immediate + NonCancellable) {
        // Not cancellable: a stored file that is not recorded below could never be found again.
        // Held so an autosave cannot create the memo row while the file is being copied, which
        // would leave this resource unlinked (autosave updates never re-send resources).
        autosaveMutex.withLock {
            try {
                val metadata = withContext(Dispatchers.IO) { attachmentMetadataResolver.resolve(uri) }
                // Autosave links it right away; otherwise it waits, not uploaded, until Save.
                val target = if (autosaveEnabled.first()) memoIdentifier ?: autosaveIdentifier else null
                withContext(Dispatchers.IO) {
                    memoService.getRepository()
                        .createResource(metadata.filename, metadata.mimeType, uri, target, deferUpload = target == null)
                }.suspendOnSuccess {
                    if (target == null) stagedAttachments = stagedAttachments + data.identifier
                    _uploadResources.update { it + data }
                }
            } catch (e: Exception) {
                ApiResult.Failure.Exception(e)
            }
        }
    }

    fun deleteResource(resourceIdentifier: String) = viewModelScope.launch {
        val staged = resourceIdentifier in stagedAttachments
        if (!staged && !autosaveEnabled.first()) {
            removedAttachments = removedAttachments + resourceIdentifier
            _uploadResources.update { list -> list.filterNot { it.identifier == resourceIdentifier } }
            return@launch
        }
        memoService.getRepository().deleteResource(resourceIdentifier).suspendOnSuccess {
            stagedAttachments = stagedAttachments - resourceIdentifier
            _uploadResources.update { list -> list.filterNot { it.identifier == resourceIdentifier } }
        }
    }

    private companion object {
        const val HTTP_CONFLICT = 409
    }
}

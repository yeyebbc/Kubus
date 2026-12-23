package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.api.CreateResourceRequest
import io.github.slopcommunistcooperative.meowmos.data.api.ListMemosResponse
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1CreateMemoRequest
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Memo
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Resource
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1State
import io.github.slopcommunistcooperative.meowmos.data.api.MemosVisibility
import io.github.slopcommunistcooperative.meowmos.data.api.UpdateMemoRequest
import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_CALVER_MIN_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_COMMENT_PARENT_MIN_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_V1_MAX_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport.MEMOS_V1_MIN_VERSION
import io.github.slopcommunistcooperative.meowmos.data.constant.SemVer
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.Memo
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.Resource
import io.github.slopcommunistcooperative.meowmos.data.model.User
import io.github.slopcommunistcooperative.meowmos.data.model.getOrNull
import io.github.slopcommunistcooperative.meowmos.data.model.mapSuccess
import io.github.slopcommunistcooperative.meowmos.data.model.onSuccess
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.DefaultAppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformLock
import io.github.slopcommunistcooperative.meowmos.data.platform.withPlatformLock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Clock
import kotlin.time.Instant

private const val PAGE_SIZE = 200
private val COMMENT_PARENT_NAME = Regex("memos/[A-Za-z0-9_-]+")

class MemosV1Repository(
    private val memosApi: MemosV1Api,
    private val account: Account.MemosV1,
    private val strings: AppStrings = DefaultAppStrings,
) : RemoteRepository() {
    private val remoteUserIdentifier = account.info.remoteIdentifier
    override val accountKey = account.accountKey()

    private enum class CommentRoute { NESTED, PARENT_FIELD }

    private val commentRouteMutex = Mutex()
    private var cachedCommentRoute: ApiResult.Success<CommentRoute>? = null
    private val userCacheLock = PlatformLock()
    private val userCache = mutableMapOf<String, User>()

    private fun getCachedUser(key: String): User? = withPlatformLock(userCacheLock) { userCache[key] }
    private fun putCachedUser(key: String, user: User) = withPlatformLock(userCacheLock) { userCache[key] = user }
    private fun hasCachedUser(key: String): Boolean = withPlatformLock(userCacheLock) { userCache.containsKey(key) }

    private suspend fun resolveCommentRoute(): ApiResult<CommentRoute> = commentRouteMutex.withLock {
        cachedCommentRoute?.let { return@withLock it }
        when (val profile = memosApi.getProfile()) {
            is ApiResult.Success -> {
                val version = SemVer.parseOrNull(profile.data.version.trim().removePrefix("v"))
                val route = when {
                    version == null -> null
                    version >= MEMOS_COMMENT_PARENT_MIN_VERSION -> CommentRoute.PARENT_FIELD
                    version >= MEMOS_CALVER_MIN_VERSION -> CommentRoute.NESTED
                    version >= MEMOS_V1_MIN_VERSION && version.major == MEMOS_V1_MAX_VERSION.major &&
                        version.minor <= MEMOS_V1_MAX_VERSION.minor -> CommentRoute.NESTED
                    else -> null
                }
                if (route == null) {
                    ApiResult.exception(IllegalStateException(strings.unsupportedComments))
                } else {
                    ApiResult.Success(route).also { cachedCommentRoute = it }
                }
            }
            is ApiResult.Failure.Error -> profile
            is ApiResult.Failure.Exception -> profile
        }
    }

    private suspend inline fun <T> withCommentRoute(block: (CommentRoute) -> ApiResult<T>): ApiResult<T> {
        return when (val response = resolveCommentRoute()) {
            is ApiResult.Success -> block(response.data)
            is ApiResult.Failure.Error -> response
            is ApiResult.Failure.Exception -> response
        }
    }

    private fun convertResource(resource: MemosV1Resource): Resource {
        return Resource(
            remoteId = requireNotNull(resource.name),
            date = resource.createTime ?: Clock.System.now(),
            filename = resource.filename ?: "",
            uri = resource.uri(account.info.host),
            mimeType = resource.type,
        )
    }

    private fun convertMemo(memo: MemosV1Memo, creator: User? = null): Memo {
        return Memo(
            remoteId = memo.name,
            content = memo.content ?: "",
            date = memo.createTime ?: Clock.System.now(),
            pinned = memo.pinned ?: false,
            visibility = memo.visibility?.toMemoVisibility() ?: MemoVisibility.PRIVATE,
            resources = memo.attachments?.map { convertResource(it) } ?: emptyList(),
            tags = emptyList(),
            creator = creator,
            archived = memo.state == MemosV1State.ARCHIVED,
            updatedAt = memo.updateTime,
            location = memo.location,
            space = memo.space?.ifEmpty { null },
        )
    }

    private suspend fun listMemosByFilter(state: MemosV1State, filter: String): ApiResult<List<Memo>> {
        var nextPageToken = ""
        val memos = arrayListOf<Memo>()

        do {
            val resp = memosApi.listMemos(PAGE_SIZE, nextPageToken, state, filter)
                .onSuccess { nextPageToken = data.nextPageToken.orEmpty() }
                .mapSuccess { this.memos.filter { it.parent.isNullOrEmpty() }.map { convertMemo(it) } }
            if (resp is ApiResult.Success) {
                memos.addAll(resp.data)
            } else {
                return resp
            }
        } while (nextPageToken.isNotEmpty())
        return ApiResult.Success(memos)
    }

    suspend fun listSpaces(): ApiResult<List<MemoSpace>> {
        val spaces = mutableListOf<MemoSpace>()
        var nextPageToken: String? = null
        do {
            when (val response = memosApi.listSpaces(PAGE_SIZE, nextPageToken)) {
                is ApiResult.Success -> {
                    spaces.addAll(response.data.spaces)
                    nextPageToken = response.data.nextPageToken?.ifEmpty { null }
                }
                else -> {
                    if (nextPageToken == null && response is ApiResult.Failure.Error &&
                        response.statusCode == ApiResult.HTTP_NOT_FOUND
                    ) {
                        return ApiResult.Success(emptyList())
                    }
                    return response.mapSuccess { this.spaces }
                }
            }
        } while (nextPageToken != null)
        return ApiResult.Success(spaces)
    }

    private fun getId(identifier: String): String {
        return identifier.substringBefore('|').substringAfterLast('/')
    }

    private fun getName(identifier: String): String {
        return identifier.substringBefore('|')
    }

    private suspend fun listCurrentUserMemos(state: MemosV1State): ApiResult<List<Memo>> {
        return listMemosByFilter(state, "creator == \"$remoteUserIdentifier\"")
    }

    override suspend fun listMemos(): ApiResult<List<Memo>> {
        return listCurrentUserMemos(MemosV1State.NORMAL)
    }

    override suspend fun listArchivedMemos(): ApiResult<List<Memo>> {
        return listCurrentUserMemos(MemosV1State.ARCHIVED)
    }

    suspend fun listSpaceMemos(space: MemoSpace): ApiResult<List<Memo>> {
        val filter = "space == ${JsonPrimitive(space.name)}"
        val memos = mutableListOf<MemosV1Memo>()
        var nextPageToken: String? = null
        do {
            when (val response = memosApi.listMemos(PAGE_SIZE, nextPageToken, MemosV1State.NORMAL, filter)) {
                is ApiResult.Success -> {
                    response.data.memos.filterTo(memos) {
                        it.parent.isNullOrEmpty() && it.space == space.name && it.state != MemosV1State.ARCHIVED
                    }
                    nextPageToken = response.data.nextPageToken?.ifEmpty { null }
                }
                is ApiResult.Failure.Error -> return response
                is ApiResult.Failure.Exception -> return response
            }
        } while (nextPageToken != null)
        return ApiResult.Success(convertMemosWithAuthors(memos.distinctBy { it.name }))
    }

    override suspend fun listComments(
        parent: String,
        pageSize: Int,
        pageToken: String?,
    ): ApiResult<Pair<List<Memo>, String?>> {
        val parentName = getName(parent)
        if (!COMMENT_PARENT_NAME.matches(parentName)) {
            return ApiResult.exception(IllegalArgumentException(strings.invalidCommentParent))
        }
        return withCommentRoute { route ->
            val response = when (route) {
                CommentRoute.NESTED -> memosApi.listComments(getId(parentName), pageSize, pageToken)
                CommentRoute.PARENT_FIELD -> memosApi.listMemos(pageSize, pageToken, filter = "parent == \"$parentName\"")
            }
            convertMemoPage(response)
        }
    }

    override suspend fun createComment(
        parent: String,
        content: String,
        visibility: MemoVisibility,
        space: String?,
    ): ApiResult<Memo> {
        val parentName = getName(parent)
        if (!COMMENT_PARENT_NAME.matches(parentName)) {
            return ApiResult.exception(IllegalArgumentException(strings.invalidCommentParent))
        }
        return withCommentRoute { route ->
            val request = MemosV1CreateMemoRequest(
                content = content,
                visibility = MemosVisibility.fromMemoVisibility(visibility),
                attachments = null,
                space = space,
                parent = if (route == CommentRoute.PARENT_FIELD) parentName else null,
            )
            when (route) {
                CommentRoute.NESTED -> memosApi.createComment(getId(parentName), request)
                CommentRoute.PARENT_FIELD -> memosApi.createMemo(request)
            }.mapSuccess { convertMemo(this) }
        }
    }

    private suspend fun convertMemoPage(
        response: ApiResult<ListMemosResponse>,
    ): ApiResult<Pair<List<Memo>, String?>> {
        if (response !is ApiResult.Success) {
            return response.mapSuccess { emptyList<Memo>() to null }
        }
        val memos = convertMemosWithAuthors(response.data.memos)
        return response.mapSuccess { memos to nextPageToken?.ifEmpty { null } }
    }

    private suspend fun resolveUser(creator: String?): User? {
        val key = creator?.ifEmpty { null } ?: return null
        getCachedUser(key)?.let { return it }
        val fetched = memosApi.getUser(getId(key)).getOrNull() ?: return null
        return User(
            identifier = fetched.name,
            name = fetched.displayName ?: fetched.username,
            startDate = fetched.createTime ?: Clock.System.now(),
            avatarUrl = fetched.avatarUrl,
            role = fetched.role.toUserRole(),
        ).also { putCachedUser(fetched.name, it) }
    }

    private suspend fun convertMemosWithAuthors(memos: List<MemosV1Memo>): List<Memo> {
        val creators = memos.mapNotNullTo(mutableSetOf()) { it.creator?.ifEmpty { null } }
        val uncached = creators.filterNot { hasCachedUser(it) }
        if (uncached.isNotEmpty()) {
            coroutineScope {
                uncached.map { creator ->
                    async { resolveUser(creator) }
                }.awaitAll()
            }
        }
        return memos.map { convertMemo(it, it.creator?.let(::getCachedUser)) }
    }

    override suspend fun getMemo(remoteId: String): ApiResult<Memo> {
        val resp = memosApi.getMemo(getId(remoteId))
        if (resp !is ApiResult.Success) {
            return resp.mapSuccess { convertMemo(this) }
        }
        val creator = resolveUser(resp.data.creator)
        return ApiResult.Success(convertMemo(resp.data, creator))
    }

    // Servers accept 1-32 letters and digits; a UUID without its dashes is exactly 32.
    override fun remoteIdForNewMemo(localIdentifier: String): String? =
        localIdentifier.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            .takeIf { it.length in 1..32 }
            ?.let { "memos/$it" }

    override suspend fun createMemo(
        content: String,
        visibility: MemoVisibility,
        resourceRemoteIds: List<String>,
        tags: List<String>?,
        createdAt: Instant?,
        location: MemoLocation?,
        space: String?,
        remoteId: String?,
    ): ApiResult<Memo> {
        return memosApi.createMemo(
            MemosV1CreateMemoRequest(
                content = content,
                visibility = MemosVisibility.fromMemoVisibility(visibility),
                attachments = resourceRemoteIds.map { MemosV1Resource(name = getName(it)) },
                createTime = createdAt,
                location = location,
                space = space,
            ),
            memoId = remoteId?.let(::getId),
        ).mapSuccess { convertMemo(this) }
    }

    override suspend fun updateMemo(
        remoteId: String,
        content: String?,
        resourceRemoteIds: List<String>?,
        visibility: MemoVisibility?,
        tags: List<String>?,
        pinned: Boolean?,
        archived: Boolean?,
        location: MemoLocationChange?,
        space: String?,
    ): ApiResult<Memo> {
        val request = UpdateMemoRequest(
            content = content,
            visibility = visibility?.let { MemosVisibility.fromMemoVisibility(it) },
            pinned = pinned,
            state = archived?.let { isArchived -> if (isArchived) MemosV1State.ARCHIVED else MemosV1State.NORMAL },
            updateTime = Clock.System.now(),
            attachments = resourceRemoteIds?.map { MemosV1Resource(name = getName(it)) },
            location = location?.value,
            space = space?.ifEmpty { null },
        )
        val resp = memosApi.updateMemo(
            getId(remoteId),
            request,
            updateMask = if (location != null || space != null) {
                request.updateMask(includeLocation = location != null, includeSpace = space != null)
            } else null,
        )
        if (resp !is ApiResult.Success) {
            return resp.mapSuccess { convertMemo(this) }
        }
        val creator = resp.data.creator?.let(::getCachedUser) ?: resolveUser(resp.data.creator)
        return ApiResult.Success(convertMemo(resp.data, creator))
    }

    override suspend fun deleteMemo(remoteId: String): ApiResult<Unit> {
        return memosApi.deleteMemo(getId(remoteId))
    }

    override suspend fun listResources(): ApiResult<List<Resource>> {
        return memosApi.listResources().mapSuccess { this.attachments.map { convertResource(it) } }
    }

    @OptIn(ExperimentalEncodingApi::class)
    override suspend fun createResource(
        filename: String,
        mimeType: String?,
        contentLength: Long?,
        readBytes: suspend () -> ByteArray,
        memoRemoteId: String?,
    ): ApiResult<Resource> {
        val encoded = try {
            Base64.encode(readBytes())
        } catch (e: Throwable) {
            return ApiResult.Failure.Exception(e)
        }
        return memosApi.createResource(
            CreateResourceRequest(
                filename = filename,
                type = mimeType ?: "application/octet-stream",
                content = encoded,
                memo = memoRemoteId?.let { getName(it) },
            )
        ).mapSuccess { convertResource(this) }
    }

    override suspend fun deleteResource(remoteId: String): ApiResult<Unit> {
        return memosApi.deleteResource(getId(remoteId))
    }

    override suspend fun getCurrentUser(): ApiResult<User> {
        val currentUserResp = memosApi.getCurrentUser()
        if (currentUserResp !is ApiResult.Success) {
            return currentUserResp as ApiResult.Failure
        }
        val user = currentUserResp.data.user ?: return ApiResult.Failure.Exception(KubusException.notLogin)
        val baseUser = User(
            identifier = user.name,
            name = user.displayName ?: user.username,
            startDate = user.createTime ?: Clock.System.now(),
            avatarUrl = user.avatarUrl,
            role = user.role.toUserRole(),
        )

        val settings = memosApi.getUserSetting(getId(baseUser.identifier)).getOrNull()
        val visibility = settings?.generalSetting?.memoVisibility?.toMemoVisibility()
            ?: MemoVisibility.PRIVATE
        return ApiResult.Success(baseUser.copy(defaultVisibility = visibility))
    }
}

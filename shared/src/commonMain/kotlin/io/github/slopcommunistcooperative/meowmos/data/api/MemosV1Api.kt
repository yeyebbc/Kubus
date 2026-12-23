package io.github.slopcommunistcooperative.meowmos.data.api

import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlin.time.Instant

interface MemosV1Api {
    suspend fun getCurrentUser(): ApiResult<GetCurrentUserResponse>

    suspend fun getUserSetting(userId: String): ApiResult<MemosV1UserSetting>

    suspend fun listMemos(
        pageSize: Int,
        pageToken: String? = null,
        state: MemosV1State? = null,
        filter: String? = null,
    ): ApiResult<ListMemosResponse>

    suspend fun listSpaces(
        pageSize: Int,
        pageToken: String?,
    ): ApiResult<ListSpacesResponse>

    suspend fun createMemo(body: MemosV1CreateMemoRequest, memoId: String? = null): ApiResult<MemosV1Memo>

    suspend fun getMemo(memoId: String): ApiResult<MemosV1Memo>

    suspend fun listComments(
        memoId: String,
        pageSize: Int,
        pageToken: String?,
    ): ApiResult<ListMemosResponse>

    suspend fun createComment(
        memoId: String,
        body: MemosV1CreateMemoRequest,
    ): ApiResult<MemosV1Memo>

    suspend fun updateMemo(
        memoId: String,
        body: UpdateMemoRequest,
        updateMask: String? = null,
    ): ApiResult<MemosV1Memo>

    suspend fun deleteMemo(memoId: String): ApiResult<Unit>

    suspend fun listResources(): ApiResult<ListResourceResponse>

    suspend fun createResource(body: CreateResourceRequest): ApiResult<MemosV1Resource>

    suspend fun deleteResource(resourceId: String): ApiResult<Unit>

    suspend fun getProfile(): ApiResult<MemosProfile>

    suspend fun getUser(userId: String): ApiResult<MemosV1User>

    suspend fun getUserStats(userId: String): ApiResult<MemosV1Stats>
}

class MemosV1ApiClient(
    private val httpClient: HttpClient,
) : MemosV1Api {
    override suspend fun getCurrentUser(): ApiResult<GetCurrentUserResponse> = safeKtorCall {
        httpClient.get("api/v1/auth/me")
    }

    override suspend fun getUserSetting(userId: String): ApiResult<MemosV1UserSetting> = safeKtorCall {
        httpClient.get("api/v1/users/$userId/settings/GENERAL")
    }

    override suspend fun listMemos(
        pageSize: Int,
        pageToken: String?,
        state: MemosV1State?,
        filter: String?,
    ): ApiResult<ListMemosResponse> = safeKtorCall {
        httpClient.get("api/v1/memos") {
            parameter("pageSize", pageSize)
            pageToken?.let { parameter("pageToken", it) }
            state?.let { parameter("state", it.name) }
            filter?.let { parameter("filter", it) }
        }
    }

    override suspend fun listSpaces(
        pageSize: Int,
        pageToken: String?,
    ): ApiResult<ListSpacesResponse> = safeKtorCall {
        httpClient.get("api/v1/spaces") {
            parameter("pageSize", pageSize)
            pageToken?.let { parameter("pageToken", it) }
        }
    }

    override suspend fun createMemo(body: MemosV1CreateMemoRequest, memoId: String?): ApiResult<MemosV1Memo> = safeKtorCall {
        httpClient.post("api/v1/memos") {
            parameter("memoId", memoId)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun getMemo(memoId: String): ApiResult<MemosV1Memo> = safeKtorCall {
        httpClient.get("api/v1/memos/$memoId")
    }

    override suspend fun listComments(
        memoId: String,
        pageSize: Int,
        pageToken: String?,
    ): ApiResult<ListMemosResponse> = safeKtorCall {
        httpClient.get("api/v1/memos/$memoId/comments") {
            parameter("pageSize", pageSize)
            pageToken?.let { parameter("pageToken", it) }
        }
    }

    override suspend fun createComment(
        memoId: String,
        body: MemosV1CreateMemoRequest,
    ): ApiResult<MemosV1Memo> = safeKtorCall {
        httpClient.post("api/v1/memos/$memoId/comments") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun updateMemo(
        memoId: String,
        body: UpdateMemoRequest,
        updateMask: String?,
    ): ApiResult<MemosV1Memo> = safeKtorCall {
        httpClient.patch("api/v1/memos/$memoId") {
            updateMask?.let { parameter("updateMask", it) }
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun deleteMemo(memoId: String): ApiResult<Unit> = safeKtorCall {
        httpClient.delete("api/v1/memos/$memoId")
    }

    override suspend fun listResources(): ApiResult<ListResourceResponse> = safeKtorCall {
        httpClient.get("api/v1/attachments")
    }

    override suspend fun createResource(body: CreateResourceRequest): ApiResult<MemosV1Resource> = safeKtorCall {
        httpClient.post("api/v1/attachments") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun deleteResource(resourceId: String): ApiResult<Unit> = safeKtorCall {
        httpClient.delete("api/v1/attachments/$resourceId")
    }

    override suspend fun getProfile(): ApiResult<MemosProfile> = safeKtorCall {
        httpClient.get("api/v1/instance/profile")
    }

    override suspend fun getUser(userId: String): ApiResult<MemosV1User> = safeKtorCall {
        httpClient.get("api/v1/users/$userId")
    }

    override suspend fun getUserStats(userId: String): ApiResult<MemosV1Stats> = safeKtorCall {
        httpClient.get("api/v1/users/$userId:getStats")
    }
}

@Serializable
data class MemosV1User(
    val name: String,
    val role: MemosRole = MemosRole.ROLE_UNSPECIFIED,
    val username: String,
    val email: String? = null,
    val displayName: String? = null,
    val avatarUrl: String? = null,
    val description: String? = null,
    val state: MemosV1State = MemosV1State.STATE_UNSPECIFIED,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val createTime: Instant? = null,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val updateTime: Instant? = null,
)

@Serializable
data class GetCurrentUserResponse(
    val user: MemosV1User?,
)

@Serializable
data class MemosV1CreateMemoRequest(
    val content: String,
    val visibility: MemosVisibility?,
    val attachments: List<MemosV1Resource>?,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val createTime: Instant? = null,
    val location: MemoLocation? = null,
    val space: String? = null,
    val parent: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ListMemosResponse(
    @JsonNames("comments") // Calendar versions before 26.11.2 used this key on the comments endpoint.
    val memos: List<MemosV1Memo> = emptyList(),
    val nextPageToken: String? = null,
)

@Serializable
data class ListSpacesResponse(
    val spaces: List<MemoSpace> = emptyList(),
    val nextPageToken: String? = null,
)

@Serializable
data class UpdateMemoRequest(
    val content: String? = null,
    val visibility: MemosVisibility? = null,
    val state: MemosV1State? = null,
    val pinned: Boolean? = null,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val updateTime: Instant? = null,
    val attachments: List<MemosV1Resource>? = null,
    val location: MemoLocation? = null,
    val space: String? = null,
) {
    // An explicit mask can clear metadata even when the network serializer omits nulls.
    fun updateMask(includeLocation: Boolean, includeSpace: Boolean): String = buildList {
        if (content != null) add("content")
        if (visibility != null) add("visibility")
        if (state != null) add("state")
        if (pinned != null) add("pinned")
        if (updateTime != null) add("update_time")
        if (attachments != null) add("attachments")
        if (includeLocation) add("location")
        if (includeSpace) add("space")
    }.joinToString(",")
}

@Serializable
data class ListResourceResponse(
    val attachments: List<MemosV1Resource>,
)

@Serializable
data class CreateResourceRequest(
    val filename: String,
    val type: String,
    val content: String,
    val memo: String?,
)

@Serializable
data class MemosV1Memo(
    val name: String,
    val state: MemosV1State? = null,
    val creator: String? = null,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val createTime: Instant? = null,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val updateTime: Instant? = null,
    val content: String? = null,
    val visibility: MemosVisibility? = null,
    val pinned: Boolean? = null,
    val attachments: List<MemosV1Resource>? = null,
    val tags: List<String>? = null,
    val location: MemoLocation? = null,
    val parent: String? = null,
    val space: String? = null,
)

@Serializable
data class MemosV1Resource(
    val name: String? = null,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val createTime: Instant? = null,
    val filename: String? = null,
    val externalLink: String? = null,
    val type: String? = null,
    val size: String? = null,
    val memo: String? = null,
) {
    fun uri(host: String): String {
        if (!externalLink.isNullOrEmpty()) {
            return externalLink
        }
        val segments = buildList {
            add("file")
            (name ?: "").split('/').filter { it.isNotEmpty() }.forEach { add(it) }
            add(filename ?: "")
        }
        return URLBuilder(host).appendPathSegments(segments).buildString()
    }
}

@Serializable
data class MemosV1UserSettingGeneralSetting(
    val locale: String? = null,
    val memoVisibility: MemosVisibility? = null,
    val theme: String? = null,
)

@Serializable
data class MemosV1UserSetting(
    val generalSetting: MemosV1UserSettingGeneralSetting?,
)

@Serializable
enum class MemosV1State {
    @SerialName("STATE_UNSPECIFIED")
    STATE_UNSPECIFIED,
    @SerialName("NORMAL")
    NORMAL,
    @SerialName("ARCHIVED")
    ARCHIVED,
}

@Serializable
data class MemosV1Stats(
    // Memos 0.27–0.31 return `tagCount`; 26.10+ renamed it to `tagCounts`.
    val tagCount: Map<String, Int>? = null,
    val tagCounts: Map<String, Int>? = null,
)

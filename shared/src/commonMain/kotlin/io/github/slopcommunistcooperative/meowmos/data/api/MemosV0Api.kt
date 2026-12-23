package io.github.slopcommunistcooperative.meowmos.data.api

import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.User
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.parameters
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
data class MemosV0CreateMemoInput(
    val content: String,
    val visibility: MemosVisibility? = null,
    val resourceIdList: List<Long>? = null,
    val pinned: Boolean? = null,
    val createdTs: Long? = null,
)

@Serializable
data class MemosV0UpdateMemoOrganizerInput(
    val pinned: Boolean,
)

@Serializable
data class MemosV0UpdateTagInput(
    val name: String,
)

@Serializable
data class MemosV0PatchMemoInput(
    val id: Long,
    val createdTs: Long? = null,
    val rowStatus: MemosRowStatus? = null,
    val content: String? = null,
    val visibility: MemosVisibility? = null,
    val resourceIdList: List<Long>? = null,
)

interface MemosV0Api {
    suspend fun me(): ApiResult<MemosV0User>

    suspend fun listMemo(
        creatorId: Long? = null,
        rowStatus: MemosRowStatus? = null,
        visibility: MemosVisibility? = null,
    ): ApiResult<List<MemosV0Memo>>

    suspend fun createMemo(body: MemosV0CreateMemoInput): ApiResult<MemosV0Memo>

    suspend fun getCommentParent(memoId: Long): ApiResult<MemosV0CommentResponse>

    suspend fun listComments(memoId: Long): ApiResult<MemosV0CommentsResponse>

    suspend fun createComment(
        memoId: Long,
        content: String,
        visibility: String,
    ): ApiResult<MemosV0CommentResponse>

    suspend fun getCommentUser(userId: Long): ApiResult<MemosV0CommentUserResponse>

    suspend fun getTags(creatorId: Long? = null): ApiResult<List<String>>

    suspend fun updateTag(body: MemosV0UpdateTagInput): ApiResult<String>

    suspend fun updateMemoOrganizer(
        memoId: Long,
        body: MemosV0UpdateMemoOrganizerInput,
    ): ApiResult<MemosV0Memo>

    suspend fun patchMemo(memoId: Long, body: MemosV0PatchMemoInput): ApiResult<MemosV0Memo>

    suspend fun getMemo(memoId: Long): ApiResult<MemosV0Memo>

    suspend fun deleteMemo(memoId: Long): ApiResult<Unit>

    suspend fun getResources(): ApiResult<List<MemosV0Resource>>

    suspend fun uploadResource(
        filename: String,
        mimeType: String?,
        bytes: ByteArray,
    ): ApiResult<MemosV0Resource>

    suspend fun deleteResource(resourceId: Long): ApiResult<Unit>

    suspend fun status(): ApiResult<MemosV0Status>
}

class MemosV0ApiClient(
    private val httpClient: HttpClient,
) : MemosV0Api {
    override suspend fun me(): ApiResult<MemosV0User> = safeKtorCall {
        httpClient.get("api/v1/user/me")
    }

    override suspend fun listMemo(
        creatorId: Long?,
        rowStatus: MemosRowStatus?,
        visibility: MemosVisibility?,
    ): ApiResult<List<MemosV0Memo>> = safeKtorCall {
        httpClient.get("api/v1/memo") {
            creatorId?.let { parameter("creatorId", it) }
            rowStatus?.let { parameter("rowStatus", it.name) }
            visibility?.let { parameter("visibility", it.name) }
        }
    }

    override suspend fun createMemo(body: MemosV0CreateMemoInput): ApiResult<MemosV0Memo> = safeKtorCall {
        httpClient.post("api/v1/memo") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun getCommentParent(memoId: Long): ApiResult<MemosV0CommentResponse> = safeKtorCall {
        httpClient.get("api/v2/memos/$memoId")
    }

    override suspend fun listComments(memoId: Long): ApiResult<MemosV0CommentsResponse> = safeKtorCall {
        httpClient.get("api/v2/memos/$memoId/comments")
    }

    override suspend fun createComment(
        memoId: Long,
        content: String,
        visibility: String,
    ): ApiResult<MemosV0CommentResponse> = safeKtorCall {
        httpClient.submitForm(
            url = "api/v2/memos/$memoId/comments",
            formParameters = parameters {
                append("comment.content", content)
                append("comment.visibility", visibility)
            },
        )
    }

    override suspend fun getCommentUser(userId: Long): ApiResult<MemosV0CommentUserResponse> = safeKtorCall {
        httpClient.get("api/v2/users/$userId")
    }

    override suspend fun getTags(creatorId: Long?): ApiResult<List<String>> = safeKtorCall {
        httpClient.get("api/v1/tag") {
            creatorId?.let { parameter("creatorId", it) }
        }
    }

    override suspend fun updateTag(body: MemosV0UpdateTagInput): ApiResult<String> = safeKtorCall {
        httpClient.post("api/v1/tag") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun updateMemoOrganizer(
        memoId: Long,
        body: MemosV0UpdateMemoOrganizerInput,
    ): ApiResult<MemosV0Memo> = safeKtorCall {
        httpClient.post("api/v1/memo/$memoId/organizer") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun patchMemo(memoId: Long, body: MemosV0PatchMemoInput): ApiResult<MemosV0Memo> = safeKtorCall {
        httpClient.patch("api/v1/memo/$memoId") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun getMemo(memoId: Long): ApiResult<MemosV0Memo> = safeKtorCall {
        httpClient.get("api/v1/memo/$memoId")
    }

    override suspend fun deleteMemo(memoId: Long): ApiResult<Unit> = safeKtorCall {
        httpClient.delete("api/v1/memo/$memoId")
    }

    override suspend fun getResources(): ApiResult<List<MemosV0Resource>> = safeKtorCall {
        httpClient.get("api/v1/resource")
    }

    override suspend fun uploadResource(
        filename: String,
        mimeType: String?,
        bytes: ByteArray,
    ): ApiResult<MemosV0Resource> = safeKtorCall {
        val safeFilename = filename.replace("\"", "_")
        httpClient.submitFormWithBinaryData(
            url = "api/v1/resource/blob",
            formData = formData {
                append(
                    key = "file",
                    value = bytes,
                    headers = Headers.build {
                        append(HttpHeaders.ContentType, mimeType ?: "application/octet-stream")
                        append(HttpHeaders.ContentDisposition, "filename=\"$safeFilename\"")
                    },
                )
            },
        )
    }

    override suspend fun deleteResource(resourceId: Long): ApiResult<Unit> = safeKtorCall {
        httpClient.delete("api/v1/resource/$resourceId")
    }

    override suspend fun status(): ApiResult<MemosV0Status> = safeKtorCall {
        httpClient.get("api/v1/status")
    }
}

@Serializable
data class MemosV0User(
    val createdTs: Long,
    val email: String?,
    val id: Long,
    val name: String?,
    val role: MemosRole = MemosRole.USER,
    val rowStatus: MemosRowStatus = MemosRowStatus.NORMAL,
    val updatedTs: Long?,
    val userSettingList: List<MemosV0UserSetting>? = null,
    val nickname: String?,
    val username: String?,
    val avatarUrl: String?,
) {
    val displayEmail get() = email ?: username ?: ""
    val displayName get() = nickname ?: name ?: ""

    private val memoVisibility: MemosVisibility
        get() = userSettingList?.find { it.key == MemosV0UserSettingKey.MEMO_VISIBILITY }?.let {
            try {
                MemosVisibility.valueOf(it.value.removePrefix("\"").removeSuffix("\""))
            } catch (_: IllegalArgumentException) {
                MemosVisibility.PRIVATE
            }
        } ?: MemosVisibility.PRIVATE

    fun toUser(): User {
        return User(
            identifier = id.toString(),
            name = displayName,
            startDate = Instant.fromEpochSeconds(createdTs),
            defaultVisibility = memoVisibility.toMemoVisibility(),
            avatarUrl = avatarUrl,
            role = role.toUserRole(),
        )
    }
}

@Serializable
enum class MemosV0UserSettingKey {
    @SerialName("locale")
    LOCALE,
    @SerialName("memo-visibility")
    MEMO_VISIBILITY,
    @SerialName("editorFontStyle")
    EDITOR_FONT_STYLE,
    UNKNOWN,
}

@Serializable
data class MemosV0UserSetting(
    val key: MemosV0UserSettingKey = MemosV0UserSettingKey.UNKNOWN,
    val value: String,
)

@Serializable
data class MemosV0Memo(
    val id: Long,
    val createdTs: Long,
    val creatorId: Long,
    val creatorName: String? = null,
    var content: String,
    var pinned: Boolean,
    val rowStatus: MemosRowStatus = MemosRowStatus.NORMAL,
    val updatedTs: Long,
    val visibility: MemosVisibility = MemosVisibility.PRIVATE,
    val resourceList: List<MemosV0Resource>? = null,
    val relationList: List<MemosV0Relation>? = null,
)

@Serializable
data class MemosV0Relation(val memoId: Long, val type: String)

@Serializable
data class MemosV0CommentResponse(val memo: MemosV0CommentMemo)

@Serializable
data class MemosV0CommentsResponse(val memos: List<MemosV0CommentMemo> = emptyList())

@Serializable
data class MemosV0CommentMemo(
    val name: String,
    val content: String = "",
    val creator: String = "",
    val visibility: MemosVisibility = MemosVisibility.PRIVATE,
    val rowStatus: MemosRowStatus = MemosRowStatus.NORMAL,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val createTime: Instant? = null,
    val resources: List<MemosV0CommentResource> = emptyList(),
)

@Serializable
data class MemosV0CommentResource(
    val name: String,
    val uid: String? = null,
    val filename: String = "",
    val externalLink: String? = null,
    val type: String? = null,
    @Serializable(with = Rfc3339InstantSerializer::class)
    val createTime: Instant? = null,
) {
    fun uri(host: String): String =
        v0ResourceUri(host, name.substringAfterLast('/'), filename, externalLink, uid)
}

@Serializable
data class MemosV0CommentUserResponse(val user: MemosV0CommentUser)

@Serializable
data class MemosV0CommentUser(val username: String, val nickname: String? = null)

@Serializable
data class MemosV0Resource(
    val id: Long,
    val createdTs: Long,
    val creatorId: Long,
    val filename: String,
    val size: Long,
    val type: String,
    val updatedTs: Long,
    val externalLink: String?,
    val publicId: String?,
    var name: String?,
    var uid: String?,
) {
    fun uri(host: String): String = v0ResourceUri(
        host,
        id.toString(),
        publicId?.takeIf { it.isNotEmpty() } ?: filename,
        externalLink,
        uid?.takeIf { it.isNotEmpty() } ?: name,
    )
}

private fun v0ResourceUri(
    host: String,
    id: String,
    filename: String,
    externalLink: String?,
    uid: String?,
): String {
    if (!externalLink.isNullOrEmpty()) return externalLink
    val builder = URLBuilder(host).appendPathSegments("o", "r")
    if (!uid.isNullOrEmpty()) {
        builder.appendPathSegments(uid)
    } else {
        builder.appendPathSegments(id, filename)
    }
    return builder.buildString()
}

@Serializable
data class MemosV0Status(
    val profile: MemosProfile,
)

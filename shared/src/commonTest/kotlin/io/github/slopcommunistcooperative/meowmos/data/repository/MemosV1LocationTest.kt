package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.api.CreateResourceRequest
import io.github.slopcommunistcooperative.meowmos.data.api.GetCurrentUserResponse
import io.github.slopcommunistcooperative.meowmos.data.api.ListMemosResponse
import io.github.slopcommunistcooperative.meowmos.data.api.ListResourceResponse
import io.github.slopcommunistcooperative.meowmos.data.api.ListSpacesResponse
import io.github.slopcommunistcooperative.meowmos.data.api.MemosProfile
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1CreateMemoRequest
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Memo
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Resource
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1State
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Stats
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1User
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1UserSetting
import io.github.slopcommunistcooperative.meowmos.data.api.UpdateMemoRequest
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemosV1LocationTest {
    private val location = MemoLocation("Home", -1.234567, 2.345678)
    private var createRequest: MemosV1CreateMemoRequest? = null
    private var updateRequest: UpdateMemoRequest? = null
    private var updateMask: String? = null

    private val api = object : MemosV1Api {
        override suspend fun createMemo(body: MemosV1CreateMemoRequest, memoId: String?): ApiResult<MemosV1Memo> {
            createRequest = body
            return ApiResult.Success(MemosV1Memo(name = "memos/a", location = body.location))
        }

        override suspend fun updateMemo(
            memoId: String,
            body: UpdateMemoRequest,
            updateMask: String?,
        ): ApiResult<MemosV1Memo> {
            updateRequest = body
            this@MemosV1LocationTest.updateMask = updateMask
            return ApiResult.Success(MemosV1Memo(name = "memos/a", location = body.location))
        }

        override suspend fun listMemos(
            pageSize: Int,
            pageToken: String?,
            state: MemosV1State?,
            filter: String?,
        ): ApiResult<ListMemosResponse> =
            ApiResult.Success(ListMemosResponse(listOf(MemosV1Memo(name = "memos/a", location = location)), null))

        override suspend fun getCurrentUser(): ApiResult<GetCurrentUserResponse> = error("Unexpected")
        override suspend fun getUserSetting(userId: String): ApiResult<MemosV1UserSetting> = error("Unexpected")
        override suspend fun listSpaces(pageSize: Int, pageToken: String?): ApiResult<ListSpacesResponse> = error("Unexpected")
        override suspend fun getMemo(memoId: String): ApiResult<MemosV1Memo> = error("Unexpected")
        override suspend fun listComments(memoId: String, pageSize: Int, pageToken: String?): ApiResult<ListMemosResponse> = error("Unexpected")
        override suspend fun createComment(memoId: String, body: MemosV1CreateMemoRequest): ApiResult<MemosV1Memo> = error("Unexpected")
        override suspend fun deleteMemo(memoId: String): ApiResult<Unit> = error("Unexpected")
        override suspend fun listResources(): ApiResult<ListResourceResponse> = error("Unexpected")
        override suspend fun createResource(body: CreateResourceRequest): ApiResult<MemosV1Resource> = error("Unexpected")
        override suspend fun deleteResource(resourceId: String): ApiResult<Unit> = error("Unexpected")
        override suspend fun getProfile(): ApiResult<MemosProfile> = error("Unexpected")
        override suspend fun getUser(userId: String): ApiResult<MemosV1User> = error("Unexpected")
        override suspend fun getUserStats(userId: String): ApiResult<MemosV1Stats> = error("Unexpected")
    }

    private val repository = MemosV1Repository(api, Account.MemosV1(MemosAccount(remoteIdentifier = "users/a")))

    @Test fun createAndPullPreserveLocation() = runTest {
        val created = repository.createMemo("note", MemoVisibility.PRIVATE, emptyList(), location = location)
        assertEquals(location, createRequest?.location)
        assertEquals(location, (created as ApiResult.Success).data.location)
        assertEquals(location, (repository.listMemos() as ApiResult.Success).data.single().location)
    }

    @Test fun removingLocationUsesAnExplicitMaskDespiteOmittedNulls() = runTest {
        repository.updateMemo("memos/a", content = "changed", pinned = false, resourceRemoteIds = emptyList(), location = MemoLocationChange(null))
        assertNull(updateRequest?.location)
        assertEquals(setOf("content", "pinned", "attachments", "update_time", "location"), updateMask!!.split(',').toSet())
        val networkJson = Json { explicitNulls = false }
        assertFalse(networkJson.encodeToString(requireNotNull(updateRequest)).contains("\"location\""))
        assertTrue(networkJson.encodeToString(requireNotNull(updateRequest)).contains("\"pinned\":false"))
    }

    @Test fun locationEditsUseMaskWhileUnrelatedUpdatesLeaveLocationAlone() = runTest {
        repository.updateMemo("memos/a", location = MemoLocationChange(location))
        assertEquals(location, updateRequest?.location)
        assertEquals(setOf("update_time", "location"), updateMask!!.split(',').toSet())
        repository.updateMemo("memos/a", pinned = true)
        assertNull(updateRequest?.location)
        assertNull(updateMask)
    }
}

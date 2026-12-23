package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1ApiClient
import io.github.slopcommunistcooperative.meowmos.data.api.createMemosHttpClient
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoSpace
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.UserRole
import io.github.slopcommunistcooperative.meowmos.data.model.getOrThrow
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemosV1SpacesTest {
    private val family = MemoSpace("spaces/family", "Family")

    @Test fun createSendsTheMemoIdDerivedFromTheLocalRow() = runTest {
        val sent = mutableListOf<String?>()
        val repository = repository("memo-id") { request ->
            when (request.url.encodedPath) {
                "/notes/api/v1/memos" -> {
                    sent += request.url.parameters["memoId"]
                    200 to """{"name":"memos/x"}"""
                }
                else -> 404 to "{}"
            }
        }
        val id = repository.remoteIdForNewMemo("5b0e2a4c-1D2E-4f60-8a7b-9c0d1e2f3a4b")
        assertEquals("memos/5b0e2a4c1D2E4f608a7b9c0d1e2f3a4b", id)
        assertNull(repository.remoteIdForNewMemo("a".repeat(33)))
        for (remoteId in listOf(id, null)) {
            repository.createMemo("text", MemoVisibility.PRIVATE, emptyList(), remoteId = remoteId).getOrThrow()
        }
        assertEquals(listOf<String?>("5b0e2a4c1D2E4f608a7b9c0d1e2f3a4b", null), sent)
    }

    @Test fun listsEveryPageOfSpacesOnCalendarVersionServers() = runTest {
        val repository = repository("modern-spaces") { request ->
            when (request.url.encodedPath) {
                "/notes/api/instance/profile" -> 200 to """{"version":"26.11.2"}"""
                "/notes/api/spaces" -> when (request.url.parameters["pageToken"]) {
                    null -> 200 to """{"spaces":[{"name":"spaces/family","title":"Family"}],"nextPageToken":"second"}"""
                    "second" -> 200 to """{"spaces":[{"name":"spaces/friends","title":"Friends"}]}"""
                    else -> 400 to "{}"
                }
                else -> 404 to "{}"
            }
        }

        assertEquals(listOf(family, MemoSpace("spaces/friends", "Friends")), repository.listSpaces().getOrThrow())
    }

    @Test fun spaceTimelineIncludesOtherAuthorsAndFollowsEveryPage() = runTest {
        val filters = mutableListOf<String?>()
        val pages = mutableListOf<String?>()
        val repository = repository("space-timeline") { request ->
            when (request.url.encodedPath) {
                "/notes/api/instance/profile" -> 200 to """{"version":"26.11.3"}"""
                "/notes/api/users/member" -> 200 to
                    """{"name":"users/member","username":"member","displayName":"Other member"}"""
                "/notes/api/memos" -> {
                    filters.add(request.url.parameters["filter"])
                    val page = request.url.parameters["pageToken"]
                    pages.add(page)
                    when (page) {
                        null -> 200 to """{"memos":[
                            {"name":"memos/ours","creator":"users/a","space":"spaces/family"},
                            {"name":"memos/other-space","space":"spaces/friends"},
                            {"name":"memos/archived","state":"ARCHIVED","space":"spaces/family"},
                            {"name":"memos/reply","parent":"memos/ours","space":"spaces/family"}],
                            "nextPageToken":"second"}"""
                        "second" -> 200 to """{"memos":[
                            {"name":"memos/theirs","creator":"users/member","space":"spaces/family","visibility":"SPACE"}]}"""
                        else -> 400 to "{}"
                    }
                }
                else -> 404 to "{}"
            }
        }

        val memos = repository.listSpaceMemos(family).getOrThrow()
        assertEquals(listOf("memos/ours", "memos/theirs"), memos.map { it.remoteId })
        assertEquals(MemoVisibility.SPACE, memos.last().visibility)
        assertEquals("Other member", memos.last().creator?.name)
        assertEquals(listOf(null, "second"), pages)
        assertEquals<List<String?>>(List(2) { """space == "spaces/family"""" }, filters)
    }

    @Test fun aFailedLaterPageIsNotShownAsACompleteTimeline() = runTest {
        val repository = repository("space-pagination-failure") { request ->
            if (!request.url.encodedPath.endsWith("/memos")) {
                404 to "{}"
            } else if (request.url.parameters["pageToken"] == null) {
                200 to """{"memos":[{"name":"memos/first","space":"spaces/family"}],"nextPageToken":"second"}"""
            } else {
                403 to "{}"
            }
        }
        assertTrue(repository.listSpaceMemos(family) is ApiResult.Failure)
    }

    @Test fun olderServerWithoutSpacesStillAllowsPersonalMemos() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val repository = repository("legacy-spaces") { request ->
            requests.add(request)
            when (request.url.encodedPath) {
                "/notes/api/v1/memos" -> 200 to """{"name":"memos/note","visibility":"PRIVATE"}"""
                else -> 404 to "{}"
            }
        }

        assertTrue(repository.listSpaces().getOrThrow().isEmpty())
        val memo = repository.createMemo("personal note", MemoVisibility.PRIVATE, emptyList()).getOrThrow()
        assertNull(memo.space)
        assertFalse("space" in body(requests.last()))
    }

    @Test fun postingAndUnassigningSendPlacementAndAudienceTogether() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val repository = repository("posting-spaces") { request ->
            requests.add(request)
            when (request.method) {
                HttpMethod.Post -> 200 to """{"name":"memos/note","space":"spaces/family","visibility":"SPACE"}"""
                HttpMethod.Patch -> 200 to """{"name":"memos/note","visibility":"PRIVATE"}"""
                else -> 404 to "{}"
            }
        }

        val created = repository.createMemo("family note", MemoVisibility.SPACE, emptyList(), space = family.name).getOrThrow()
        assertEquals(family.name, created.space)
        val create = body(requests.last())
        assertEquals(family.name, create.getValue("space").jsonPrimitive.content)
        assertEquals("SPACE", create.getValue("visibility").jsonPrimitive.content)

        val removed = repository.updateMemo(created.remoteId, visibility = MemoVisibility.PRIVATE, space = "").getOrThrow()
        assertNull(removed.space)
        val update = requests.last()
        assertEquals(setOf("visibility", "update_time", "space"), update.url.parameters["updateMask"]?.split(',')?.toSet())
        assertFalse("space" in body(update))
        assertEquals("PRIVATE", body(update).getValue("visibility").jsonPrimitive.content)
    }

    @Test fun currentUserPreservesAdminRoleEvenIfSettingsEndpointFails() = runTest {
        val repository = repository("admin-role") { request ->
            when (request.url.encodedPath) {
                "/notes/api/instance/profile" -> 200 to """{"version":"26.11.2"}"""
                "/notes/api/auth/me" -> 200 to """{"user":{"name":"users/1","username":"admin","displayName":"Admin","role":"ADMIN"}}"""
                "/notes/api/users/1/settings/GENERAL" -> 404 to "{}"
                else -> 404 to "{}"
            }
        }

        val user = repository.getCurrentUser().getOrThrow()
        assertEquals(UserRole.ADMIN, user.role)
        assertEquals(MemoVisibility.PRIVATE, user.defaultVisibility)
    }

    @Test fun getMemoAndUpdateMemoPreserveOtherAuthor() = runTest {
        val repository = repository("admin-edit-other") { request ->
            when {
                request.url.encodedPath == "/notes/api/instance/profile" -> 200 to """{"version":"26.11.2"}"""
                request.url.encodedPath == "/notes/api/users/member" ->
                    200 to """{"name":"users/member","username":"member","displayName":"Other member","role":"USER"}"""
                request.url.encodedPath == "/notes/api/memos/shared" && request.method == HttpMethod.Get ->
                    200 to """{"name":"memos/shared","creator":"users/member","content":"Original","space":"spaces/family","visibility":"SPACE"}"""
                request.url.encodedPath == "/notes/api/memos/shared" && request.method == HttpMethod.Patch ->
                    200 to """{"name":"memos/shared","creator":"users/member","content":"Edited by admin","space":"spaces/family","visibility":"SPACE"}"""
                else -> 404 to "{}"
            }
        }

        val fetched = repository.getMemo("memos/shared").getOrThrow()
        assertEquals("Other member", fetched.creator?.name)
        val updated = repository.updateMemo("memos/shared", content = "Edited by admin").getOrThrow()
        assertEquals("Edited by admin", updated.content)
        assertEquals("Other member", updated.creator?.name)
    }

    private fun body(request: HttpRequestData) =
        Json.parseToJsonElement((request.body as TextContent).text).jsonObject

    private fun repository(host: String, respondWith: (HttpRequestData) -> Pair<Int, String>): MemosV1Repository {
        val url = "https://$host.test/notes/"
        val engine = MockEngine { request ->
            val (code, body) = respondWith(request)
            respond(
                content = body,
                status = HttpStatusCode.fromValue(code),
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        }
        val api = MemosV1ApiClient(
            createMemosHttpClient(engine, url, accessToken = null, enableCalVerPathRewrite = true)
        )
        return MemosV1Repository(api, Account.MemosV1(MemosAccount(host = url, remoteIdentifier = "users/a")))
    }
}

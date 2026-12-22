package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1ApiClient
import io.github.slopcommunistcooperative.meowmos.data.api.createMemosHttpClient
import io.github.slopcommunistcooperative.meowmos.data.model.Account
import io.github.slopcommunistcooperative.meowmos.data.model.ApiResult
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.model.MemosAccount
import io.github.slopcommunistcooperative.meowmos.data.model.getOrThrow
import io.github.slopcommunistcooperative.meowmos.data.model.getErrorMessage
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.DefaultAppStrings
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemosV1CommentsTest {
    @Test fun calendarParentFieldPaginatesAndResolvesCreators() = runTest {
        val wire = Wire("parent-field-comments", "26.11.2") { request ->
            when (request.url.encodedPath) {
                "/notes/api/memos" -> when (request.url.parameters["pageToken"]) {
                    null -> 200 to """{
                        "memos":[
                            {"name":"memos/first","creator":"users/writer","content":"first **reply**","parent":"memos/note"},
                            {"name":"memos/second","creator":"users/writer","parent":"memos/note"}
                        ],
                        "nextPageToken":"page+2/="
                    }"""
                    "page+2/=" -> 200 to "{}"
                    else -> 400 to "{}"
                }
                "/notes/api/users/writer" -> 200 to """{"name":"users/writer","username":"writer","displayName":"Writer"}"""
                else -> 404 to "{}"
            }
        }

        val (comments, next) = wire.repository.listComments("memos/note", 2).getOrThrow()
        assertEquals(listOf("memos/first", "memos/second"), comments.map { it.remoteId })
        assertEquals(listOf("Writer", "Writer"), comments.map { it.creator?.name })
        assertEquals("first **reply**", comments.first().content)
        assertEquals("page+2/=", next)
        val (last, end) = wire.repository.listComments("memos/note", 2, next).getOrThrow()
        assertTrue(last.isEmpty())
        assertNull(end)

        val lists = wire.requests.filter { it.url.encodedPath == "/notes/api/memos" }
        assertEquals(listOf(null, "page+2/="), lists.map { it.url.parameters["pageToken"] })
        assertEquals(listOf("2", "2"), lists.map { it.url.parameters["pageSize"] })
        assertEquals(List(2) { "parent == \"memos/note\"" }, lists.map { it.url.parameters["filter"] })
        assertEquals(1, wire.requests.count { it.url.encodedPath == "/notes/api/users/writer" })
        // The plugin probes the unversioned path once, then the repository reads and caches the profile.
        assertEquals(2, wire.requests.count { it.url.encodedPath == "/notes/api/instance/profile" })
    }

    @Test fun nestedEndpointsUseTheServerPrefixAndCommentListKey() = runTest {
        for (version in listOf("0.27.0", "0.31.0", "26.10.0", "26.11.1")) {
            val calendar = version.startsWith("26.")
            val prefix = if (calendar) "/notes/api" else "/notes/api/v1"
            val route = "$prefix/memos/note/comments"
            val listKey = if (calendar) "comments" else "memos"
            val wire = Wire("nested-comments-$version", version) { request ->
                when {
                    request.url.encodedPath != route -> 404 to "{}"
                    request.method == HttpMethod.Post -> 200 to """{"name":"memos/created","visibility":"PROTECTED"}"""
                    request.url.parameters["pageToken"] == null -> 200 to
                        """{"$listKey":[{"name":"memos/first","parent":"memos/note"}],"nextPageToken":"more"}"""
                    else -> 200 to """{"nextPageToken":""}"""
                }
            }

            val (comments, next) = wire.repository.listComments("memos/note", 1).getOrThrow()
            assertEquals("memos/first", comments.single().remoteId)
            assertEquals("more", next)
            val (last, end) = wire.repository.listComments("memos/note", 1, next).getOrThrow()
            assertTrue(last.isEmpty())
            assertNull(end)
            assertEquals(
                "memos/created",
                wire.repository.createComment(
                    "memos/note",
                    "nested reply",
                    MemoVisibility.PROTECTED,
                    null,
                ).getOrThrow().remoteId,
            )

            val apiCalls = wire.requests.filterNot { it.url.encodedPath.endsWith("/instance/profile") }
            assertEquals(List(3) { route }, apiCalls.map { it.url.encodedPath })
            assertEquals(listOf("GET", "GET", "POST"), apiCalls.map { it.method.value })
            assertEquals(listOf(null, "more"), apiCalls.take(2).map { it.url.parameters["pageToken"] })
            assertEquals(listOf("1", "1"), apiCalls.take(2).map { it.url.parameters["pageSize"] })
            assertEquals(Json.parseToJsonElement("""{"content":"nested reply","visibility":"PROTECTED"}"""), body(apiCalls.last()))
        }
    }

    @Test fun calendarParentFieldPostsParentSpaceAndVisibilityTogether() = runTest {
        val wire = Wire("parent-field-publish", "26.11.2") { request ->
            if (request.method == HttpMethod.Post && request.url.encodedPath == "/notes/api/memos") {
                200 to """{"name":"memos/created","parent":"memos/note","space":"spaces/team","visibility":"SPACE"}"""
            } else {
                404 to "{}"
            }
        }

        val memo = wire.repository.createComment("memos/note", "space reply", MemoVisibility.SPACE, "spaces/team").getOrThrow()
        assertEquals("memos/created", memo.remoteId)
        assertEquals("spaces/team", memo.space)
        assertEquals(MemoVisibility.SPACE, memo.visibility)
        assertEquals(
            Json.parseToJsonElement("""{"parent":"memos/note","content":"space reply","visibility":"SPACE","space":"spaces/team"}"""),
            body(wire.requests.single { it.method == HttpMethod.Post }),
        )
    }

    @Test fun rejectedCommentPostNeverTriesTheOtherRoute() = runTest {
        for ((version, route) in listOf(
            "26.11.1" to "/notes/api/memos/note/comments",
            "26.11.2" to "/notes/api/memos",
        )) {
            val wire = Wire("failed-comment-$version", version) { 404 to "{}" }

            val response = wire.repository.createComment("memos/note", "reply", MemoVisibility.PRIVATE, null)
            assertEquals(ApiResult.HTTP_NOT_FOUND, (response as ApiResult.Failure.Error).statusCode)
            assertEquals(listOf(route), wire.requests.filter { it.method == HttpMethod.Post }.map { it.url.encodedPath })
        }
    }

    @Test fun missingOrUnknownProfileNeverSendsACommentRequest() = runTest {
        for (version in listOf(null, "dev", "0.26.0")) {
            val wire = Wire("unknown-comment-$version", version) { 200 to """{"name":"memos/unsafe"}""" }

            assertTrue(wire.repository.createComment("memos/note", "reply", MemoVisibility.PRIVATE, null) is ApiResult.Failure)
            assertTrue(wire.repository.listComments("memos/note", 1) is ApiResult.Failure)
            assertTrue(wire.requests.isNotEmpty())
            assertTrue(wire.requests.all { it.method == HttpMethod.Get && it.url.encodedPath.endsWith("/instance/profile") })
        }
    }

    @Test fun memoFeedExcludesComments() = runTest {
        val wire = Wire("feed-excludes-comments", "26.11.2") { request ->
            if (request.url.encodedPath == "/notes/api/memos") {
                200 to """{"memos":[{"name":"memos/note"},{"name":"memos/reply","parent":"memos/note"}]}"""
            } else {
                404 to "{}"
            }
        }

        assertEquals(listOf("memos/note"), wire.repository.listMemos().getOrThrow().map { it.remoteId })
    }

    private fun body(request: HttpRequestData) =
        Json.parseToJsonElement((request.body as TextContent).text)

    @Test fun commentValidationUsesPlatformMessagesForReadingAndPosting() = runTest {
        val strings = object : AppStrings by DefaultAppStrings {
            override val unsupportedComments = "此版本不支持评论"
            override val invalidCommentParent = "无效的笔记"
        }
        val wire = Wire("localized-comments", "dev", strings) { error("Unexpected request") }
        for ((parent, message) in listOf("bad" to strings.invalidCommentParent, "memos/note" to strings.unsupportedComments)) {
            assertEquals(message, wire.repository.listComments(parent, 1).getErrorMessage(strings))
            assertEquals(message, wire.repository.createComment(parent, "reply", MemoVisibility.PRIVATE, null).getErrorMessage(strings))
        }
    }

    private class Wire(host: String, version: String?, strings: AppStrings = DefaultAppStrings,
                       respondWith: (HttpRequestData) -> Pair<Int, String>) {
        val requests = mutableListOf<HttpRequestData>()
        val repository: MemosV1Repository

        init {
            val url = "https://$host.test/notes/"
            val calendar = version?.startsWith("26.") == true
            val engine = MockEngine { request ->
                requests.add(request)
                val (code, body) = when (request.url.encodedPath) {
                    "/notes/api/instance/profile" -> if (calendar) 200 to """{"version":"$version"}""" else 404 to "{}"
                    "/notes/api/v1/instance/profile" -> if (version != null && !calendar) 200 to """{"version":"$version"}""" else 404 to "{}"
                    else -> respondWith(request)
                }
                respond(
                    content = body,
                    status = HttpStatusCode.fromValue(code),
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
            val api = MemosV1ApiClient(
                createMemosHttpClient(engine, url, accessToken = null, enableCalVerPathRewrite = true)
            )
            repository = MemosV1Repository(api, Account.MemosV1(MemosAccount(host = url, remoteIdentifier = "users/a")), strings)
        }
    }
}

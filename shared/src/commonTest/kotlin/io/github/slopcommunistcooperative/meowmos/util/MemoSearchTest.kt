package io.github.slopcommunistcooperative.meowmos.util

import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.Instant

class MemoSearchTest {
    private fun memo(id: String, content: String, archived: Boolean = true, deleted: Boolean = false) =
        MemoEntity(identifier = id, accountKey = "a", content = content, date = Instant.fromEpochMilliseconds(0),
            visibility = MemoVisibility.PRIVATE, pinned = false, archived = archived, isDeleted = deleted)

    private val list = listOf(
        memo("1", "Buy Yale battery"), memo("2", "other note"),
        memo("3", "battery deleted", deleted = true), memo("4", "battery active", archived = false),
    )

    @Test fun disabled_returnsEmpty() = assertTrue(archivedSearchResults(list, "battery", false).isEmpty())
    @Test fun emptyQuery_returnsEmpty() {
        assertTrue(archivedSearchResults(list, "", true).isEmpty())
        assertTrue(archivedSearchResults(list, null, true).isEmpty())
    }
    @Test fun enabled_matchesCaseInsensitive_excludesDeletedAndActive() =
        assertEquals(listOf("1"), archivedSearchResults(list, "BATTERY", true).map { it.identifier })

    @Test fun tagIndexIsScopedToTheFeedAndSeparatesAuthorIds() = runTest {
        val own = memo("same", "#work/brief", archived = false).copy(space = "team")
        val other = SpaceMemoEntity(
            accountKey = "a", remoteId = "same", space = "team", content = "#work",
            date = own.date, visibility = MemoVisibility.SPACE, pinned = false,
        )
        val library = MemoSearchIndex(listOf(own, memo("p", "#personal", archived = false)), listOf(other))
        assertEquals(listOf("personal"), library.tagIndex("").tags)
        assertEquals(setOf("own:same", "space:same"), library.tagIndex("team").matchingIds("work"))
        assertTrue(library.tagIndex("missing").tags.isEmpty())
    }

    @Test fun searchMatchesAuthorAndKeepsLibraryPositionsAcrossFilters() = runTest {
        val shared = SpaceMemoEntity(
            accountKey = "a", remoteId = "s", space = "family", creatorName = "Yale", content = "other",
            date = Instant.fromEpochMilliseconds(2), visibility = MemoVisibility.SPACE, pinned = false,
            location = MemoLocation("Home", 1.0, 2.0),
        )
        val index = MemoSearchIndex(list, listOf(shared, shared.copy(remoteId = "gone", isDeleted = true)))
        assertEquals(listOf(4, 0), index.matchingIndices(" yale ", false, false))
        assertEquals(listOf(4), index.matchingIndices("", false, true))
        assertEquals(listOf(4, 0, 1, 3), index.matchingIndices("", true, false))
        assertEquals(listOf(0, 3), index.matchingIndices("battery", false, false))
    }

    @Test fun spaceAttachmentCacheBelongsToOneRowVersion() {
        val memo = SpaceMemoEntity(
            accountKey = "a", remoteId = "s", space = "team", content = "note",
            date = Instant.fromEpochMilliseconds(0), visibility = MemoVisibility.SPACE, pinned = false,
            resourcesJson = """[{"remoteId":"r","filename":"note.png","dateEpochMilli":1,"uri":"file:///note.png"}]""",
        )
        assertEquals("note.png", memo.parsedResources.single().filename)
        assertSame(memo.parsedResources, memo.parsedResources)
        assertTrue(memo.copy(resourcesJson = "[]").parsedResources.isEmpty())
    }

    @Test fun repeatedQueriesOnLargeLibraryPreserveNewestFirstOrder() = runTest {
        val memos = List(10_000) { n ->
            memo(n.toString(), "note $n", archived = false).copy(date = Instant.fromEpochMilliseconds(n.toLong()))
        }
        val index = MemoSearchIndex(memos, emptyList())
        for (term in listOf("note 9", "note 99", "note 999", "note 9999")) {
            val matches = index.matchingIndices(term, false, false)
            assertEquals(memos.indices.reversed().filter { memos[it].content.contains(term) }, matches)
        }
    }
}

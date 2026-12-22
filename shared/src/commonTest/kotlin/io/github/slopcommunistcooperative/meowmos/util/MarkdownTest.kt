package io.github.slopcommunistcooperative.meowmos.util

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class MarkdownTest {
    @Test
    fun feedIndexMatchesTheSharedMarkdownFilter() {
        val notes = mapOf(
            "personal" to "#Travel #Travel",
            "shared" to "#Travel/東京",
            "other" to "#travel #Traveller",
            "code" to "`#Travel`",
            "plain" to "No tags",
        )
        val index = MemoTagIndex(notes)
        assertEquals(setOf("Travel", "Travel/東京", "travel", "Traveller"), index.tags.toSet())
        for (tag in index.tags + "missing") {
            assertEquals(notes.filterValues { hasCustomTag(it, tag) }.keys, index.matchingIds(tag))
        }
        assertEquals(setOf("personal", "shared"), index.matchingIds("Travel"))
        assertTrue(MemoTagIndex(emptyMap()).tags.isEmpty())
    }

    @Test
    fun hasCustomTag_matchesExactTagsAndDescendants() {
        assertTrue(hasCustomTag("A note with #foo and #other", "foo"))
        assertTrue(hasCustomTag("#foo/bar", "foo"))
        assertTrue(hasCustomTag("#foo/bar/baz", "foo"))
        assertTrue(hasCustomTag("#foo/bar/baz", "foo/bar"))
        assertTrue(hasCustomTag("#foo/bar", "foo/bar"))
        assertTrue(hasCustomTag("#旅行/東京", "旅行"))
    }

    @Test
    fun hasCustomTag_rejectsSimilarNamesAndUnrelatedPaths() {
        assertFalse(hasCustomTag("#foobar", "foo"))
        assertFalse(hasCustomTag("#foobar/baz", "foo"))
        assertFalse(hasCustomTag("#foo/barista", "foo/bar"))
        assertFalse(hasCustomTag("#other/foo", "foo"))
        assertFalse(hasCustomTag("#foo", "foo/bar"))
        assertFalse(hasCustomTag("No tags here", "foo"))
    }

    @Test
    fun hasCustomTag_preservesCaseSensitiveMatching() {
        assertTrue(hasCustomTag("#Foo/bar", "Foo"))
        assertFalse(hasCustomTag("#Foo", "foo"))
        assertFalse(hasCustomTag("#Foo/bar", "foo"))
    }

    @Test
    fun hasCustomTag_excludesCode() {
        val markdown = """
            `#foo`

            ```kotlin
            val value = "#foo/bar"
            ```

                #foo/baz
        """.trimIndent()

        assertFalse(hasCustomTag(markdown, "foo"))
        assertTrue(hasCustomTag("$markdown\n\n#foo", "foo"))
    }

    @Test
    fun hasCustomTag_excludesLinksAndImages() {
        val markdown = """
            [#foo](https://example.com/#foo/bar)
            <https://example.com/#foo>
            https://example.com/#foo/baz
            ![#foo](https://example.com/image.png#foo)

            [docs][reference]

            [reference]: https://example.com/#foo
        """.trimIndent()

        assertFalse(hasCustomTag(markdown, "foo"))
        assertTrue(hasCustomTag("$markdown\n\n#foo/bar", "foo"))
    }

    @Test
    fun extractCustomTags_excludesTagsInsideInlineLinkDestination() {
        val markdown = """
            [link](https://example.com/path#fragment)
            #realTag
        """.trimIndent()

        val tags = extractCustomTags(markdown)

        assertEquals(setOf("realTag"), tags)
    }

    @Test
    fun extractCustomTags_excludesTagsInsideAutolink() {
        val markdown = """
            <https://example.com/path#fragment>
            #realTag
        """.trimIndent()

        val tags = extractCustomTags(markdown)

        assertEquals(setOf("realTag"), tags)
    }

    @Test
    fun extractCustomTags_excludesTagsInsideCode() {
        val markdown = """
            `#inlineCode`
            
            ```kotlin
            val value = "#fencedCode"
            ```
            
            #realTag
        """.trimIndent()

        val tags = extractCustomTags(markdown)

        assertEquals(setOf("realTag"), tags)
    }

    @Test
    fun extractCustomTags_excludesTagsInsideReferenceLinks() {
        val markdown = """
            [docs][memos]
            [memos]: https://example.com/path#fragment
            #realTag
        """.trimIndent()

        val tags = extractCustomTags(markdown)

        assertEquals(setOf("realTag"), tags)
    }

    @Test
    fun extractCustomTags_excludesHtmlEntitiesAndBlocks() {
        val markdown = """
            Line one&#10;Line two
            Windows&#13;&#10;break
            Hex&#x0A;newline
            Hash&#35;10

            | Col A | Col B |
            | --- | --- |
            | First&#10;Second | Value |

            <div>#inHtmlBlock</div>
            <span data-tag="#inAttr">text</span>

            #realTag
        """.trimIndent()

        assertEquals(setOf("realTag"), extractCustomTags(markdown))
        assertFalse(hasCustomTag(markdown, "10"))
    }

    @Test
    fun extractCustomTags_excludesMultiHashPrefixesAndGluedUrlFragments() {
        val markdown = """
            ##10
            ###10
            ## heading
            详见https://example.com/issues#10
            参考http://example.com/doc#section
            #realTag
        """.trimIndent()

        assertEquals(setOf("realTag"), extractCustomTags(markdown))
        assertFalse(hasCustomTag(markdown, "10"))
    }

    @Test
    fun extractCustomTags_rejectsInvalidSlashBoundariesAndTrimsInlineHtmlEntity() {
        val markdown = """
            #/book
            #book/
            #book//fiction
            #R&amp;D
            #valid/sub
        """.trimIndent()

        assertEquals(setOf("R", "valid/sub"), extractCustomTags(markdown))
        assertFalse(hasCustomTag(markdown, "book"))
    }
}

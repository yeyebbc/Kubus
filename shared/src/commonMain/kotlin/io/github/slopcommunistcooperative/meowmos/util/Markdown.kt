package io.github.slopcommunistcooperative.meowmos.util

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser
import org.intellij.markdown.parser.CancellationToken

private const val TAG_SEGMENT = """[\p{L}\p{M}\p{N}\p{S}_&\u200D+-]+"""
private val customTagPattern = Regex("""#($TAG_SEGMENT(?:/$TAG_SEGMENT)*)""")
private val htmlCharRefPattern = Regex("""&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});""")
private val customTagExcludedTypes = setOf(
    MarkdownElementTypes.CODE_BLOCK,
    MarkdownElementTypes.CODE_FENCE,
    MarkdownElementTypes.CODE_SPAN,
    MarkdownTokenTypes.CODE_LINE,
    MarkdownTokenTypes.CODE_FENCE_CONTENT,
    MarkdownElementTypes.HTML_BLOCK,
    MarkdownTokenTypes.HTML_TAG,
    MarkdownTokenTypes.HTML_BLOCK_CONTENT,
    MarkdownTokenTypes.ATX_HEADER,
    MarkdownElementTypes.LINK_DEFINITION,
    MarkdownElementTypes.INLINE_LINK,
    MarkdownElementTypes.FULL_REFERENCE_LINK,
    MarkdownElementTypes.SHORT_REFERENCE_LINK,
    MarkdownElementTypes.LINK_DESTINATION,
    MarkdownElementTypes.LINK_TEXT,
    MarkdownElementTypes.LINK_LABEL,
    MarkdownElementTypes.LINK_TITLE,
    MarkdownElementTypes.AUTOLINK,
    MarkdownElementTypes.IMAGE,
    MarkdownTokenTypes.URL,
    MarkdownTokenTypes.AUTOLINK,
    MarkdownTokenTypes.EMAIL_AUTOLINK,
    GFMTokenTypes.GFM_AUTOLINK
)

private fun isPrecededByUrlFragment(text: String, hashIndex: Int): Boolean {
    var tokenStart = hashIndex
    while (tokenStart > 0 && !text[tokenStart - 1].isWhitespace()) {
        tokenStart--
    }
    if (tokenStart >= hashIndex) return false
    val prefix = text.substring(tokenStart, hashIndex)
    return prefix.contains("http://", ignoreCase = true) ||
        prefix.contains("https://", ignoreCase = true)
}

fun findCustomTagMatches(text: String): Sequence<MatchResult> {
    return customTagPattern.findAll(text).filter { match ->
        val start = match.range.first
        var backslashCount = 0
        var index = start - 1
        while (index >= 0 && text[index] == '\\') {
            backslashCount++
            index--
        }
        if (backslashCount % 2 != 0) return@filter false

        if (start > 0 && text[start - 1] == '&' && htmlCharRefPattern.matchAt(text, start - 1) != null) {
            return@filter false
        }

        if (start > 0 && text[start - 1] == '#' && !match.groupValues[1].startsWith("\uFE0F\u20E3")) {
            return@filter false
        }

        if (isPrecededByUrlFragment(text, start)) {
            return@filter false
        }

        val afterMatch = match.range.last + 1
        if (afterMatch < text.length && text[afterMatch] == '/') {
            return@filter false
        }

        true
    }
}

fun getCustomTagName(matchResult: MatchResult): String {
    val raw = matchResult.groupValues[1]
    val entityIndex = raw.indexOf('&')
    if (entityIndex > 0) {
        val tail = raw.substring(entityIndex)
        if (tail.startsWith("&#") || Regex("""^&[A-Za-z][A-Za-z0-9]{0,31}$""").matches(tail)) {
            return raw.substring(0, entityIndex)
        }
    }
    return raw
}

fun isCustomTagSupportedNode(node: ASTNode): Boolean {
    return !hasAncestorOfType(node, customTagExcludedTypes)
}

fun hasAncestorOfType(node: ASTNode, types: Set<IElementType>): Boolean {
    var currentNode: ASTNode? = node
    while (currentNode != null) {
        if (currentNode.type in types) {
            return true
        }
        currentNode = currentNode.parent
    }
    return false
}

fun parseMarkdown(markdownText: CharSequence): ASTNode = MarkdownParser(
    GFMFlavourDescriptor(),
    cancellationToken = CancellationToken.NonCancellable,
).parse(MarkdownElementTypes.MARKDOWN_FILE, markdownText, parseInlines = true)

fun extractCustomTags(markdownText: String): Set<String> {
    if ('#' !in markdownText) return emptySet()
    val parsedTree = parseMarkdown(markdownText)
    val tags = HashSet<String>()

    findCustomTagMatches(markdownText).forEach { result ->
        val startPosition = result.range.first
        val node = parsedTree.findNodeAtPosition(startPosition)

        if (node != null && isCustomTagSupportedNode(node)) {
            tags.add(getCustomTagName(result))
        }
    }

    return tags
}

/** Matches a parsed tag or its descendants, preserving case-sensitive tag names. */
fun hasCustomTag(markdownText: String, tag: String): Boolean = extractCustomTags(markdownText).matchesTag(tag)

private fun Set<String>.matchesTag(tag: String) = any { it == tag || it.startsWith("$tag/") }

/** Parse one feed once, using the same Markdown and descendant rules as single-memo filters. */
class MemoTagIndex internal constructor(contents: Sequence<Pair<String, String>>) {
    constructor(contents: Map<String, String>) : this(contents.asSequence().map { it.toPair() })

    private class Node {
        val children = mutableMapOf<String, Node>()
        val ids = linkedSetOf<String>()
    }

    private val root = Node()
    val tags: List<String>

    init {
        val explicit = linkedSetOf<String>()
        for ((id, text) in contents) {
            for (tag in extractCustomTags(text)) {
                explicit.add(tag)
                // Ancestors match descendants but only explicit tags belong in the picker.
                var node = root
                for (part in tag.split('/')) {
                    node = node.children.getOrPut(part) { Node() }
                    node.ids.add(id)
                }
            }
        }
        tags = explicit.toList()
    }

    fun matchingIds(tag: String): Set<String> {
        var node = root
        for (part in tag.split('/')) node = node.children[part] ?: return emptySet()
        return node.ids
    }
}

fun ASTNode.findNodeAtPosition(position: Int): ASTNode? {
    if (position in startOffset until endOffset) {
        for (child in children) {
            val childNode = child.findNodeAtPosition(position)
            if (childNode != null) {
                return childNode
            }
        }
        return this
    }
    return null
}

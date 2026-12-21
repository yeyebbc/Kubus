package io.github.slopcommunistcooperative.meowmos.util

import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/** Offsets index the original UTF-16 source, even when the displayed text is a preview. */
data class MarkdownSection(
    val text: String,
    val taskOffset: Int = -1,
    val checked: Boolean = false,
    val indent: Int = 0,
)

object MarkdownChecklist {
    private fun markers(source: String): List<Int> = buildList {
        fun visit(node: ASTNode) {
            if (node.type == GFMTokenTypes.CHECK_BOX) {
                val start = source.indexOf('[', node.startOffset)
                if (start in node.startOffset until node.endOffset && source.getOrNull(start + 2) == ']') {
                    add(start)
                }
            } else {
                node.children.forEach(::visit)
            }
        }
        visit(parseMarkdown(source))
    }

    fun sections(source: String): List<MarkdownSection> {
        val offsets = if ('[' in source) markers(source) else emptyList()
        if (offsets.isEmpty()) return listOf(MarkdownSection(source))
        return buildList {
            var cursor = 0
            fun appendBody(end: Int) {
                val body = source.substring(cursor, end).trim('\r', '\n')
                if (body.isNotBlank()) add(MarkdownSection(body))
            }
            for (offset in offsets) {
                val start = source.lastIndexOf('\n', offset) + 1
                val end = source.indexOf('\n', offset).let { if (it == -1) source.length else it }
                appendBody(start)
                val prefix = source.substring(start, offset)
                add(MarkdownSection(
                    text = source.substring(offset + 3, end).trimStart().trimEnd('\r'),
                    taskOffset = offset,
                    checked = source[offset + 1] != ' ',
                    indent = prefix.takeWhile { it == ' ' || it == '\t' || it == '>' }.length,
                ))
                cursor = end
            }
            appendBody(source.length)
        }
    }

    fun toggle(source: String, offset: Int): String? {
        if (offset !in markers(source)) return null
        return source.replaceRange(offset + 1, offset + 2, if (source[offset + 1] == ' ') "x" else " ")
    }
}

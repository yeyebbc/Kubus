package io.github.slopcommunistcooperative.meowmos.util

/** Source offsets and selection lengths use UTF-16, as do UIKit and Kotlin strings. */
data class MarkdownEdit(
    val start: Int,
    val length: Int,
    val replacement: String,
    val caret: Int = start + replacement.length,
    val selectionLength: Int = 0,
)

enum class MarkdownCommand(val prefix: String = "", val suffix: String = "") {
    HEADING_ONE("# "), HEADING_TWO("## "), HEADING_THREE("### "),
    BULLET("- "), NUMBERED("1. "), CHECKLIST("- [ ] "), QUOTE("> "),
    BOLD("**", "**"), ITALIC("*", "*"), STRIKE("~~", "~~"), CODE("`", "`"),
    LINK, TABLE, CODE_BLOCK, INDENT, OUTDENT,
}

object MarkdownEditing {
    private val linePrefix = Regex("""^([ \t]*)(#{1,6} |(?:> ?)+|(?:[-+*]|\d{1,9}[.)]) +(?:\[[ xX]\] +)?)""")
    private val list = Regex("""^([ \t]*(?:> ?)*)([-+*]|\d{1,9}[.)]) +(\[[ xX]\] +)?""")
    private val fence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")

    private fun inFence(source: String, until: Int): Boolean {
        var open: String? = null
        for (line in source.substring(0, until).lineSequence()) {
            val match = fence.matchEntire(line) ?: continue
            val delimiter = match.groupValues[1]
            val current = open
            if (current == null) open = delimiter
            else if (delimiter.startsWith(current) && match.groupValues[2].isBlank()) open = null
        }
        return open != null
    }

    fun newline(source: String, start: Int, end: Int): MarkdownEdit? {
        val lineStart = source.lastIndexOf('\n', start - 1) + 1
        val before = source.substring(lineStart, start)
        val after = source.substring(end, source.indexOf('\n', end).let { if (it < 0) source.length else it })
        val opening = fence.matchEntire(before)
        if (opening != null && after.isBlank() && !inFence(source, lineStart)) {
            val delimiter = opening.groupValues[1]
            if (source.lineSequence().drop(source.take(start).count { it == '\n' } + 1)
                    .none { it.trimStart().startsWith(delimiter) }) {
                return MarkdownEdit(start, end - start, "\n\n$delimiter", start + 1)
            }
            return null
        }
        val match = list.find(before)
        val quote = if (match == null) linePrefix.find(before)?.takeIf { it.groupValues[2].startsWith('>') } else null
        val prefix = match ?: quote ?: return null
        if (inFence(source, lineStart)) return null
        if (before.drop(prefix.value.length).isBlank() && after.isBlank()) {
            val indent = prefix.groupValues[1]
            val keep = if (match != null && '>' in indent) indent else ""
            return MarkdownEdit(lineStart, end - lineStart + after.length, keep)
        }
        if (match == null) return MarkdownEdit(start, end - start, "\n" + prefix.value)
        val (indent, marker, task) = match.destructured
        val number = marker.dropLast(1).toIntOrNull()
        val next = if (number == null) marker else (number + 1).toString() + marker.last()
        val checkbox = if (task.isEmpty()) "" else "[ ] "
        return MarkdownEdit(start, end - start, "\n$indent$next $checkbox")
    }

    fun backspace(source: String, caret: Int): MarkdownEdit? {
        val start = source.lastIndexOf('\n', caret - 1) + 1
        val prefix = source.substring(start, caret)
        if (!linePrefix.matches(prefix) || inFence(source, start)) return null
        return MarkdownEdit(start, prefix.length, prefix.takeWhile { it == ' ' || it == '\t' })
    }

    fun format(source: String, start: Int, end: Int, command: MarkdownCommand): MarkdownEdit {
        val selected = source.substring(start, end)
        val prefix = command.prefix
        val suffix = command.suffix
        if (suffix.isNotEmpty()) {
            val left = start - prefix.length
            if (left >= 0 && source.startsWith(prefix, left) && source.startsWith(suffix, end)) {
                return MarkdownEdit(left, end + suffix.length - left, selected, left, selected.length)
            }
            return MarkdownEdit(start, selected.length, prefix + selected + suffix, start + prefix.length, selected.length)
        }
        if (command == MarkdownCommand.LINK) {
            val url = selected.startsWith("https://") || selected.startsWith("http://")
            val text = if (url) "[]($selected)" else "[$selected]()"
            return MarkdownEdit(start, selected.length, text, start + if (selected.isEmpty() || url) 1 else text.length - 1)
        }
        if (command == MarkdownCommand.TABLE || command == MarkdownCommand.CODE_BLOCK) {
            val lead = if (start > 0 && source[start - 1] != '\n') "\n\n" else ""
            val trail = if (end < source.length && source[end] != '\n') "\n\n" else ""
            val block = if (command == MarkdownCommand.TABLE) "| $selected |  |\n| --- | --- |\n|  |  |"
                        else "```\n$selected\n```"
            val caret = start + lead.length + if (command == MarkdownCommand.TABLE) 2 else 4
            return MarkdownEdit(start, selected.length, lead + block + trail, caret, selected.length)
        }

        val first = source.lastIndexOf('\n', start - 1) + 1
        val last = if (end > start && source[end - 1] == '\n') end - 1
                   else source.indexOf('\n', end).let { if (it < 0) source.length else it }
        val lines = source.substring(first, last).split('\n')
        val remove = prefix.isNotEmpty() && lines.all {
            val marker = linePrefix.find(it)?.groupValues?.get(2) ?: return@all false
            when (command) {
                MarkdownCommand.NUMBERED -> marker.first().isDigit()
                MarkdownCommand.CHECKLIST -> '[' in marker
                else -> marker == prefix
            }
        }
        val replacement = lines.mapIndexed { index, line ->
            val indent = line.takeWhile { it == ' ' || it == '\t' }
            when (command) {
                MarkdownCommand.INDENT -> "  $line"
                MarkdownCommand.OUTDENT -> line.removePrefix(if (line.startsWith("  ")) "  " else indent.take(1))
                else -> {
                    val content = linePrefix.replaceFirst(line, "").trimStart(' ', '\t')
                    val marker = when {
                        remove -> ""
                        command == MarkdownCommand.NUMBERED -> "${index + 1}. "
                        else -> prefix
                    }
                    indent + marker + content
                }
            }
        }.joinToString("\n")
        if (end > start) return MarkdownEdit(first, last - first, replacement, first, replacement.length)
        val caret = (start + replacement.length - (last - first)).coerceAtLeast(first)
        return MarkdownEdit(first, last - first, replacement, caret)
    }
}

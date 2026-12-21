package io.github.slopcommunistcooperative.meowmos.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MarkdownEditingTest {
    private fun String.edited(edit: MarkdownEdit) = replaceRange(edit.start, edit.start + edit.length, edit.replacement)
    private fun enter(s: String) = s.edited(MarkdownEditing.newline(s, s.length, s.length)!!)

    @Test fun continuesListsAndExitsAnEmptyItem() {
        assertEquals("  * [X] 🍎\n  * [ ] ", enter("  * [X] 🍎"))
        assertEquals("> 9) 完成\n> 10) ", enter("> 9) 完成"))
        assertEquals("9. item\n10. ", enter("9. item"))
        assertEquals("> quote\n> ", enter("> quote"))
        assertEquals("> ", enter("> - [ ] "))
        assertEquals("- done\n", enter("- done\n- "))
        assertEquals("", enter("  - [ ] "))
        assertNull(MarkdownEditing.newline("plain", 5, 5))
    }

    @Test fun splitsMidLineAndPreservesSelectionBoundaries() {
        val s = "- 🍎 and 梨"
        val edit = MarkdownEditing.newline(s, 4, 9)!!
        assertEquals("- 🍎\n- 梨", s.edited(edit))
        assertEquals(7, edit.caret)
        assertEquals("  text", "  - [x] text".edited(MarkdownEditing.backspace("  - [x] text", 8)!!))
        assertNull(MarkdownEditing.backspace("  - text", 8))
    }

    @Test fun codeFencesDoNotContinueListsOrDoubleClose() {
        val open = "```swift"
        val edit = MarkdownEditing.newline(open, open.length, open.length)!!
        assertEquals("```swift\n\n```", open.edited(edit))
        assertEquals(open.length + 1, edit.caret)
        assertNull(MarkdownEditing.newline("```\n```", 3, 3))
        val code = "~~~\n- item"
        assertNull(MarkdownEditing.newline(code, code.length, code.length))
        assertNull(MarkdownEditing.backspace(code, 6))
        assertEquals("$code\n~~~\n- item\n- ", enter("$code\n~~~\n- item"))
    }

    @Test fun formatsMultipleLinesWithoutConsumingTheNextLine() {
        val source = "A\n  B\nC"
        val edit = MarkdownEditing.format(source, 0, 6, MarkdownCommand.NUMBERED)
        val numbered = source.edited(edit)
        assertEquals("1. A\n  2. B\nC", numbered)
        val check = MarkdownEditing.format(numbered, 0, edit.selectionLength, MarkdownCommand.CHECKLIST)
        assertEquals("- [ ] A\n  - [ ] B\nC", numbered.edited(check))
        assertEquals(source, numbered.edited(MarkdownEditing.format(numbered, 0, edit.selectionLength, MarkdownCommand.NUMBERED)))
    }

    @Test fun keepsSelectionAndTogglesFormatting() {
        val s = "😀字"
        val bold = MarkdownEditing.format(s, 0, s.length, MarkdownCommand.BOLD)
        val text = s.edited(bold)
        assertEquals("**😀字**", text)
        assertEquals(2, bold.caret)
        assertEquals(3, bold.selectionLength)
        assertEquals(s, text.edited(MarkdownEditing.format(text, 2, 5, MarkdownCommand.BOLD)))
        val link = MarkdownEditing.format(s, 0, 3, MarkdownCommand.LINK)
        assertEquals("[😀字]()", s.edited(link))
        assertEquals(6, link.caret)
        val code = MarkdownEditing.format(s, 3, 3, MarkdownCommand.CODE_BLOCK)
        assertEquals("😀字\n\n```\n\n```", s.edited(code))
        assertEquals(9, code.caret)
    }
}

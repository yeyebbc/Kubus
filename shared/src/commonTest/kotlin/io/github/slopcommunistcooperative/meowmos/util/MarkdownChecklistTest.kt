package io.github.slopcommunistcooperative.meowmos.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MarkdownChecklistTest {
    @Test fun previewOnlyChangesTheSelectedTaskInTheFullMemo() {
        val source = "## 🍎 今日\r\n\r\n- [ ] 相同\r\n- [X] 相同\r\n\r\n" + "尾".repeat(500)
        val preview = extractPreviewContent(source).first
        val sections = MarkdownChecklist.sections(preview)
        val tasks = sections.filter { it.taskOffset >= 0 }
        assertEquals(listOf(false, true), tasks.map { it.checked })
        assertEquals(listOf("相同", "相同"), tasks.map { it.text })
        assertEquals(source.replace("[X]", "[ ]"), MarkdownChecklist.toggle(source, tasks.last().taskOffset))
        assertEquals(source.replaceFirst("[ ]", "[x]"), MarkdownChecklist.toggle(source, tasks.first().taskOffset))
    }

    @Test fun nestedTasksIgnoreLiteralExamplesAndInvalidOffsets() {
        val source = "~~~md\n- [ ] code\n~~~\n\n* [x] parent\n  - [ ] child\n\nplain [ ] text"
        val tasks = MarkdownChecklist.sections(source).filter { it.taskOffset >= 0 }
        assertEquals(listOf("parent", "child"), tasks.map { it.text })
        assertEquals(2, tasks.last().indent)
        assertNull(MarkdownChecklist.toggle(source, source.indexOf("[ ]")))
        assertNull(MarkdownChecklist.toggle(source, source.lastIndexOf("[ ]")))
        assertNull(MarkdownChecklist.toggle(source, -1))
    }
}

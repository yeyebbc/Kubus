package io.github.slopcommunistcooperative.meowmos.viewmodel

import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

class MemoEditTest {
    private val opened = MemoEntity(
        identifier = "a", accountKey = "k", content = "base", date = Instant.fromEpochSeconds(0),
        visibility = MemoVisibility.PUBLIC, pinned = false, location = MemoLocation("Home", 1.0, 2.0), space = "spaces/a",
    )
    private val base = MemoEditBase(opened)

    private fun plan(current: MemoEntity, content: String = "base", visibility: MemoVisibility = MemoVisibility.PUBLIC, space: String? = null) =
        planMemoEdit(base, current, content, visibility, opened.location, space)

    @Test fun textChangedOnBothSidesNeedsACopy() {
        assertNull(plan(opened.copy(content = "pulled"), content = "typed"))
    }

    @Test fun untouchedFieldsKeepWhatASyncPulled() {
        val pulled = opened.copy(content = "pulled", visibility = MemoVisibility.PRIVATE, location = null, space = null)
        assertTrue(requireNotNull(plan(pulled, space = "spaces/a")).isEmpty)
        val edit = requireNotNull(plan(opened.copy(visibility = MemoVisibility.PRIVATE), content = "typed"))
        assertEquals("typed", edit.content)
        assertNull(edit.visibility)
    }

    @Test fun deliberateChangesAreWritten() {
        val edit = requireNotNull(plan(opened, visibility = MemoVisibility.PRIVATE, space = ""))
        assertNull(edit.content)
        assertEquals(MemoVisibility.PRIVATE, edit.visibility)
        assertEquals("", edit.space)
    }

    @Test fun sameTextOnBothSidesIsNotAConflict() {
        assertTrue(requireNotNull(plan(opened.copy(content = "same"), content = "same")).isEmpty)
    }

    @Test fun baseSurvivesSavedState() {
        assertEquals(base, Json.decodeFromString<MemoEditBase>(Json.encodeToString(base)))
    }

    @Test fun checkboxHandlesBothCasesAndRejectsStaleOffsets() {
        val text = "- [X] one\n- [ ] two"
        assertEquals("- [ ] one\n- [ ] two", setCheckbox(text, 2, 5, checked = false))
        assertEquals("- [X] one\n- [x] two", setCheckbox(text, 12, 15, checked = true))
        assertNull(setCheckbox(text, 6, 9, checked = true))
        assertNull(setCheckbox("short", 12, 15, checked = true))
    }
}

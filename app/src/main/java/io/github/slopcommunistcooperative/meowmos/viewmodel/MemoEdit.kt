package io.github.slopcommunistcooperative.meowmos.viewmodel

import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocation
import io.github.slopcommunistcooperative.meowmos.data.model.MemoLocationChange
import io.github.slopcommunistcooperative.meowmos.data.model.MemoVisibility
import kotlinx.serialization.Serializable

/**
 * What the editor last loaded or saved, to tell the user's changes from ones pulled by a sync.
 * Kept in saved instance state, so the text is stored as a hash.
 */
@Serializable
internal data class MemoEditBase(
    val identifier: String,
    val contentHash: Int,
    val visibility: MemoVisibility,
    val location: MemoLocation?,
    val space: String?,
) {
    constructor(memo: MemoEntity) : this(
        memo.identifier, memo.content.hashCode(), memo.visibility, memo.location, memo.space?.ifEmpty { null },
    )
}

/** Null fields were not changed by the user and must keep their stored value. */
internal data class MemoEdit(
    val content: String?,
    val visibility: MemoVisibility?,
    val location: MemoLocationChange?,
    val space: String?,
) {
    val isEmpty get() = content == null && visibility == null && location == null && space == null
}

/** Null when both the user and a sync changed the text, so neither version may replace the other. */
internal fun planMemoEdit(
    base: MemoEditBase,
    current: MemoEntity,
    content: String,
    visibility: MemoVisibility,
    location: MemoLocation?,
    space: String?,
): MemoEdit? {
    val contentEdited = content.hashCode() != base.contentHash && content != current.content
    if (contentEdited && current.content.hashCode() != base.contentHash) return null
    return MemoEdit(
        content = content.takeIf { contentEdited },
        visibility = visibility.takeIf { it != base.visibility },
        location = if (location != base.location) MemoLocationChange(location) else null,
        // An empty name takes the memo out of its space.
        space = space?.takeIf { it.ifEmpty { null } != base.space },
    )
}

/** Null when the offsets no longer point at a checkbox. */
internal fun setCheckbox(content: String, start: Int, end: Int, checked: Boolean): String? {
    val bracket = content.indexOf('[', start)
    if (bracket !in start until end || content.getOrNull(bracket + 2) != ']') return null
    return content.replaceRange(bracket + 1, bracket + 2, if (checked) "x" else " ")
}

/** What a Space memo looked like when its editor was opened. */
@Serializable
internal data class SpaceEditBase(
    val content: String,
    val visibility: MemoVisibility,
    val pinned: Boolean,
    val space: String,
    val location: MemoLocation?,
) {
    constructor(memo: SpaceMemoEntity) : this(memo.content, memo.visibility, memo.pinned, memo.space, memo.location)

    fun applyTo(memo: SpaceMemoEntity) =
        memo.copy(content = content, visibility = visibility, pinned = pinned, space = space, location = location)
}

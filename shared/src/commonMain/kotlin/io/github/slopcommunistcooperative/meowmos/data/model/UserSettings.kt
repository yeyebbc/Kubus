package io.github.slopcommunistcooperative.meowmos.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class MemoEditGesture {
    NONE,
    SINGLE,
    DOUBLE,
    LONG,
}

@Serializable
data class HomeFeedSelection(
    val kind: String = KIND_PERSONAL,
    val spaceName: String? = null,
) {
    companion object {
        const val KIND_PERSONAL = "personal"
        const val KIND_FAMILY = "family"
        const val KIND_SPACE = "space"

        val Personal = HomeFeedSelection(kind = KIND_PERSONAL)
        val Family = HomeFeedSelection(kind = KIND_FAMILY)
        fun space(name: String) = HomeFeedSelection(kind = KIND_SPACE, spaceName = name)
    }
}

data class ResolvedHomeFeed(
    val selectedSpace: MemoSpace?,
    val familyScope: Boolean,
    val staleSpaceConfirmedRemoved: Boolean = false,
) {
    val fallbackSelection: HomeFeedSelection
        get() = selectedSpace?.let { HomeFeedSelection.space(it.name) } ?: HomeFeedSelection.Personal
}

/**
 * Resolves the active home feed scope from persisted [selection], [availableSpaces], and
 * [lastMemoSpace]. When [spacesConfirmedFromServer] is false (offline or initial cache), a
 * remembered Space is preserved even if it is not yet in [availableSpaces] rather than silently
 * resetting the user to Personal.
 */
fun resolveHomeFeed(
    remoteAccount: Boolean,
    availableSpaces: List<MemoSpace>,
    selection: HomeFeedSelection?,
    lastMemoSpace: MemoSpace?,
    spacesConfirmedFromServer: Boolean,
): ResolvedHomeFeed {
    if (!remoteAccount) {
        return ResolvedHomeFeed(selectedSpace = null, familyScope = false)
    }

    if (availableSpaces.isEmpty()) {
        return when (selection?.kind) {
            HomeFeedSelection.KIND_PERSONAL -> ResolvedHomeFeed(selectedSpace = null, familyScope = false)
            HomeFeedSelection.KIND_FAMILY -> ResolvedHomeFeed(selectedSpace = null, familyScope = true)
            HomeFeedSelection.KIND_SPACE -> {
                if (spacesConfirmedFromServer) {
                    ResolvedHomeFeed(selectedSpace = null, familyScope = false, staleSpaceConfirmedRemoved = true)
                } else {
                    // Offline or before first refresh: keep placeholder Space so Room cache can still load.
                    val placeholder = selection.spaceName?.takeIf { it.isNotBlank() }?.let { name ->
                        lastMemoSpace?.takeIf { it.name == name } ?: MemoSpace(name, "")
                    }
                    ResolvedHomeFeed(selectedSpace = placeholder, familyScope = placeholder != null)
                }
            }
            else -> ResolvedHomeFeed(selectedSpace = null, familyScope = true)
        }
    }

    return when (selection?.kind) {
        HomeFeedSelection.KIND_PERSONAL -> ResolvedHomeFeed(selectedSpace = null, familyScope = false)
        HomeFeedSelection.KIND_SPACE -> {
            val match = selection.spaceName?.let { name -> availableSpaces.firstOrNull { it.name == name } }
            when {
                match != null -> ResolvedHomeFeed(selectedSpace = match, familyScope = true)
                !spacesConfirmedFromServer && !selection.spaceName.isNullOrBlank() -> ResolvedHomeFeed(
                    selectedSpace = lastMemoSpace?.takeIf { it.name == selection.spaceName } ?: MemoSpace(selection.spaceName, ""),
                    familyScope = true,
                )
                else -> {
                    val fallback = availableSpaces.firstOrNull()
                    ResolvedHomeFeed(
                        selectedSpace = fallback,
                        familyScope = fallback != null,
                        staleSpaceConfirmedRemoved = true,
                    )
                }
            }
        }
        HomeFeedSelection.KIND_FAMILY -> {
            val preferred = lastMemoSpace?.name?.let { name -> availableSpaces.firstOrNull { it.name == name } }
                ?: availableSpaces.firstOrNull()
            ResolvedHomeFeed(selectedSpace = preferred, familyScope = preferred != null)
        }
        else -> {
            val preferred = lastMemoSpace?.name?.let { name -> availableSpaces.firstOrNull { it.name == name } }
                ?: availableSpaces.firstOrNull()
            ResolvedHomeFeed(selectedSpace = preferred, familyScope = preferred != null)
        }
    }
}

@Serializable
data class UserSettings(
    val draft: String = "",
    val acceptedUnsupportedSyncVersions: List<String> = emptyList(),
    val editGesture: MemoEditGesture = MemoEditGesture.NONE,
    val autosave: Boolean = false,
    val draftLocation: MemoLocation? = null,
    val searchIncludesArchived: Boolean = false,
    val lastMemoSpace: MemoSpace? = null,
    val lastCommentVisibility: MemoVisibility? = null,
    val cachedMemoSpaces: List<MemoSpace>? = null,
    val lastHomeFeed: HomeFeedSelection? = null,
    val lastSyncedAtMillis: Long? = null,
)

fun UserSettings.commentVisibilityFor(parent: MemoVisibility, inSpace: Boolean): MemoVisibility {
    val parentAudience = if (parent == MemoVisibility.SPACE && !inSpace) MemoVisibility.PRIVATE else parent
    return when (lastCommentVisibility) {
        null -> parentAudience
        MemoVisibility.PRIVATE -> MemoVisibility.PRIVATE
        MemoVisibility.PROTECTED -> if (parent == MemoVisibility.PUBLIC) MemoVisibility.PROTECTED else parentAudience
        MemoVisibility.PUBLIC -> parentAudience
        MemoVisibility.SPACE -> if (inSpace && parent != MemoVisibility.PRIVATE) MemoVisibility.SPACE else MemoVisibility.PRIVATE
    }
}

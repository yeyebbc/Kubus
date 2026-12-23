package io.github.slopcommunistcooperative.meowmos.data.model

import kotlinx.serialization.Serializable

@Serializable
data class Settings(
    val usersList: List<UserData> = emptyList(),
    val currentUser: String = "",
    val appLockEnabled: Boolean = false,
    val widgetNotesWithAppLock: Boolean = false,
    val dynamicColorEnabled: Boolean = false,
    val pendingAccountRemovals: Set<String> = emptySet(),
) {
    /** Widgets are readable without unlocking, so with app lock on they show notes only if asked to. */
    val hidesWidgetNotes: Boolean get() = appLockEnabled && !widgetNotesWithAppLock
}

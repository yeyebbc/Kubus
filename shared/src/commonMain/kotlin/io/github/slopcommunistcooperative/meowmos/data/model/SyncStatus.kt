package io.github.slopcommunistcooperative.meowmos.data.model

data class SyncStatus(
    val syncing: Boolean = false,
    /** While [syncing]: the server has been read and local changes are being sent. */
    val uploading: Boolean = false,
    val unsyncedCount: Int = 0,
    val errorMessage: String? = null
)

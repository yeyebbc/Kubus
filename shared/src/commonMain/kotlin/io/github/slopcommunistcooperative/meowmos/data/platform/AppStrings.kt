package io.github.slopcommunistcooperative.meowmos.data.platform

import io.github.slopcommunistcooperative.meowmos.data.constant.MemosVersionSupport

interface AppStrings {
    val invalidAccessToken: String
    val accessTokenInvalidRelogin: String
    val invalidServer: String
    val memosLoginVersionHigherWarning: String
    val memosSyncVersionHigherWarning: String
    val memoNotFound: String
    val memoEditForbidden: String get() = "You cannot edit this memo."
    val memoChanged: String get() = "This memo changed. Reopen it before saving."
    val unsupportedComments: String get() = "Comments aren’t available for this Memos version."
    val invalidCommentParent: String get() = "Couldn’t identify the memo. Reopen it and try again."
    val invalidParameter: String get() = "Invalid request. Check the memo and try again."
    val spaceCacheUnavailable: String get() = "Space cache unavailable"
    val resourceNotFound: String
    val invalidDownloadedFile: String
    val downloadedFileNotExist: String
    val syncPartialFailures: String
    val syncMemoFailed: String
    val syncResourceFailed: String
    val syncDeleteResourceFailed: String
    val attachmentUploadFailed: String
    val transferLocalAccountOnly: String
    val localBackupReadWriteFailed: String
    val accountCleanupPending: String get() = "Couldn’t finish removing the previous account data. Try signing in again later."

    fun memosSupportedVersions(
        v0Min: String = MemosVersionSupport.MEMOS_V0_MIN_VERSION_NAME,
        v1Min: String = MemosVersionSupport.MEMOS_V1_MIN_VERSION_NAME,
        maxRange: String = "${MemosVersionSupport.MEMOS_V1_MAX_VERSION_NAME} / ${MemosVersionSupport.MEMOS_CALVER_MAX_VERSION_NAME}",
    ): String

    fun missingAttachmentFile(filename: String): String
}

object DefaultAppStrings : AppStrings {
    override val invalidAccessToken: String = "Invalid Access Token"
    override val accessTokenInvalidRelogin: String =
        "Your access token is invalid, please create a never expire access token and login again."
    override val invalidServer: String = "Invalid server."
    override val memosLoginVersionHigherWarning: String =
        "Your Memos version is higher than the versions supported by Kubus. Compatibility issues may happen. Check the Kubus website before continuing."
    override val memosSyncVersionHigherWarning: String =
        "Your Memos version is higher than the versions supported by Kubus. Force sync may corrupt unsynced data. Check the Kubus website before continuing."
    override val memoNotFound: String = "Memo not found"
    override val resourceNotFound: String = "Resource not found"
    override val invalidDownloadedFile: String = "Invalid downloaded file"
    override val downloadedFileNotExist: String = "Downloaded file does not exist"
    override val syncPartialFailures: String = "Sync finished with partial failures"
    override val syncMemoFailed: String = "Failed to sync memo"
    override val syncResourceFailed: String = "Failed to sync resource"
    override val syncDeleteResourceFailed: String = "Failed to delete resource on server"
    override val attachmentUploadFailed: String = "Failed to upload one or more attachments during sync"
    override val transferLocalAccountOnly: String = "Transfer is available for local account only"
    override val localBackupReadWriteFailed: String = "Unable to read or write local backup"

    override fun memosSupportedVersions(v0Min: String, v1Min: String, maxRange: String): String {
        return "Kubus only supports Memos $v0Min and Memos $v1Min to $maxRange."
    }

    override fun missingAttachmentFile(filename: String): String {
        return "Missing attachment file: $filename"
    }
}

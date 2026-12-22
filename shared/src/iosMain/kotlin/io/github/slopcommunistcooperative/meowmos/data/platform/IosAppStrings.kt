package io.github.slopcommunistcooperative.meowmos.data.platform

import platform.Foundation.NSBundle

internal fun localized(key: String): String =
    NSBundle.mainBundle.localizedStringForKey(key, value = key, table = null)

object IosAppStrings : AppStrings {
    override val invalidAccessToken = localized(DefaultAppStrings.invalidAccessToken)
    override val accessTokenInvalidRelogin = localized(DefaultAppStrings.accessTokenInvalidRelogin)
    override val invalidServer = localized(DefaultAppStrings.invalidServer)
    override val memosLoginVersionHigherWarning = localized(DefaultAppStrings.memosLoginVersionHigherWarning)
    override val memosSyncVersionHigherWarning = localized(DefaultAppStrings.memosSyncVersionHigherWarning)
    override val memoNotFound = localized(DefaultAppStrings.memoNotFound)
    override val memoEditForbidden = localized(DefaultAppStrings.memoEditForbidden) + " (403)"
    override val memoChanged = localized(DefaultAppStrings.memoChanged) + " (409)"
    override val unsupportedComments = localized(DefaultAppStrings.unsupportedComments)
    override val invalidCommentParent = localized(DefaultAppStrings.invalidCommentParent)
    override val invalidParameter = localized(DefaultAppStrings.invalidParameter)
    override val spaceCacheUnavailable = localized(DefaultAppStrings.spaceCacheUnavailable)
    override val resourceNotFound = localized(DefaultAppStrings.resourceNotFound)
    override val invalidDownloadedFile = localized(DefaultAppStrings.invalidDownloadedFile)
    override val downloadedFileNotExist = localized(DefaultAppStrings.downloadedFileNotExist)
    override val syncPartialFailures = localized(DefaultAppStrings.syncPartialFailures)
    override val syncMemoFailed = localized(DefaultAppStrings.syncMemoFailed)
    override val syncResourceFailed = localized(DefaultAppStrings.syncResourceFailed)
    override val syncDeleteResourceFailed = localized(DefaultAppStrings.syncDeleteResourceFailed)
    override val attachmentUploadFailed = localized(DefaultAppStrings.attachmentUploadFailed)
    override val transferLocalAccountOnly = localized(DefaultAppStrings.transferLocalAccountOnly)
    override val localBackupReadWriteFailed = localized(DefaultAppStrings.localBackupReadWriteFailed)
    override val accountCleanupPending = localized(DefaultAppStrings.accountCleanupPending)

    override fun memosSupportedVersions(v0Min: String, v1Min: String, maxRange: String): String =
        localized("Kubus only supports Memos {v0} and Memos {v1} to {max}.")
            .replace("{v0}", v0Min).replace("{v1}", v1Min).replace("{max}", maxRange)

    override fun missingAttachmentFile(filename: String): String =
        localized("Missing attachment file: {filename}").replace("{filename}", filename)
}

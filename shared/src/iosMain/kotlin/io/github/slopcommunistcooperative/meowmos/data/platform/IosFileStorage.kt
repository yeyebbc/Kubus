package io.github.slopcommunistcooperative.meowmos.data.platform

import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.util.AttachmentFilename
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.NSDataWritingFileProtectionComplete
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalEncodingApi::class)
class IosFileStorage(
    private val baseDirectoryPath: String = defaultAppSupportDirectory(),
) : PlatformFileStorage {
    private val fileManager = NSFileManager.defaultManager

    private fun accountDirPath(accountKey: String): String {
        val encoded = Base64.UrlSafe.encode(accountKey.encodeToByteArray()).trimEnd('=')
        return "$baseDirectoryPath/resources/$encoded"
    }

    private fun ensureAccountDir(accountKey: String): String {
        val dir = accountDirPath(accountKey)
        fileManager.createDirectoryAtPath(
            path = dir,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )
        return dir
    }

    private fun resolvePath(uri: PlatformUri): String? {
        val raw = uri.value
        return if (raw.startsWith("file:")) {
            NSURL.URLWithString(raw)?.path
        } else {
            raw
        }
    }

    override fun saveBytes(accountKey: String, content: ByteArray, filename: String): PlatformUri {
        val safeFilename = AttachmentFilename.storageName(filename)
        val destPath = "${ensureAccountDir(accountKey)}/$safeFilename"
        val nsData = content.toNSData()
        val options = NSDataWritingAtomic or NSDataWritingFileProtectionComplete
        check(nsData.writeToFile(destPath, options = options, error = null)) { localized("Could not save attachment.") }
        return PlatformUri(NSURL.fileURLWithPath(destPath).absoluteString ?: "file://$destPath")
    }

    override fun saveFromUri(accountKey: String, sourceUri: PlatformUri, filename: String): PlatformUri {
        val bytes = readBytes(sourceUri)
            ?: throw IllegalArgumentException(localized("Could not read attachment."))
        return saveBytes(accountKey, bytes, filename)
    }

    override fun deleteFile(uri: PlatformUri) {
        val path = resolvePath(uri) ?: return
        if (fileManager.fileExistsAtPath(path)) {
            check(fileManager.removeItemAtPath(path, error = null)) { localized("Could not remove attachment.") }
        }
    }

    override fun deleteAccountFiles(accountKey: String) {
        val drafts = checkNotNull(baseDirectoryPath.toPath().parent) / "MemoDrafts" / draftDirectoryName(accountKey)
        val removedDrafts = runCatching { FileSystem.SYSTEM.deleteRecursively(drafts) }
        FileSystem.SYSTEM.deleteRecursively(accountDirPath(accountKey).toPath())
        removedDrafts.getOrThrow()
    }

    override fun fileExists(uri: PlatformUri): Boolean {
        val path = resolvePath(uri) ?: return false
        return fileManager.fileExistsAtPath(path)
    }

    override fun fileLength(uri: PlatformUri): Long? {
        val path = resolvePath(uri) ?: return null
        val attrs = fileManager.attributesOfItemAtPath(path, error = null) ?: return null
        return (attrs[NSFileSize] as? NSNumber)?.longLongValue
    }

    override fun readBytes(uri: PlatformUri): ByteArray? {
        val path = resolvePath(uri) ?: return null
        val data = NSData.dataWithContentsOfFile(path) ?: return null
        return data.toByteArray()
    }

    companion object {
        // Match the existing Swift draft directory, including drafts created before this cleanup path.
        fun draftDirectoryName(accountKey: String): String = accountKey.encodeUtf8().sha256().hex()

        fun defaultAppSupportDirectory(): String {
            val url = NSFileManager.defaultManager.URLForDirectory(
                directory = NSApplicationSupportDirectory,
                inDomain = NSUserDomainMask,
                appropriateForURL = null,
                create = true,
                error = null,
            )
            val base = requireNotNull(url?.path) { localized("Couldn’t open app storage.") }
            val kubusDir = "$base/Kubus"
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = kubusDir,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
            return kubusDir
        }
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    val result = ByteArray(size)
    val src = bytes ?: return ByteArray(0)
    result.usePinned { pinned ->
        memcpy(pinned.addressOf(0), src, length)
    }
    return result
}

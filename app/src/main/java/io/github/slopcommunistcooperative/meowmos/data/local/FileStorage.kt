package io.github.slopcommunistcooperative.meowmos.data.local

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.slopcommunistcooperative.meowmos.data.model.PlatformUri
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformFileStorage
import io.github.slopcommunistcooperative.meowmos.ext.toAndroidUri
import io.github.slopcommunistcooperative.meowmos.ext.toPlatformUri
import java.io.File
import java.io.InputStream
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FileStorage @Inject constructor(
    @param:ApplicationContext private val context: Context
) : PlatformFileStorage {
    private fun accountDir(accountKey: String): File {
        val encoded = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(accountKey.toByteArray(Charsets.UTF_8))
        return File(context.filesDir, "resources/$encoded").also { it.mkdirs() }
    }

    override fun saveBytes(accountKey: String, content: ByteArray, filename: String): PlatformUri =
        saveFile(accountKey, content, filename).toPlatformUri()

    override fun saveFromUri(accountKey: String, sourceUri: PlatformUri, filename: String): PlatformUri =
        saveFile(accountKey, sourceUri.toAndroidUri(), filename).toPlatformUri()

    override fun deleteFile(uri: PlatformUri) {
        deleteFile(uri.toAndroidUri())
    }

    override fun fileExists(uri: PlatformUri): Boolean {
        val androidUri = uri.toAndroidUri()
        return if (androidUri.scheme == "file") {
            androidUri.path?.let { File(it).exists() } ?: false
        } else {
            try {
                context.contentResolver.openInputStream(androidUri)?.use { true } ?: false
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun fileLength(uri: PlatformUri): Long? {
        val androidUri = uri.toAndroidUri()
        return if (androidUri.scheme == "file") {
            androidUri.path?.let { File(it).takeIf(File::exists)?.length() }
        } else {
            null
        }
    }

    override fun readBytes(uri: PlatformUri): ByteArray? {
        val androidUri = uri.toAndroidUri()
        return try {
            if (androidUri.scheme == "file") {
                androidUri.path?.let { File(it).takeIf(File::exists)?.readBytes() }
            } else {
                context.contentResolver.openInputStream(androidUri)?.use { it.readBytes() }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun saveFile(accountKey: String, content: ByteArray, filename: String): Uri {
        return saveFile(accountKey, filename) { output ->
            output.write(content)
        }
    }

    fun saveFile(accountKey: String, sourceUri: Uri, filename: String): Uri {
        val inputStream = context.contentResolver.openInputStream(sourceUri)
            ?: throw IllegalArgumentException("Unable to open URI for reading: $sourceUri")
        inputStream.use { input ->
            return saveFile(accountKey, input, filename)
        }
    }

    fun saveFile(accountKey: String, input: InputStream, filename: String): Uri {
        return saveFile(accountKey, filename) { output ->
            input.copyTo(output)
        }
    }

    private fun saveFile(accountKey: String, filename: String, writer: (java.io.OutputStream) -> Unit): Uri {
        val file = File(accountDir(accountKey), filename)
        file.outputStream().use(writer)
        return Uri.fromFile(file)
    }

    fun deleteFile(uri: Uri) {
        uri.path?.let { path ->
            File(path).delete()
        }
    }

    override fun deleteAccountFiles(accountKey: String) {
        check(accountDir(accountKey).deleteRecursively()) { "Could not remove account files" }
    }
}

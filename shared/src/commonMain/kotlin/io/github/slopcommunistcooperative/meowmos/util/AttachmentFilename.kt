package io.github.slopcommunistcooperative.meowmos.util

/** Names from the server may be paths. Storage names already include a unique prefix. */
object AttachmentFilename {
    private const val MAX_BYTES = 240 // Leave room under the 255-byte component limit.

    private fun clean(name: String): String = name.filterNot {
        it.isISOControl() || it in '\u2028'..'\u202E' || it in '\u2066'..'\u2069' ||
            it == '\u200E' || it == '\u200F' || it == '\uFEFF'
    }.trim { it.isWhitespace() || it == '.' }

    fun displayName(filename: String): String =
        clean(filename.substringAfterLast('/').substringAfterLast('\\'))

    fun storageName(filename: String): String {
        val name = clean(filename.replace('/', '_').replace('\\', '_')).ifEmpty { "attachment.bin" }
        val bytes = name.encodeToByteArray()
        if (bytes.size <= MAX_BYTES) return name

        val suffix = name.substringAfterLast('.', "").takeIf {
            it.length in 1..20 && it.all(Char::isLetterOrDigit)
        }?.let { ".$it" }.orEmpty()
        var end = MAX_BYTES - suffix.encodeToByteArray().size
        // If the first omitted byte is a continuation byte, omit the whole code point.
        while ((bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.decodeToString(endIndex = end).trimEnd(' ', '.') + suffix
    }
}

package io.github.slopcommunistcooperative.meowmos.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AttachmentFilenameTest {
    @Test fun removesPathsAndControlsButKeepsReadableNames() {
        assertEquals("旅行 📷.heic", AttachmentFilename.displayName("../folder\\旅行 📷.heic"))
        assertEquals("file.pdf", AttachmentFilename.displayName("fi\u0000le\r\n\u202E.pdf"))
        for (name in listOf("", " .. ", "./", "folder\\", "\u0000\n\u007F", "\u202E")) {
            assertEquals("", AttachmentFilename.displayName(name))
        }
    }

    @Test fun storageKeepsTheCallerPrefixAndNeverReturnsADirectory() {
        assertEquals("id_dir_photo.png", AttachmentFilename.storageName("id_dir/photo.png"))
        assertEquals("id_dir_photo.png", AttachmentFilename.storageName("id_dir\\photo.png"))
        assertEquals("attachment.bin", AttachmentFilename.storageName(".."))
        assertEquals("a".repeat(240), AttachmentFilename.storageName("a".repeat(240)))
    }

    @Test fun longNamesPreserveTheExtensionAndCompleteUnicodeCodePoints() {
        for (length in 0..4) {
            val original = "prefix_" + "a".repeat(length) + "猫📷".repeat(100) + ".PDF"
            val name = AttachmentFilename.storageName(original)
            assertTrue(name.startsWith("prefix_"))
            assertTrue(name.endsWith(".PDF"))
            assertTrue(name.encodeToByteArray().size <= 240)
            assertFalse('\uFFFD' in name)
            assertTrue(original.startsWith(name.removeSuffix(".PDF")))
        }
        assertEquals(240, AttachmentFilename.storageName("x." + "y".repeat(500)).length)
    }
}

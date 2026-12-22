package io.github.slopcommunistcooperative.meowmos.data.repository

import io.github.slopcommunistcooperative.meowmos.data.local.entity.ResourceEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class DraftResourcesTest {
    private val photo = ResourceEntity(
        identifier = "a", accountKey = "one", filename = "a.png",
        date = Instant.fromEpochMilliseconds(0), uri = "file:///a.png", mimeType = "image/png",
    )

    @Test fun resolvesEachPhotoOnceInSelectionOrder() {
        val second = photo.copy(identifier = "b")
        val files = listOf(photo, second).associateBy { it.identifier }
        assertEquals(listOf(second, photo), resolveDraftResources("one", listOf("b", "a", "b"), files::get))
        assertEquals(emptyList(), resolveDraftResources("one", emptyList()) { error("Unexpected lookup") })
    }

    @Test fun onlyUnclaimedLocalPhotosAreDrafts() {
        assertEquals(true, photo.isDraftPhoto)
        assertEquals(false, photo.copy(memoId = "local").isDraftPhoto)
        assertEquals(false, photo.copy(remoteId = "resources/1").isDraftPhoto)
    }

    @Test fun refusesPartialOrAlreadyClaimedSelections() {
        assertNull(resolveDraftResources("one", listOf("a", "missing")) { if (it == "a") photo else null })
        assertNull(resolveDraftResources("two", listOf("a")) { photo })
        assertNull(resolveDraftResources("one", listOf("a")) { photo.copy(memoId = "saved") })
        assertNull(resolveDraftResources("one", listOf("a")) { photo.copy(remoteId = "uploaded") })
    }
}

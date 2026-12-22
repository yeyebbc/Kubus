package io.github.slopcommunistcooperative.meowmos.data.model

import kotlinx.serialization.json.Json
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

class UserSettingsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun oldJsonWithoutField_defaultsToFalse() {
        val s = json.decodeFromString<UserSettings>("""{"draft":"x","autosave":true}""")
        assertFalse(s.searchIncludesArchived)
        assertNull(s.lastMemoSpace)
        assertNull(s.cachedMemoSpaces)
        assertNull(s.lastCommentVisibility)
        assertTrue(s.autosave)
    }

    @Test
    fun fieldRoundTrips() {
        val s = UserSettings(
            searchIncludesArchived = true,
            lastMemoSpace = MemoSpace("spaces/family", "Family"),
            lastCommentVisibility = MemoVisibility.SPACE,
            cachedMemoSpaces = listOf(MemoSpace("spaces/family", "Family")),
        )
        assertEquals(s, json.decodeFromString<UserSettings>(json.encodeToString(s)))
    }

    @Test
    fun firstCommentDefaultsToParentAudience() {
        val settings = UserSettings()
        for (parent in MemoVisibility.entries) {
            assertEquals(parent, settings.commentVisibilityFor(parent, inSpace = true))
            val safeParent = if (parent == MemoVisibility.SPACE) MemoVisibility.PRIVATE else parent
            assertEquals(safeParent, settings.commentVisibilityFor(parent, inSpace = false))
        }
    }

    @Test
    fun rememberedAudienceDoesNotWidenParentAudience() {
        val rememberedPrivate = UserSettings(lastCommentVisibility = MemoVisibility.PRIVATE)
        val rememberedProtected = UserSettings(lastCommentVisibility = MemoVisibility.PROTECTED)
        val rememberedPublic = UserSettings(lastCommentVisibility = MemoVisibility.PUBLIC)

        for (parent in MemoVisibility.entries) {
            assertEquals(MemoVisibility.PRIVATE, rememberedPrivate.commentVisibilityFor(parent, inSpace = true))
            assertEquals(parent, rememberedPublic.commentVisibilityFor(parent, inSpace = true))
            val expected = if (parent == MemoVisibility.PUBLIC) MemoVisibility.PROTECTED else parent
            assertEquals(expected, rememberedProtected.commentVisibilityFor(parent, inSpace = true))
        }
        assertEquals(MemoVisibility.PRIVATE, rememberedProtected.commentVisibilityFor(MemoVisibility.SPACE, inSpace = false))
        assertEquals(MemoVisibility.PRIVATE, rememberedPublic.commentVisibilityFor(MemoVisibility.SPACE, inSpace = false))
    }

    @Test
    fun rememberedSpaceAudienceRequiresSpaceAndNonPrivateParent() {
        val settings = UserSettings(lastCommentVisibility = MemoVisibility.SPACE)
        for (parent in MemoVisibility.entries) {
            assertEquals(MemoVisibility.PRIVATE, settings.commentVisibilityFor(parent, inSpace = false))
            val expected = if (parent == MemoVisibility.PRIVATE) MemoVisibility.PRIVATE else MemoVisibility.SPACE
            assertEquals(expected, settings.commentVisibilityFor(parent, inSpace = true))
        }
    }

    @Test
    fun homeFeedSelectionRoundTripsAndHandlesOldJson() {
        val legacy = json.decodeFromString<UserSettings>("""{"draft":"x"}""")
        assertNull(legacy.lastHomeFeed)

        val saved = UserSettings(lastHomeFeed = HomeFeedSelection.space("spaces/family"))
        assertEquals(saved, json.decodeFromString<UserSettings>(json.encodeToString(saved)))

        val future = json.decodeFromString<UserSettings>("""{"lastHomeFeed":{"kind":"explore_v2","spaceName":null}}""")
        assertEquals("explore_v2", future.lastHomeFeed?.kind)
    }

    @Test
    fun resolveHomeFeedRestoresRememberedSpaceAndRespectsExplicitPersonal() {
        val family = MemoSpace("spaces/family", "Family")
        val work = MemoSpace("spaces/work", "Work")
        val spaces = listOf(family, work)

        val remembered = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = spaces,
            selection = HomeFeedSelection.space(work.name),
            lastMemoSpace = family,
            spacesConfirmedFromServer = false,
        )
        assertEquals(work, remembered.selectedSpace)
        assertTrue(remembered.familyScope)
        assertFalse(remembered.staleSpaceConfirmedRemoved)

        val personal = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = spaces,
            selection = HomeFeedSelection.Personal,
            lastMemoSpace = family,
            spacesConfirmedFromServer = true,
        )
        assertNull(personal.selectedSpace)
        assertFalse(personal.familyScope)
        assertFalse(personal.staleSpaceConfirmedRemoved)
    }

    @Test
    fun resolveHomeFeedPreservesSpaceOfflineAndFallsBackWhenConfirmedRemoved() {
        val family = MemoSpace("spaces/family", "Family")

        // Offline / unconfirmed: keep remembered Space placeholder so Room cache can still display.
        val offline = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = emptyList(),
            selection = HomeFeedSelection.space("spaces/removed"),
            lastMemoSpace = null,
            spacesConfirmedFromServer = false,
        )
        assertEquals("spaces/removed", offline.selectedSpace?.name)
        assertEquals("removed", offline.selectedSpace?.displayTitle)
        val remembered = MemoSpace("spaces/removed", "Remembered")
        val cached = resolveHomeFeed(true, emptyList(), HomeFeedSelection.space(remembered.name), remembered, false)
        assertEquals("Remembered", cached.selectedSpace?.displayTitle)
        assertTrue(offline.familyScope)
        assertFalse(offline.staleSpaceConfirmedRemoved)

        // Server confirmed removal with another Space available -> fall back to first available Space.
        val confirmedWithFallback = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = listOf(family),
            selection = HomeFeedSelection.space("spaces/removed"),
            lastMemoSpace = null,
            spacesConfirmedFromServer = true,
        )
        assertEquals(family, confirmedWithFallback.selectedSpace)
        assertTrue(confirmedWithFallback.familyScope)
        assertTrue(confirmedWithFallback.staleSpaceConfirmedRemoved)
        assertEquals(HomeFeedSelection.space(family.name), confirmedWithFallback.fallbackSelection)

        // Server confirmed removal with no Spaces left -> fall back to Personal.
        val confirmedNoSpaces = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = emptyList(),
            selection = HomeFeedSelection.space("spaces/removed"),
            lastMemoSpace = null,
            spacesConfirmedFromServer = true,
        )
        assertNull(confirmedNoSpaces.selectedSpace)
        assertFalse(confirmedNoSpaces.familyScope)
        assertTrue(confirmedNoSpaces.staleSpaceConfirmedRemoved)
        assertEquals(HomeFeedSelection.Personal, confirmedNoSpaces.fallbackSelection)
    }

    @Test
    fun resolveHomeFeedDefaultsFirstLaunchAndHandlesLegacyAndFutureKinds() {
        val family = MemoSpace("spaces/family", "Family")
        val work = MemoSpace("spaces/work", "Work")

        // First launch (unset) prefers lastMemoSpace if valid, else first available Space.
        val firstWithEditorSpace = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = listOf(family, work),
            selection = null,
            lastMemoSpace = work,
            spacesConfirmedFromServer = false,
        )
        assertEquals(work, firstWithEditorSpace.selectedSpace)

        val unknownFutureKind = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = listOf(family),
            selection = HomeFeedSelection(kind = "future_feed_mode"),
            lastMemoSpace = null,
            spacesConfirmedFromServer = true,
        )
        assertEquals(family, unknownFutureKind.selectedSpace)
        assertTrue(unknownFutureKind.familyScope)

        // Legacy non-Space server remembers Family vs Personal.
        val legacyPersonal = resolveHomeFeed(
            remoteAccount = true,
            availableSpaces = emptyList(),
            selection = HomeFeedSelection.Personal,
            lastMemoSpace = null,
            spacesConfirmedFromServer = true,
        )
        assertFalse(legacyPersonal.familyScope)

        val localAccount = resolveHomeFeed(
            remoteAccount = false,
            availableSpaces = listOf(family),
            selection = HomeFeedSelection.space(family.name),
            lastMemoSpace = family,
            spacesConfirmedFromServer = true,
        )
        assertNull(localAccount.selectedSpace)
        assertFalse(localAccount.familyScope)
    }
}

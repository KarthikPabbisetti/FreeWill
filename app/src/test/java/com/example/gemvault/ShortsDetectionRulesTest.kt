package com.example.gemvault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsDetectionRulesTest {

    @Test
    fun youtubeNormalVideoWithShortAndRemixInTitle_isNotBlocked() {
        assertFalse(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/video_info_view",
                contentDesc = "A short history of jazz (Remix) - 4 minutes, 12 seconds - 1.5M views",
                text = "",
                isSelected = false
            )
        )
    }

    @Test
    fun youtubeHomeShortsShelfAndCreateMenu_areNotBlocked() {
        assertFalse(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/reel_recycler",
                contentDesc = "",
                text = "",
                isSelected = false
            )
        )
        assertFalse(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/reel_item_container",
                contentDesc = "",
                text = "",
                isSelected = false
            )
        )
        assertFalse(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "",
                contentDesc = "Create a Short",
                text = "Create a Short",
                isSelected = false
            )
        )
    }

    @Test
    fun youtubeShortsPlayerAndSelectedTab_areBlocked() {
        assertTrue(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "",
                contentDesc = "Shorts",
                text = "Shorts",
                isSelected = true
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/reel_watch_fragment_root",
                contentDesc = "",
                text = "",
                isSelected = false
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/shorts_player_overlay",
                contentDesc = "",
                text = "",
                isSelected = false
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "",
                contentDesc = "Like this short",
                text = "",
                isSelected = false
            )
        )
    }

    @Test
    fun instagramStories_areNotBlockedByReelsRules() {
        assertFalse(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "com.instagram.android:id/reel_viewer_root",
                contentDesc = "",
                text = "",
                isSelected = false
            )
        )
    }

    @Test
    fun instagramReelsViewerAndSelectedTab_areBlocked() {
        assertTrue(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "",
                contentDesc = "Reels",
                text = "Reels",
                isSelected = true
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "com.instagram.android:id/clips_viewer_view_pager",
                contentDesc = "",
                text = "",
                isSelected = false
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "com.instagram.android:id/clips_video_container",
                contentDesc = "",
                text = "",
                isSelected = false
            )
        )
    }

    @Test
    fun shortsReelsSpotlight_045fBoundsThreshold_allowsVisibleBarsWhileRejectingInlineShelves() {
        val windowBounds = RectBounds(0, 0, 1080, 2400)
        // 50% coverage (e.g. player with visible top/bottom bars) -> >= 0.45f -> blocked
        val playerWithBarsBounds = RectBounds(0, 300, 1080, 1500)
        // 25% coverage (inline Home feed shelf) -> < 0.45f -> NOT blocked
        val inlineShelfBounds = RectBounds(0, 500, 1080, 1100)

        assertTrue(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/reel_recycler",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = playerWithBarsBounds,
                windowBounds = windowBounds
            )
        )
        assertFalse(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/reel_recycler",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = inlineShelfBounds,
                windowBounds = windowBounds
            )
        )

        assertTrue(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "com.instagram.android:id/clips_media_component",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = playerWithBarsBounds,
                windowBounds = windowBounds
            )
        )
        assertFalse(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "com.instagram.android:id/clips_media_component",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = inlineShelfBounds,
                windowBounds = windowBounds
            )
        )

        // Instagram Stories must stay unblocked even if covering >= 45%
        assertFalse(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "com.instagram.android:id/reel_viewer_root",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = playerWithBarsBounds,
                windowBounds = windowBounds
            )
        )

        assertTrue(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "",
                contentDesc = "Comment on this short",
                text = "",
                isSelected = false
            )
        )
    }

    @Test
    fun isCandidatePlayerContainer_matchesCaseInsensitivelyUsingPreNormalizedSets() {
        val customRules = ExternalDetectionRules(
            youtubePlayerContainerIds = listOf("Custom_YT_Player_Box"),
            instagramPlayerContainerIds = listOf("Custom_IG_Reels_Pager"),
            facebookPlayerContainerIds = listOf("Custom_FB_Reels_Host"),
            snapchatPlayerContainerIds = listOf("Custom_Snap_Spotlight_Stage")
        )

        assertTrue(
            "Pre-normalized set must contain lowercased custom container IDs",
            "custom_yt_player_box" in customRules.normalizedCandidatePlayerContainerIds
        )
        assertTrue(
            "Pre-normalized set must contain lowercased built-in container IDs",
            "reel_player_page_container" in customRules.normalizedCandidatePlayerContainerIds
        )

        // Built-in containers matched case-insensitively
        assertTrue(
            ShortsDetectionRules.isCandidatePlayerContainer(
                "com.google.android.youtube:id/REEL_PLAYER_PAGE_CONTAINER",
                customRules
            )
        )
        assertTrue(
            ShortsDetectionRules.isCandidatePlayerContainer(
                "com.instagram.android:id/CLIPS_VIEWER_VIEW_PAGER",
                customRules
            )
        )

        // Custom mixed-case platform rules matched case-insensitively
        assertTrue(
            ShortsDetectionRules.isCandidatePlayerContainer(
                "com.google.android.youtube:id/CUSTOM_YT_PLAYER_BOX",
                customRules
            )
        )
        assertTrue(
            ShortsDetectionRules.isCandidatePlayerContainer(
                "com.instagram.android:id/custom_ig_reels_pager",
                customRules
            )
        )
        assertTrue(
            ShortsDetectionRules.isCandidatePlayerContainer(
                "com.facebook.katana:id/CUSTOM_FB_REELS_HOST",
                customRules
            )
        )
        assertTrue(
            ShortsDetectionRules.isCandidatePlayerContainer(
                "com.snapchat.android:id/CUSTOM_SNAP_SPOTLIGHT_STAGE",
                customRules
            )
        )

        // Blank and non-matching IDs rejected
        assertFalse(ShortsDetectionRules.isCandidatePlayerContainer("", customRules))
        assertFalse(ShortsDetectionRules.isCandidatePlayerContainer("   ", customRules))
        assertFalse(
            ShortsDetectionRules.isCandidatePlayerContainer(
                "com.google.android.youtube:id/video_info_view",
                customRules
            )
        )

        // Platform matchers honor pre-normalized custom container IDs
        val fullBounds = RectBounds(0, 0, 1080, 2400)
        assertTrue(
            ShortsDetectionRules.matchesShortsNode(
                viewId = "com.google.android.youtube:id/CUSTOM_YT_PLAYER_BOX",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = fullBounds,
                windowBounds = fullBounds,
                rules = customRules
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesReelsNode(
                viewId = "com.instagram.android:id/CUSTOM_IG_REELS_PAGER",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = fullBounds,
                windowBounds = fullBounds,
                rules = customRules
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesFacebookReelsNode(
                viewId = "com.facebook.katana:id/CUSTOM_FB_REELS_HOST",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = fullBounds,
                windowBounds = fullBounds,
                rules = customRules
            )
        )
        assertTrue(
            ShortsDetectionRules.matchesSnapchatSpotlightNode(
                viewId = "com.snapchat.android:id/CUSTOM_SNAP_SPOTLIGHT_STAGE",
                contentDesc = "",
                text = "",
                isSelected = false,
                nodeBounds = fullBounds,
                windowBounds = fullBounds,
                rules = customRules
            )
        )
    }

    @Test
    fun scanWindowsWithDeduplication_skipsDuplicateActiveRootWindow() {
        var windowScans = 0
        var activeRootScans = 0
        var recycledCount = 0

        val result = ShortsBlockerService.scanWindowsWithDeduplication(
            windows = listOf(10 to "win-10-root", 20 to "win-20-root"),
            windowIdOf = { it.first },
            rootOf = { it.second },
            scanWindow = { _, _ ->
                windowScans++
                false
            },
            recycleNode = { recycledCount++ },
            activeRootProvider = { "active-root-10" },
            activeWindowIdOf = { 10 },
            scanActiveRoot = {
                activeRootScans++
                true
            },
            isMatch = { it }
        )

        assertNull(result)
        assertEquals(2, windowScans)
        assertEquals("Duplicate activeRoot windowId must be skipped", 0, activeRootScans)
        assertEquals("All window roots and activeRoot must be recycled", 3, recycledCount)
    }

    @Test
    fun scanWindowsWithDeduplication_preservesFallbackWhenWindowsEmptyOrDifferentWindowId() {
        // Case 1: Empty windows list (OEM restrictions / split-screen) -> fallback runs
        var emptyFallbackScans = 0
        val emptyResult = ShortsBlockerService.scanWindowsWithDeduplication(
            windows = emptyList<Pair<Int, String>>(),
            windowIdOf = { it.first },
            rootOf = { it.second },
            scanWindow = { _, _ -> "never" },
            recycleNode = {},
            activeRootProvider = { "active-fallback-root" },
            activeWindowIdOf = { 77 },
            scanActiveRoot = {
                emptyFallbackScans++
                "https://youtube.com/shorts/abc"
            },
            isMatch = { true }
        )
        assertEquals("https://youtube.com/shorts/abc", emptyResult)
        assertEquals(1, emptyFallbackScans)

        // Case 2: Non-matching window 10 scanned, activeRoot has distinct windowId 99 -> fallback runs
        var distinctFallbackScans = 0
        val distinctResult = ShortsBlockerService.scanWindowsWithDeduplication(
            windows = listOf(10 to "win-10-root"),
            windowIdOf = { it.first },
            rootOf = { it.second },
            scanWindow = { _, _ -> false },
            recycleNode = {},
            activeRootProvider = { "active-99-root" },
            activeWindowIdOf = { 99 },
            scanActiveRoot = {
                distinctFallbackScans++
                true
            },
            isMatch = { it }
        )
        assertEquals(true, distinctResult)
        assertEquals(1, distinctFallbackScans)

        // Case 3: Window 10 had null root -> NOT marked scanned, so activeRoot(10) fallback still runs
        var nullRootFallbackScans = 0
        val nullRootResult = ShortsBlockerService.scanWindowsWithDeduplication(
            windows = listOf(10 to null),
            windowIdOf = { it.first },
            rootOf = { it.second },
            scanWindow = { _, _ -> false },
            recycleNode = {},
            activeRootProvider = { "active-10-root" },
            activeWindowIdOf = { 10 },
            scanActiveRoot = {
                nullRootFallbackScans++
                true
            },
            isMatch = { it }
        )
        assertEquals(true, nullRootResult)
        assertEquals(1, nullRootFallbackScans)
    }
}

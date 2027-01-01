package com.example.gemvault

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class ShortsBlockerTraversalTest {

    private fun obtainNode(
        viewId: String = "",
        bounds: Rect = Rect(0, 0, 1080, 2400)
    ): AccessibilityNodeInfo {
        @Suppress("DEPRECATION")
        val node = AccessibilityNodeInfo.obtain()
        if (viewId.isNotEmpty()) {
            node.viewIdResourceName = viewId
        }
        @Suppress("DEPRECATION")
        node.setBoundsInScreen(bounds)
        return node
    }

    private fun addChild(parent: AccessibilityNodeInfo, child: AccessibilityNodeInfo) {
        Shadows.shadowOf(parent).addChild(child)
    }

    @Test
    fun maxScanNodes_isGenerousAtLeast400() {
        assertTrue(
            "MAX_SCAN_NODES must be >= 400 to avoid missing deep Shorts/Reels layouts",
            ShortsBlockerService.MAX_SCAN_NODES >= 400
        )
        assertEquals(500, ShortsBlockerService.MAX_SCAN_NODES)
    }

    @Test
    fun matchesNodeTree_terminatesAtNodeCapOnLargeNonMatchingTree() {
        val root = obtainNode("com.google.android.youtube:id/root")
        // Build 600 non-matching nodes (root + 10 branches x 60 children)
        for (b in 0 until 10) {
            val branch = obtainNode("com.google.android.youtube:id/branch_$b")
            for (c in 0 until 60) {
                addChild(branch, obtainNode("com.google.android.youtube:id/item_${b}_$c"))
            }
            addChild(root, branch)
        }

        val reusableRect = Rect()
        var visited = 0
        val matched = ShortsBlockerService.matchesNodeTree(
            node = root,
            depth = 0,
            windowBounds = RectBounds(0, 0, 1080, 2400),
            reusableRect = reusableRect
        ) { _, _, _, _, _, _ ->
            visited++
            false
        }

        assertFalse(matched)
        assertEquals(ShortsBlockerService.MAX_SCAN_NODES, visited)
    }

    @Test
    fun matchesNodeTree_bfsFindsShortsAndReelsContainerDespiteHugeFirstBranch() {
        val windowBounds = RectBounds(0, 0, 1080, 2400)
        val playerBounds = Rect(0, 100, 1080, 2200)

        // Branch 0 has 550 non-matching descendants (> MAX_SCAN_NODES = 500)
        // Branch 1 has the YouTube Shorts player container at depth 2.
        // DFS with a 500-node cap would exhaust budget in Branch 0 and MISS Branch 1;
        // BFS reaches Branch 1 immediately.
        val ytRoot = obtainNode("com.google.android.youtube:id/root")
        val hugeBranch = obtainNode("com.google.android.youtube:id/feed_drawer")
        var cursor = hugeBranch
        for (level in 0 until 11) {
            val nextLevel = obtainNode("com.google.android.youtube:id/feed_level_$level")
            for (leaf in 0 until 50) {
                addChild(nextLevel, obtainNode("com.google.android.youtube:id/feed_leaf_${level}_$leaf"))
            }
            addChild(cursor, nextLevel)
            cursor = nextLevel
        }
        addChild(ytRoot, hugeBranch)

        val playerBranch = obtainNode("com.google.android.youtube:id/content_frame")
        val shortsContainer = obtainNode(
            viewId = "com.google.android.youtube:id/reel_player_page_container",
            bounds = playerBounds
        )
        addChild(playerBranch, shortsContainer)
        addChild(ytRoot, playerBranch)

        var ytVisited = 0
        val ytMatched = ShortsBlockerService.matchesNodeTree(
            node = ytRoot,
            depth = 0,
            windowBounds = windowBounds,
            reusableRect = Rect()
        ) { viewId, desc, text, selected, bounds, wb ->
            ytVisited++
            ShortsDetectionRules.matchesShortsNode(viewId, desc, text, selected, bounds, wb)
        }
        assertTrue("BFS must detect YouTube Shorts container despite huge sibling branch", ytMatched)
        assertTrue("BFS should detect container well before MAX_SCAN_NODES", ytVisited < 50)

        // Same verification for Instagram Reels container
        val igRoot = obtainNode("com.instagram.android:id/root")
        val igHugeBranch = obtainNode("com.instagram.android:id/feed_drawer")
        var igCursor = igHugeBranch
        for (level in 0 until 11) {
            val nextLevel = obtainNode("com.instagram.android:id/ig_level_$level")
            for (leaf in 0 until 50) {
                addChild(nextLevel, obtainNode("com.instagram.android:id/ig_leaf_${level}_$leaf"))
            }
            addChild(igCursor, nextLevel)
            igCursor = nextLevel
        }
        addChild(igRoot, igHugeBranch)

        val igPlayerBranch = obtainNode("com.instagram.android:id/reels_host")
        val reelsContainer = obtainNode(
            viewId = "com.instagram.android:id/clips_viewer_view_pager",
            bounds = playerBounds
        )
        addChild(igPlayerBranch, reelsContainer)
        addChild(igRoot, igPlayerBranch)

        val igMatched = ShortsBlockerService.matchesNodeTree(
            node = igRoot,
            depth = 0,
            windowBounds = windowBounds,
            reusableRect = Rect()
        ) { viewId, desc, text, selected, bounds, wb ->
            ShortsDetectionRules.matchesReelsNode(viewId, desc, text, selected, bounds, wb)
        }
        assertTrue("BFS must detect Instagram Reels container despite huge sibling branch", igMatched)
    }

    @Test
    fun matchesNodeTree_reachesDeeplyNestedShortsLayoutAndReusesSingleRect() {
        val windowBounds = RectBounds(0, 0, 1080, 2400)
        val expectedBounds = Rect(0, 120, 1080, 2280)
        val root = obtainNode("com.google.android.youtube:id/root", Rect(0, 0, 1080, 2400))

        // Build a 18-level deep hierarchy ending in reel_watch_player
        var parent = root
        for (depth in 1..17) {
            val child = obtainNode(
                viewId = "com.google.android.youtube:id/wrapper_$depth",
                bounds = Rect(depth, depth * 2, 1080 - depth, 2400 - depth)
            )
            addChild(parent, child)
            parent = child
        }
        addChild(
            parent,
            obtainNode(
                viewId = "com.google.android.youtube:id/reel_watch_player",
                bounds = expectedBounds
            )
        )

        val reusableRect = Rect()
        var matchedBounds: RectBounds? = null
        val matched = ShortsBlockerService.matchesNodeTree(
            node = root,
            depth = 0,
            windowBounds = windowBounds,
            reusableRect = reusableRect
        ) { viewId, desc, text, selected, bounds, wb ->
            val hit = ShortsDetectionRules.matchesShortsNode(viewId, desc, text, selected, bounds, wb)
            if (hit) matchedBounds = bounds
            hit
        }

        assertTrue("Deeply nested Shorts player at depth 18 must be detected", matched)
        assertEquals(
            RectBounds(expectedBounds.left, expectedBounds.top, expectedBounds.right, expectedBounds.bottom),
            matchedBounds
        )
        // Confirm the passed reusableRect was populated in-place with the last visited node's bounds
        assertEquals(expectedBounds, reusableRect)
    }

    @Test
    fun deduplicatedWindowScan_on300NodeNonMatchingTree_visitsSinglePassOnly() {
        val root = obtainNode("com.google.android.youtube:id/root")
        // 1 root + 299 children = 300 nodes
        for (i in 0 until 299) {
            addChild(root, obtainNode("com.google.android.youtube:id/video_card_$i"))
        }

        val reusableRect = Rect()
        val windowBounds = RectBounds(0, 0, 1080, 2400)
        var totalVisited = 0
        var activeFallbackScanned = false

        val matched = ShortsBlockerService.scanWindowsWithDeduplication(
            windows = listOf(42 to root),
            windowIdOf = { it.first },
            rootOf = { it.second },
            scanWindow = { _, rootNode ->
                ShortsBlockerService.matchesNodeTree(
                    node = rootNode,
                    depth = 0,
                    windowBounds = windowBounds,
                    reusableRect = reusableRect
                ) { viewId, desc, text, selected, bounds, wb ->
                    totalVisited++
                    ShortsDetectionRules.matchesShortsNode(viewId, desc, text, selected, bounds, wb)
                }
            },
            recycleNode = { /* kept alive for test */ },
            activeRootProvider = { root },
            activeWindowIdOf = { 42 },
            scanActiveRoot = {
                activeFallbackScanned = true
                true
            },
            isMatch = { it }
        ) ?: false

        assertFalse(matched)
        assertFalse("Duplicate activeRoot windowId must not trigger a second pass", activeFallbackScanned)
        assertEquals("300-node tree should be visited once (300 nodes, not 600)", 300, totalVisited)
    }
}

package com.example.gemvault

import android.content.Context
import android.os.Looper
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.data.local.model.FocusMode
import com.example.gemvault.focus.FocusRuntimeState
import com.example.gemvault.focus.FocusSessionConfig
import com.example.gemvault.focus.MonotonicClockState
import com.example.gemvault.overlay.FloatingMiniTimerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FloatingMiniTimerControllerTest {

    @Test
    fun dockPresets_areOrderedDistinctAndClampedAcrossScreenHeights() {
        val screenHeights = listOf(0, 200, 320, 800, 1280, 1920, 2400, 3120)
        for (height in screenHeights) {
            val maxY = FloatingMiniTimerController.computeMaxY(height)
            val presets = FloatingMiniTimerController.computeDockPresets(height)
            assertEquals("Expected 3 dock presets for height=$height", 3, presets.size)

            val (top, middle, bottom) = presets
            assertTrue("top=$top below MIN_DOCK_Y for height=$height", top >= FloatingMiniTimerController.MIN_DOCK_Y)
            assertTrue("bottom=$bottom above maxY=$maxY for height=$height", bottom <= maxY)
            assertTrue("Expected top < middle < bottom for height=$height, got $presets", top < middle && middle < bottom)

            // Full cycle: top -> middle -> bottom -> top
            assertEquals(middle, FloatingMiniTimerController.nextDockY(top, height))
            assertEquals(bottom, FloatingMiniTimerController.nextDockY(middle, height))
            assertEquals(top, FloatingMiniTimerController.nextDockY(bottom, height))
        }
    }

    @Test
    fun nextDockY_afterManualDragToArbitraryOffset_advancesToNextDistinctPreset() {
        val height = 2400
        val (top, middle, bottom) = FloatingMiniTimerController.computeDockPresets(height)

        // Dragged near top -> first tap advances to middle
        val nearTop = top + 45
        val fromNearTop = FloatingMiniTimerController.nextDockY(nearTop, height)
        assertEquals(middle, fromNearTop)
        assertNotEquals(nearTop, fromNearTop)

        // Dragged near middle -> first tap advances to bottom
        val nearMiddle = middle - 30
        val fromNearMiddle = FloatingMiniTimerController.nextDockY(nearMiddle, height)
        assertEquals(bottom, fromNearMiddle)
        assertNotEquals(nearMiddle, fromNearMiddle)

        // Dragged near bottom -> first tap wraps to top
        val nearBottom = bottom - 20
        val fromNearBottom = FloatingMiniTimerController.nextDockY(nearBottom, height)
        assertEquals(top, fromNearBottom)
        assertNotEquals(nearBottom, fromNearBottom)

        // Out-of-bounds y values still produce a valid clamped preset
        val fromNegative = FloatingMiniTimerController.nextDockY(-50, height)
        assertEquals(middle, fromNegative)
        val fromOvershoot = FloatingMiniTimerController.nextDockY(5000, height)
        assertEquals(top, fromOvershoot)
    }

    @Test
    fun controller_cyclesDockPositions_preservesNotFocusableFlag_andHandlesCollapsedTransitions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ShadowSettings.setCanDrawOverlays(true)
        val height = context.resources.displayMetrics.heightPixels
        val (top, middle, bottom) = FloatingMiniTimerController.computeDockPresets(height)

        val controller = FloatingMiniTimerController(
            context = context,
            onTogglePause = {},
            onOpenApp = {}
        )
        try {
            val state = FocusRuntimeState(
                sessionId = 1L,
                config = FocusSessionConfig(mode = FocusMode.TIMER, timerDurationMs = 25 * 60_000L),
                phaseTargetMs = 25 * 60_000L,
                phaseElapsedMs = 0L,
                totalFocusElapsedMs = 0L,
                startWallMs = 1_000L,
                clockState = MonotonicClockState(1_000L, 0L, 1, 1_000L, false)
            )
            controller.showOrUpdate(state)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val params = controller.currentLayoutParamsForTest()
            assertNotNull(params)
            assertTrue(
                "Floating mini timer must remain FLAG_NOT_FOCUSABLE",
                (params!!.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0
            )

            // Simulate manual drag to near top, then verify 3 taps cycle middle -> bottom -> top
            params.y = top + 12
            assertEquals(middle, controller.cycleDockPosition())
            assertEquals(middle, params.y)

            // Collapse preserves current docked y and still supports dock cycling while collapsed
            assertFalse(controller.isCollapsedForTest())
            controller.setCollapsedForTest(true)
            assertTrue(controller.isCollapsedForTest())
            assertEquals(middle, params.y)

            assertEquals(bottom, controller.cycleDockPosition())
            assertEquals(bottom, params.y)

            // Expand preserves docked y and wraps bottom -> top
            controller.setCollapsedForTest(false)
            assertFalse(controller.isCollapsedForTest())
            assertEquals(bottom, params.y)

            assertEquals(top, controller.cycleDockPosition())
            assertEquals(top, params.y)
        } finally {
            controller.hide()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}

package com.example.gemvault

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.service.FocusDndManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ThrowingNotificationManagerShadow::class])
class FocusDndManagerTest {

    @Before
    fun setUp() {
        ThrowingNotificationManagerShadow.throwOnSetFilter = false
    }

    @Test
    fun restoreLegacyInterruptionFilter_preservesHasPriorFilterWhenSetInterruptionFilterThrows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("gemvault_dnd_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .clear()
            .putBoolean("has_prior_interruption_filter", true)
            .putInt("prior_interruption_filter", NotificationManager.INTERRUPTION_FILTER_ALL)
            .commit()

        ThrowingNotificationManagerShadow.throwOnSetFilter = true
        FocusDndManager.disableFocusDnd(context)

        assertTrue(
            "KEY_HAS_PRIOR_FILTER must remain true when setInterruptionFilter throws",
            prefs.getBoolean("has_prior_interruption_filter", false)
        )
        assertEquals(
            NotificationManager.INTERRUPTION_FILTER_ALL,
            prefs.getInt("prior_interruption_filter", -1)
        )

        // Once setInterruptionFilter succeeds, KEY_HAS_PRIOR_FILTER is cleared.
        ThrowingNotificationManagerShadow.throwOnSetFilter = false
        FocusDndManager.disableFocusDnd(context)
        assertEquals(false, prefs.getBoolean("has_prior_interruption_filter", false))
    }
}

@Implements(NotificationManager::class)
class ThrowingNotificationManagerShadow : ShadowNotificationManager() {
    companion object {
        var throwOnSetFilter: Boolean = false
    }

    @Implementation
    public override fun isNotificationPolicyAccessGranted(): Boolean = true

    @Implementation
    public override fun setInterruptionFilter(interruptionFilter: Int) {
        if (throwOnSetFilter) {
            throw SecurityException("Simulated DND restore failure")
        }
        super.setInterruptionFilter(interruptionFilter)
    }
}

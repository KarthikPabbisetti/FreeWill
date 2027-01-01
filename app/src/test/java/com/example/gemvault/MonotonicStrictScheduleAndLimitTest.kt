package com.example.gemvault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.blocker.BlockerEngineCoordinator
import com.example.gemvault.data.local.DirectBootLockMath
import com.example.gemvault.data.local.DirectBootLockSnapshot
import com.example.gemvault.data.local.DirectBootLockStore
import com.example.gemvault.data.local.DirectBootReadResult
import com.example.gemvault.data.local.StrictLockRecoveryDecisionEngine
import com.example.gemvault.data.local.entity.AppLimitEntity
import com.example.gemvault.data.local.entity.ScheduleEntity
import com.example.gemvault.data.local.model.AppLimitPolicy
import com.example.gemvault.data.local.model.ScheduleStatus
import com.example.gemvault.data.local.model.ScheduleType
import com.example.gemvault.data.usage.DailyLimitResetHelper
import com.example.gemvault.scheduler.ScheduleAlarmManager
import com.example.gemvault.ui.common.ScheduleDayBits
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonotonicStrictScheduleAndLimitTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        DirectBootLockStore.clearForTest(context)
    }

    @After
    fun tearDown() {
        DirectBootLockStore.clearForTest(context)
    }

    @Test
    fun strictSchedule_survivesForwardBackwardClockJumpsAndTimezoneShifts_untilMonotonicExpires() {
        val schedule = ScheduleEntity(
            id = 42L,
            title = "Deep Work",
            emoji = "🔒",
            type = ScheduleType.RECURRING,
            daysOfWeekBitmask = ScheduleDayBits.ALL_DAYS,
            startMinuteOfDay = 9 * 60,
            endMinuteOfDay = 17 * 60,
            blockedPackagesJson = """["com.instagram.android","com.google.android.youtube"]""",
            isStrict = true,
            isEnabled = true,
            status = ScheduleStatus.ACTIVE
        )
        val startWallMs = LocalDateTime.of(2026, 12, 10, 9, 0)
            .atZone(ZoneId.of("UTC"))
            .toInstant()
            .toEpochMilli()
        val eightHoursMs = 8L * 3_600_000L
        val activeLock = DirectBootLockSnapshot(
            lockId = "schedule_42",
            sourceType = StrictLockRecoveryDecisionEngine.SOURCE_SCHEDULE,
            sourceId = "42",
            startWallMs = startWallMs,
            startElapsedRealtimeMs = 100_000L,
            lastKnownElapsedRealtimeMs = 100_000L,
            lastKnownWallMs = startWallMs,
            durationMs = eightHoursMs,
            bootCountAtStart = 3,
            accumulatedPreRebootMs = 0L,
            uninstallProtected = true,
            blockSplitScreen = true,
            blockFloatingWindow = true,
            instanceId = "schedule-42-$startWallMs"
        )

        // 1) Forward wall-clock jump (+9h, outside 09:00-17:00 window) while only 5m elapsed monotonically
        val afterForwardJump = ScheduleAlarmManager.reconcileExistingStrictScheduleLock(
            existingLock = activeLock,
            schedule = schedule,
            nowElapsedMs = 100_000L + 5 * 60_000L,
            nowWallMs = startWallMs + 9L * 3_600_000L,
            bootCount = 3,
            isWallClockTrusted = false
        )
        assertNotNull("Strict schedule lock must stay active after +9h wall-clock jump", afterForwardJump)
        assertTrue(afterForwardJump!!.isActive)
        assertEquals(eightHoursMs - 5 * 60_000L, afterForwardJump.remainingMs)
        assertTrue(afterForwardJump.updated!!.clockTampered)

        // 2) Backward wall-clock jump (-5h) while only 10m elapsed monotonically
        val afterBackwardJump = ScheduleAlarmManager.reconcileExistingStrictScheduleLock(
            existingLock = afterForwardJump.updated,
            schedule = schedule,
            nowElapsedMs = 100_000L + 10 * 60_000L,
            nowWallMs = startWallMs - 5L * 3_600_000L,
            bootCount = 3,
            isWallClockTrusted = false
        )
        assertNotNull("Strict schedule lock must stay active after backward wall-clock jump", afterBackwardJump)
        assertEquals(eightHoursMs - 10 * 60_000L, afterBackwardJump!!.remainingMs)

        // 3) BlockerEngineCoordinator still blocks packages even when local wall clock (19:00 / shifted TZ) is outside 09:00-17:00
        val outsideWindowLocalTime = LocalDateTime.of(2026, 12, 10, 19, 30)
        val blockedWithMonotonic = BlockerEngineCoordinator.resolveActiveScheduleBlockedPackages(
            schedules = listOf(schedule),
            now = outsideWindowLocalTime,
            monotonicActiveScheduleIds = setOf(42L)
        )
        assertEquals(
            setOf("com.instagram.android", "com.google.android.youtube"),
            blockedWithMonotonic
        )

        // 4) Once full 8h monotonic duration elapses, schedule lock expires cleanly
        val afterMonotonicExpiry = ScheduleAlarmManager.reconcileExistingStrictScheduleLock(
            existingLock = afterBackwardJump.updated,
            schedule = schedule,
            nowElapsedMs = 100_000L + eightHoursMs,
            nowWallMs = startWallMs + eightHoursMs,
            bootCount = 3,
            isWallClockTrusted = true
        )
        assertNull("Strict schedule lock must expire normally once monotonic duration elapses", afterMonotonicExpiry)

        val blockedAfterExpiry = BlockerEngineCoordinator.resolveActiveScheduleBlockedPackages(
            schedules = listOf(schedule),
            now = outsideWindowLocalTime,
            monotonicActiveScheduleIds = emptySet()
        )
        assertTrue(blockedAfterExpiry.isEmpty())
    }

    @Test
    fun strictDailyAppLimit_survivesForwardAndBackwardDateJumps_andResetsAfterMonotonicExpiry() {
        val zone = ZoneId.of("UTC")
        val dayOne = LocalDate.of(2026, 12, 9)
        val dayTwo = LocalDate.of(2026, 12, 10)
        val startWallMs = LocalDateTime.of(2026, 12, 9, 18, 0).atZone(zone).toInstant().toEpochMilli()
        val nextMidnightMs = DailyLimitResetHelper.nextMidnightEpochMs(dayOne, zone)
        val lockDurationMs = nextMidnightMs - startWallMs // 6 hours until midnight
        val pkg = "com.google.android.youtube"

        val limit = AppLimitEntity(
            packageName = pkg,
            dailyBudgetMs = 30 * 60_000L,
            isEnabled = true,
            mindfulPauseEnabled = true,
            pauseDurationSec = 4,
            strictLockedUntilMs = nextMidnightMs,
            emergencyMinutesUsedToday = 0,
            lastResetDayKey = dayOne.toString()
        )
        val policy = AppLimitPolicy(
            packageName = pkg,
            maxEmergencyUses = 0,
            emergencyUsesUsedToday = 0,
            showRemindersBeforeLimit = true,
            strictMode = true,
            lastResetDayKey = dayOne.toString()
        )

        DirectBootLockStore.upsertAppLimitStrictLock(
            context = context,
            packageName = pkg,
            durationMs = lockDurationMs,
            nowElapsedMs = 50_000L,
            nowWallMs = startWallMs,
            bootCount = 4,
            isWallClockTrusted = true
        )

        // 1) User advances device date to tomorrow (+12h wall jump) while only 10m elapsed monotonically
        val forwardWallMs = nextMidnightMs + 6L * 3_600_000L
        val monotonicActiveAfterForward = DirectBootLockStore.isAppLimitStrictLockActive(
            context = context,
            packageName = pkg,
            nowElapsedMs = 50_000L + 10 * 60_000L,
            nowWallMs = forwardWallMs,
            bootCount = 4,
            isWallClockTrusted = false
        )
        assertTrue("Monotonic APP_LIMIT lock must stay active after +12h date jump", monotonicActiveAfterForward)

        val reconciledDuringTamper = DailyLimitResetHelper.reconcileAppLimit(
            limit = limit,
            today = dayTwo,
            nowMs = forwardWallMs,
            monotonicLockActive = monotonicActiveAfterForward
        )
        assertEquals(nextMidnightMs, reconciledDuringTamper.strictLockedUntilMs)
        assertEquals(dayOne.toString(), reconciledDuringTamper.lastResetDayKey)
        assertTrue(
            DailyLimitResetHelper.isStrictLockedForToday(
                limit = reconciledDuringTamper,
                policy = policy,
                today = dayTwo,
                nowMs = forwardWallMs,
                monotonicLockActive = monotonicActiveAfterForward
            )
        )
        assertTrue(
            DailyLimitResetHelper.isLimitModificationLockedToday(
                limit = reconciledDuringTamper,
                policy = policy,
                usedTodayMs = 0L,
                today = dayTwo,
                nowMs = forwardWallMs,
                monotonicLockActive = monotonicActiveAfterForward
            )
        )

        // 2) Verify tamper flag was persisted in DirectBootLockStore
        val doc = (DirectBootLockStore.readDocument(context) as DirectBootReadResult.Valid).document
        val storedSnap = doc.active.single { it.lockId == DirectBootLockStore.appLimitLockId(pkg) }
        assertTrue("Clock jump must persist clockTampered=true on APP_LIMIT snapshot", storedSnap.clockTampered)

        // 3) Backward date jump (-24h) also keeps lock active
        val monotonicActiveAfterBackward = DirectBootLockStore.isAppLimitStrictLockActive(
            context = context,
            packageName = pkg,
            nowElapsedMs = 50_000L + 20 * 60_000L,
            nowWallMs = startWallMs - 24L * 3_600_000L,
            bootCount = 4,
            isWallClockTrusted = false
        )
        assertTrue("Monotonic APP_LIMIT lock must stay active after backward date jump", monotonicActiveAfterBackward)

        // 4) Once 6h monotonic duration expires, lock clears and calendar day resets normally
        val monotonicActiveAfterExpiry = DirectBootLockStore.isAppLimitStrictLockActive(
            context = context,
            packageName = pkg,
            nowElapsedMs = 50_000L + lockDurationMs,
            nowWallMs = nextMidnightMs + 60_000L,
            bootCount = 4,
            isWallClockTrusted = true
        )
        assertFalse("Monotonic APP_LIMIT lock must expire after durationMs elapses", monotonicActiveAfterExpiry)

        val reconciledAfterExpiry = DailyLimitResetHelper.reconcileAppLimit(
            limit = limit,
            today = dayTwo,
            nowMs = nextMidnightMs + 60_000L,
            monotonicLockActive = monotonicActiveAfterExpiry
        )
        assertEquals(0L, reconciledAfterExpiry.strictLockedUntilMs)
        assertEquals(dayTwo.toString(), reconciledAfterExpiry.lastResetDayKey)
        assertFalse(
            DailyLimitResetHelper.isLimitModificationLockedToday(
                limit = reconciledAfterExpiry,
                policy = policy,
                usedTodayMs = 0L,
                today = dayTwo,
                nowMs = nextMidnightMs + 60_000L,
                monotonicLockActive = monotonicActiveAfterExpiry
            )
        )
    }

    @Test
    fun legacyDirectBootSnapshotJson_defaultsClockTamperedToFalse() {
        val prefs = context.getSharedPreferences("gemvault_legacy_tamper_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val legacyJson = """
            [
              {
                "lockId": "schedule_9",
                "sourceType": "SCHEDULE",
                "sourceId": "9",
                "startWallMs": 1700000000000,
                "startElapsedRealtimeMs": 10000,
                "lastKnownElapsedRealtimeMs": 20000,
                "lastKnownWallMs": 1700000010000,
                "durationMs": 3600000,
                "bootCountAtStart": 2,
                "accumulatedPreRebootMs": 0,
                "hideHomeScreen": false,
                "blockSplitScreen": true,
                "blockFloatingWindow": true,
                "uninstallProtected": true
              }
            ]
        """.trimIndent()
        prefs.edit().putString(DirectBootLockStore.KEY_LOCKS_JSON, legacyJson).commit()

        val read = DirectBootLockStore.readDocument(prefs)
        assertTrue(read is DirectBootReadResult.Valid)
        val snap = (read as DirectBootReadResult.Valid).document.active.single()
        assertFalse("Legacy JSON without clockTampered must default to false", snap.clockTampered)
    }
}

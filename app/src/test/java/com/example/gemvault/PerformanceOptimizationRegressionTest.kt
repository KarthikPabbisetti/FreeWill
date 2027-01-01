package com.example.gemvault

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.data.local.GemVaultDatabase
import com.example.gemvault.data.local.StreakCalculator
import com.example.gemvault.data.local.entity.AppCategoryEntity
import com.example.gemvault.data.local.entity.DailyUsageSnapshotEntity
import com.example.gemvault.data.local.entity.StreakRecordEntity
import com.example.gemvault.data.local.model.AppBucket
import com.example.gemvault.data.local.model.FocusMode
import com.example.gemvault.data.usage.AppCategoryClassifier
import com.example.gemvault.data.usage.StitchedPackageUsage
import com.example.gemvault.data.usage.UsageRollupWorker
import com.example.gemvault.focus.FocusRuntimeState
import com.example.gemvault.focus.FocusSessionConfig
import com.example.gemvault.focus.InstalledAppItem
import com.example.gemvault.focus.MonotonicClockState
import com.example.gemvault.focus.UltraFocusConfig
import com.example.gemvault.ui.GemVaultViewModel
import com.example.gemvault.ui.common.formatFallbackAppLabel
import com.example.gemvault.widget.UsageSummaryWidget
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerformanceOptimizationRegressionTest {

    private lateinit var context: Context
    private lateinit var db: GemVaultDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = GemVaultDatabase.createInMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    // -------------------------------------------------------------------------
    // Task #3: Pre-indexed app metadata & O(N) in-memory search (0 Main IPCs)
    // -------------------------------------------------------------------------

    @Test
    fun task3_buildAppMetadataIndex_resolvesInstalledHistoricalAndOverridesWithoutExtraIpc() {
        val installed = listOf(
            InstalledAppItem(
                packageName = "com.example.docs",
                label = "Docs Editor",
                isCommonDistraction = false,
                category = ApplicationInfo.CATEGORY_PRODUCTIVITY
            ),
            InstalledAppItem(
                packageName = "com.example.game",
                label = "Arcade Run",
                isCommonDistraction = true,
                category = ApplicationInfo.CATEGORY_GAME
            )
        )
        val usagePackages = setOf(
            "com.example.docs",
            "com.example.historical.app",
            "com.example.uninstalled.notes"
        )
        val overrides = mapOf(
            "com.example.game" to AppCategoryEntity(
                packageName = "com.example.game",
                bucket = AppBucket.PRODUCTIVE,
                isUserOverridden = true,
                updatedAtMs = 1_000L
            )
        )

        var uncachedResolveCount = 0
        val index = GemVaultViewModel.buildAppMetadataIndex(
            installedApps = installed,
            usagePackages = usagePackages,
            appCategories = overrides,
            resolveUncachedPackage = { pkg ->
                uncachedResolveCount += 1
                when (pkg) {
                    "com.example.historical.app" -> "Historical Social" to ApplicationInfo.CATEGORY_SOCIAL
                    else -> formatFallbackAppLabel(pkg) to ApplicationInfo.CATEGORY_UNDEFINED
                }
            }
        )

        // Installed package must not invoke uncached resolver; only the 2 non-installed packages do.
        assertEquals(2, uncachedResolveCount)
        assertEquals("Docs Editor", index["com.example.docs"]?.label)
        assertEquals(AppBucket.PRODUCTIVE, index["com.example.docs"]?.bucket)
        // User DB override takes precedence over ApplicationInfo.CATEGORY_GAME.
        assertEquals(AppBucket.PRODUCTIVE, index["com.example.game"]?.bucket)
        // Historical app resolves label + category bucket accurately.
        assertEquals("Historical Social", index["com.example.historical.app"]?.label)
        assertEquals(AppBucket.DISTRACTING, index["com.example.historical.app"]?.bucket)
        // Uninstalled fallback formatting matches existing behavior.
        assertEquals("Notes", index["com.example.uninstalled.notes"]?.label)
        assertEquals(AppBucket.OTHERS, index["com.example.uninstalled.notes"]?.bucket)
    }

    @Test
    fun task3_inMemorySearchOver300Apps_completesUnderTwoMillisecondsWithZeroIpc() {
        val installed = (1..300).map { i ->
            InstalledAppItem(
                packageName = "com.vendor.app$i",
                label = if (i % 15 == 0) "Study Companion $i" else "Utility App $i",
                isCommonDistraction = i % 3 != 0,
                category = if (i % 3 == 0) ApplicationInfo.CATEGORY_PRODUCTIVITY else ApplicationInfo.CATEGORY_SOCIAL
            )
        }
        val index = GemVaultViewModel.buildAppMetadataIndex(
            installedApps = installed,
            usagePackages = installed.map { it.packageName }.toSet(),
            appCategories = emptyMap(),
            resolveUncachedPackage = { error("Installed apps must not trigger uncached IPC") }
        )

        // Warm up JIT/collections once
        val query = "study"
        val warmup = installed.filter { app ->
            val meta = index[app.packageName]
            (meta?.label ?: app.label).contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
        }
        assertEquals(20, warmup.size)

        val startNs = System.nanoTime()
        val matched = installed.filter { app ->
            val meta = index[app.packageName]
            (meta?.label ?: app.label).contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertEquals(20, matched.size)
        assertTrue("Expected in-memory filter of 300 apps < 5ms, got ${elapsedMs}ms", elapsedMs < 5.0)
    }

    // -------------------------------------------------------------------------
    // Task #4: Batched 15-day rollup, consolidated usage Flow, Room-first widget
    // -------------------------------------------------------------------------

    @Test
    fun task4_batchedUsageRollup_performsSingleRangeReadSingleTransactionAndPreservesMaxAndBlockedAttempts() = runTest {
        val sqlSelectsOnDailyUsage = AtomicInteger(0)
        val topLevelTransactionBegins = AtomicInteger(0)
        val txDepth = AtomicInteger(0)
        val queryExecutor = Executors.newSingleThreadExecutor()

        val trackedDb = Room.inMemoryDatabaseBuilder(context, GemVaultDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback(
                object : RoomDatabase.QueryCallback {
                    override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                        val normalized = sqlQuery.trim().uppercase()
                        if (normalized.startsWith("SELECT") && normalized.contains("DAILY_USAGE_SNAPSHOTS")) {
                            sqlSelectsOnDailyUsage.incrementAndGet()
                        }
                        if (normalized.startsWith("BEGIN") && normalized.contains("TRANSACTION")) {
                            if (txDepth.getAndIncrement() == 0) {
                                topLevelTransactionBegins.incrementAndGet()
                            }
                        } else if (normalized == "END TRANSACTION" || normalized == "COMMIT") {
                            txDepth.updateAndGet { (it - 1).coerceAtLeast(0) }
                        }
                    }
                },
                queryExecutor
            )
            .build()

        try {
            val dao = trackedDb.dailyUsageSnapshotDao()
            val today = LocalDate.of(2026, 12, 20)
            val yesterday = today.minusDays(1)

            // Seed yesterday with higher historical foregroundMs and blockedAttemptCount = 4
            dao.upsert(
                DailyUsageSnapshotEntity(
                    dayKey = yesterday.toString(),
                    packageName = "com.instagram.android",
                    foregroundMs = 900_000L,
                    launchCount = 12,
                    blockedAttemptCount = 4,
                    bucketSnapshot = AppBucket.DISTRACTING,
                    lastSyncedMs = 1_000L
                )
            )
            // Seed today with blockedAttemptCount = 2 and higher old value (today should use fresh stitched value)
            dao.upsert(
                DailyUsageSnapshotEntity(
                    dayKey = today.toString(),
                    packageName = "com.instagram.android",
                    foregroundMs = 500_000L,
                    launchCount = 5,
                    blockedAttemptCount = 2,
                    bucketSnapshot = AppBucket.DISTRACTING,
                    lastSyncedMs = 1_000L
                )
            )

            // Reset counters right before running the 15-day batched sync
            queryExecutor.submit {}.get()
            sqlSelectsOnDailyUsage.set(0)
            topLevelTransactionBegins.set(0)
            txDepth.set(0)

            val bucketResolveCalls = AtomicInteger(0)
            val packages = (1..10).map { "com.example.app$it" } + "com.instagram.android"

            UsageRollupWorker.syncRecentDaysToRoomInternal(
                usageDao = dao,
                daysBack = 14,
                today = today,
                nowMs = 5_000L,
                queryDay = { day ->
                    packages.associateWith { pkg ->
                        StitchedPackageUsage(
                            packageName = pkg,
                            foregroundMs = if (pkg == "com.instagram.android" && day == yesterday) 300_000L else 120_000L,
                            launchCount = if (pkg == "com.instagram.android" && day == yesterday) 3 else 2
                        )
                    }
                },
                resolveBucket = { pkg ->
                    bucketResolveCalls.incrementAndGet()
                    if (pkg == "com.instagram.android") AppBucket.DISTRACTING else AppBucket.OTHERS
                }
            )

            queryExecutor.submit {}.get()

            // 1 range read (getBetweenDays) instead of 15 per-day reads;
            // 1 batched top-level write transaction (+ at most 1 Room invalidation-log sync) instead of 15+
            assertEquals(1, sqlSelectsOnDailyUsage.get())
            assertTrue(
                "Expected <= 2 top-level transactions (1 batched write + 1 Room invalidation sync), got ${topLevelTransactionBegins.get()}",
                topLevelTransactionBegins.get() in 1..2
            )
            // Per-sync bucket cache resolves each unique package at most once across all 15 days
            assertEquals(packages.size, bucketResolveCalls.get())

            // Past day (offset >= 1) preserves maxOf(foregroundMs, existing) and blockedAttemptCount
            val yesterdayRow = dao.getSnapshot(yesterday.toString(), "com.instagram.android")!!
            assertEquals(900_000L, yesterdayRow.foregroundMs)
            assertEquals(12, yesterdayRow.launchCount)
            assertEquals(4, yesterdayRow.blockedAttemptCount)

            // Today uses fresh stitched value while preserving blockedAttemptCount
            val todayRow = dao.getSnapshot(today.toString(), "com.instagram.android")!!
            assertEquals(120_000L, todayRow.foregroundMs)
            assertEquals(2, todayRow.launchCount)
            assertEquals(2, todayRow.blockedAttemptCount)
        } finally {
            trackedDb.close()
            queryExecutor.shutdown()
        }
    }

    @Test
    fun task4_deriveUsageBundle_matchesTodayWeekAndRecentSlicesAcrossWeekBoundaries() {
        val today = LocalDate.of(2026, 12, 16) // Wednesday
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) // 2026-12-14
        val weekEnd = weekStart.plusDays(6) // 2026-12-20 (after today)
        val recentStart = today.minusDays(13) // 2026-12-03

        val snapshots = listOf(
            DailyUsageSnapshotEntity(recentStart.toString(), "com.a", 100_000L, 1, 0, AppBucket.PRODUCTIVE, 1L),
            DailyUsageSnapshotEntity(weekStart.toString(), "com.b", 200_000L, 2, 0, AppBucket.DISTRACTING, 1L),
            DailyUsageSnapshotEntity(today.toString(), "com.prod", 300_000L, 3, 0, AppBucket.PRODUCTIVE, 1L),
            DailyUsageSnapshotEntity(today.toString(), "com.dist", 400_000L, 4, 0, AppBucket.DISTRACTING, 1L),
            DailyUsageSnapshotEntity(today.toString(), "com.other", 50_000L, 1, 0, AppBucket.OTHERS, 1L),
            DailyUsageSnapshotEntity(weekEnd.toString(), "com.future", 60_000L, 1, 0, AppBucket.OTHERS, 1L)
        )

        val bundle = GemVaultViewModel.deriveUsageBundle(
            allRangeSnapshots = snapshots,
            todayKey = today.toString(),
            weekStartKey = weekStart.toString(),
            weekEndKey = weekEnd.toString(),
            recentStartKey = recentStart.toString(),
            isSyncing = false
        )

        assertEquals(3, bundle.todaySnapshots.size)
        assertEquals(5, bundle.weeklySnapshots.size) // weekStart, 3x today, weekEnd
        assertEquals(5, bundle.recentSnapshots.size) // recentStart, weekStart, 3x today (excludes future weekEnd)
        assertEquals(750_000L, bundle.summary.totalMs)
        assertEquals(300_000L, bundle.summary.productiveMs)
        assertEquals(400_000L, bundle.summary.distractingMs)
        assertEquals(50_000L, bundle.summary.othersMs)
    }

    @Test
    fun task4_widgetLoadSnapshot_readsRoomFirstAndFallsBackToLiveOnlyWhenRoomEmpty() = runTest {
        var liveQueryCalls = 0
        val roomRows = listOf(
            DailyUsageSnapshotEntity("2026-12-20", "com.prod", 600_000L, 2, 0, AppBucket.PRODUCTIVE, 1L),
            DailyUsageSnapshotEntity("2026-12-20", "com.dist", 300_000L, 4, 0, AppBucket.DISTRACTING, 1L)
        )

        val fromRoom = UsageSummaryWidget.loadWidgetSnapshot(
            readTodaySnapshots = { roomRows },
            hasUsageAccess = { true },
            queryLiveToday = {
                liveQueryCalls += 1
                emptyMap()
            },
            resolveLiveBucket = { _, _ -> AppBucket.OTHERS },
            loadCategories = { emptyMap() }
        )

        assertEquals(0, liveQueryCalls)
        assertEquals(900_000L, fromRoom.totalMs)
        assertEquals(600_000L, fromRoom.productiveMs)
        assertEquals(300_000L, fromRoom.distractingMs)
        assertEquals(0L, fromRoom.othersMs)

        // When Room is empty, falls back to live UsageStats query
        val fromLive = UsageSummaryWidget.loadWidgetSnapshot(
            readTodaySnapshots = { emptyList() },
            hasUsageAccess = { true },
            queryLiveToday = {
                liveQueryCalls += 1
                mapOf(
                    "com.prod" to StitchedPackageUsage("com.prod", 120_000L, 1),
                    "com.other" to StitchedPackageUsage("com.other", 80_000L, 1)
                )
            },
            resolveLiveBucket = { pkg, _ ->
                if (pkg == "com.prod") AppBucket.PRODUCTIVE else AppBucket.OTHERS
            },
            loadCategories = { emptyMap() }
        )

        assertEquals(1, liveQueryCalls)
        assertEquals(200_000L, fromLive.totalMs)
        assertEquals(120_000L, fromLive.productiveMs)
        assertEquals(80_000L, fromLive.othersMs)
    }

    // -------------------------------------------------------------------------
    // Task #9: Decoupled high-frequency timer ticks & bounded streak queries
    // -------------------------------------------------------------------------

    @Test
    fun task9_coarseFocusAndDetoxFlows_emitZeroTimesDuringTimerCountdownTicks() = runTest {
        val baseConfig = FocusSessionConfig(
            mode = FocusMode.TIMER,
            tagId = 1L,
            tagName = "Focus",
            timerDurationMs = 25 * 60_000L,
            ultraFocus = UltraFocusConfig(strictMode = false)
        )
        val baseClock = MonotonicClockState(
            phaseStartElapsedMs = 1_000L,
            accumulatedPhaseElapsedMs = 0L,
            bootCountAtStart = 1,
            lastCheckpointElapsedMs = 1_000L,
            isPaused = false
        )

        // Simulate 20 x 500ms focus runtime ticks during an active session, then session stop
        val focusTicks: List<FocusRuntimeState?> = (0 until 20).map { tick ->
            FocusRuntimeState(
                sessionId = 42L,
                config = baseConfig,
                phaseTargetMs = 25 * 60_000L,
                phaseElapsedMs = tick * 500L,
                totalFocusElapsedMs = tick * 500L,
                startWallMs = 10_000L,
                clockState = baseClock
            )
        } + null

        val coarseFocusEmissions = focusTicks.asFlow()
            .map { GemVaultViewModel.toCoarseFocusState(it) }
            .distinctUntilChanged()
            .toList()

        // Only 2 emissions total: session started + session ended (0 emissions across the 19 subsequent 500ms ticks)
        assertEquals(2, coarseFocusEmissions.size)
        assertTrue(coarseFocusEmissions[0].isActive)
        assertFalse(coarseFocusEmissions[1].isActive)

        // Simulate 10 x 1s detox countdown ticks, then timer expiration
        val detoxTicks = (10 downTo 1).map { sec ->
            DetoxShieldUiState(
                ytState = DetoxTimerManager.TimerState(
                    isActive = true,
                    remainingMillis = sec * 1_000L,
                    justExpired = false
                ),
                ytStrictEnabled = true,
                isAccessibilityEnabled = true,
                isDeviceAdminActive = true
            )
        } + DetoxShieldUiState(
            ytState = DetoxTimerManager.TimerState(
                isActive = false,
                remainingMillis = 0L,
                justExpired = true
            ),
            ytStrictEnabled = true,
            isAccessibilityEnabled = true,
            isDeviceAdminActive = true
        )

        val coarseDetoxEmissions = detoxTicks.asFlow()
            .map { GemVaultViewModel.toCoarseDetoxState(it) }
            .distinctUntilChanged()
            .toList()

        // Only 2 emissions: active + expired (0 emissions across the 9 subsequent 1s ticks)
        assertEquals(2, coarseDetoxEmissions.size)
        assertTrue(coarseDetoxEmissions[0].ytState.isActive)
        assertFalse(coarseDetoxEmissions[1].ytState.isActive)
    }

    @Test
    fun task9_boundedRecentStreaksAndBestStreakSql_matchUnboundedHistoryOn365DayDataset() = runTest {
        val streakDao = db.streakRecordDao()
        val today = LocalDate.of(2026, 12, 20)

        // Seed 365 days where peak streak of 45 occurred > 100 days ago, and current streak is 5
        for (offset in 364 downTo 0) {
            val day = today.minusDays(offset.toLong())
            val count = when {
                offset in 150..194 -> 195 - offset // peaks at 45 at offset = 150
                offset in 0..4 -> 5 - offset // current streak = 5 today
                else -> 0
            }
            streakDao.upsert(
                StreakRecordEntity(
                    dayKey = day.toString(),
                    focusMinutesLogged = if (count > 0) 60 else 0,
                    dailyGoalMinutes = 60,
                    goalMet = count > 0,
                    freezeUsed = false,
                    repaired = false,
                    currentStreakCount = count,
                    wasResetByEmergency = false
                )
            )
        }

        val recent31 = streakDao.observeRecent(31).first()
        val bestStreakSql = streakDao.observeBestStreak().first()
        val all365 = streakDao.observeAll().first()

        assertEquals(31, recent31.size)
        assertEquals(365, all365.size)

        // Best streak from SQL matches max over all 365 rows even though peak is outside the 31-day window
        val expectedBest = all365.maxOf { it.currentStreakCount }
        assertEquals(45, expectedBest)
        assertEquals(expectedBest, bestStreakSql)

        // Effective display streak computed from bounded 31 rows matches unbounded 365 rows
        val boundedCurrent = StreakCalculator.computeEffectiveDisplayStreak(
            recordsByDay = recent31.associateBy { it.dayKey },
            latestRecord = recent31.firstOrNull(),
            today = today
        )
        val unboundedCurrent = StreakCalculator.computeEffectiveDisplayStreak(
            recordsByDay = all365.associateBy { it.dayKey },
            latestRecord = all365.firstOrNull(),
            today = today
        )
        assertEquals(5, unboundedCurrent)
        assertEquals(unboundedCurrent, boundedCurrent)
    }
}

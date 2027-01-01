package com.example.gemvault

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.gemvault.blocker.BlockerEngineCoordinator
import com.example.gemvault.blocker.BlockerRulesSnapshot
import com.example.gemvault.data.local.DirectBootLockSnapshot
import com.example.gemvault.data.local.DirectBootLockStore
import com.example.gemvault.data.local.DirectBootReadResult
import com.example.gemvault.data.local.EffectiveLockProjection
import com.example.gemvault.data.local.EffectiveLockStateSource
import com.example.gemvault.data.local.GemVaultDatabase
import com.example.gemvault.data.local.LockInstanceKey
import com.example.gemvault.data.local.LockOwnerKey
import com.example.gemvault.data.local.LockTerminalReason
import com.example.gemvault.data.local.entity.StrictLockStateEntity
import com.example.gemvault.data.local.resolvedInstanceId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InspectionCachingAndSnapshottingTest {

    private lateinit var context: Context
    private lateinit var db: GemVaultDatabase
    private lateinit var coordinator: BlockerEngineCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        DirectBootLockStore.clearForTest(context)
        DetoxTimerManager.resetBootCountCacheForTest()
        db = Room.inMemoryDatabaseBuilder(context, GemVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val fakeSource = object : EffectiveLockStateSource {
            override val effectiveLocks: StateFlow<EffectiveLockProjection> =
                MutableStateFlow(EffectiveLockProjection(generation = 1L, ready = true, locks = emptyList()))
        }
        coordinator = BlockerEngineCoordinator.createForTest(
            context = context,
            database = db,
            effectiveLockSource = fakeSource
        )
    }

    @After
    fun tearDown() {
        BlockerEngineCoordinator.closeForTest(coordinator)
        DirectBootLockStore.clearForTest(context)
        DetoxTimerManager.resetBootCountCacheForTest()
        db.close()
    }

    private fun sampleSnapshot(
        lockId: String = "active_focus_session",
        sourceType: String = "FOCUS_SESSION",
        sourceId: String = "42",
        startWallMs: Long = System.currentTimeMillis() - 10_000L,
        startElapsedMs: Long = 1_000L,
        durationMs: Long = 3_600_000L,
        bootCount: Int = 7,
        hideHomeScreen: Boolean = true,
        blockSplitScreen: Boolean = true,
        blockFloatingWindow: Boolean = false,
        uninstallProtected: Boolean = true,
        instanceId: String = "focus-42-inst-1"
    ) = DirectBootLockSnapshot(
        lockId = lockId,
        sourceType = sourceType,
        sourceId = sourceId,
        startWallMs = startWallMs,
        startElapsedRealtimeMs = startElapsedMs,
        lastKnownElapsedRealtimeMs = startElapsedMs + 5_000L,
        lastKnownWallMs = startWallMs + 5_000L,
        durationMs = durationMs,
        bootCountAtStart = bootCount,
        accumulatedPreRebootMs = 0L,
        hideHomeScreen = hideHomeScreen,
        blockSplitScreen = blockSplitScreen,
        blockFloatingWindow = blockFloatingWindow,
        uninstallProtected = uninstallProtected,
        instanceId = instanceId
    )

    private fun DirectBootLockSnapshot.toEntity() = StrictLockStateEntity(
        lockId = lockId,
        sourceType = sourceType,
        sourceId = sourceId,
        startWallMs = startWallMs,
        startElapsedRealtimeMs = startElapsedRealtimeMs,
        durationMs = durationMs,
        bootCountAtStart = bootCountAtStart,
        accumulatedPreRebootMs = accumulatedPreRebootMs,
        hideHomeScreen = hideHomeScreen,
        blockSplitScreen = blockSplitScreen,
        blockFloatingWindow = blockFloatingWindow,
        uninstallProtected = uninstallProtected
    )

    @Test
    fun bootCount_queriesSettingsGlobalOncePerProcessAndCachesNonNegativeValue() {
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 12)
        DetoxTimerManager.resetBootCountCacheForTest()

        assertEquals(12, DetoxTimerManager.getCurrentBootCount(context))
        assertEquals(1, DetoxTimerManager.bootCountQueryCountForTest.get())

        // Repeated calls hit the @Volatile process cache without touching Settings.Global again.
        repeat(50) {
            assertEquals(12, DetoxTimerManager.getCurrentBootCount(context))
        }
        assertEquals(1, DetoxTimerManager.bootCountQueryCountForTest.get())

        // Reset helper clears cache so a fresh lookup occurs.
        DetoxTimerManager.resetBootCountCacheForTest()
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 13)
        assertEquals(13, DetoxTimerManager.getCurrentBootCount(context))
        assertEquals(1, DetoxTimerManager.bootCountQueryCountForTest.get())
    }

    @Test
    fun bootCount_doesNotCacheNegativeOrSecurityExceptionAndRecovers() {
        DetoxTimerManager.resetBootCountCacheForTest()
        var mode = 0
        DetoxTimerManager.bootCountReaderForTest = {
            when (mode) {
                0 -> throw SecurityException("transient startup error")
                1 -> -1
                else -> 9
            }
        }

        // SecurityException returns -1 and is NOT cached.
        assertEquals(-1, DetoxTimerManager.getCurrentBootCount(context))
        assertEquals(1, DetoxTimerManager.bootCountQueryCountForTest.get())

        // Negative result returns -1 and is NOT cached.
        mode = 1
        assertEquals(-1, DetoxTimerManager.getCurrentBootCount(context))
        assertEquals(2, DetoxTimerManager.bootCountQueryCountForTest.get())

        // Subsequent valid result IS cached.
        mode = 2
        assertEquals(9, DetoxTimerManager.getCurrentBootCount(context))
        assertEquals(3, DetoxTimerManager.bootCountQueryCountForTest.get())

        // Further calls hit cache and do not invoke reader again.
        repeat(20) {
            assertEquals(9, DetoxTimerManager.getCurrentBootCount(context))
        }
        assertEquals(3, DetoxTimerManager.bootCountQueryCountForTest.get())
    }

    @Test
    fun directBootLockStore_cachesDocumentAndInvalidatesImmediatelyOnEveryWriteAndClear() {
        val snap1 = sampleSnapshot(blockSplitScreen = true, blockFloatingWindow = false)
        DirectBootLockStore.upsertActiveAtomic(context, snap1)
        DirectBootLockStore.resetParseCountForTest()

        // First loadAll parses once and populates cache.
        val first = DirectBootLockStore.loadAll(context)
        assertEquals(1, first.size)
        assertTrue(first.single().blockSplitScreen)
        assertFalse(first.single().blockFloatingWindow)
        assertEquals(1, DirectBootLockStore.parseCountForTest)

        // Subsequent loadAll / readDocument / evaluateActiveLocks hit the cache (0 reparses).
        repeat(25) {
            val loaded = DirectBootLockStore.loadAll(context)
            assertEquals(1, loaded.size)
            assertTrue(DirectBootLockStore.readDocument(context) is DirectBootReadResult.Valid)
        }
        assertEquals(1, DirectBootLockStore.parseCountForTest)

        // Toggle strict flags via upsertLock -> cache invalidates immediately.
        val toggledEntity = snap1.copy(blockSplitScreen = false, blockFloatingWindow = true).toEntity()
        DirectBootLockStore.upsertLock(context, toggledEntity)
        val afterToggle = DirectBootLockStore.loadAll(context)
        assertEquals(1, afterToggle.size)
        assertFalse(afterToggle.single().blockSplitScreen)
        assertTrue(afterToggle.single().blockFloatingWindow)
        val parsesAfterToggle = DirectBootLockStore.parseCountForTest
        assertTrue(parsesAfterToggle > 1)

        // Cache hit again after toggle.
        DirectBootLockStore.loadAll(context)
        assertEquals(parsesAfterToggle, DirectBootLockStore.parseCountForTest)

        // Terminate instance -> cache invalidates immediately and lock is gone.
        val toggledSnap = afterToggle.single()
        val key = LockInstanceKey(
            LockOwnerKey(toggledSnap.lockId, toggledSnap.sourceType, toggledSnap.sourceId),
            toggledSnap.resolvedInstanceId()
        )
        DirectBootLockStore.terminateInstanceAtomic(
            context,
            key,
            LockTerminalReason.COMPLETED,
            terminalWallMs = System.currentTimeMillis()
        )
        assertTrue(DirectBootLockStore.loadAll(context).isEmpty())

        // Retire terminal record -> cache invalidates immediately.
        DirectBootLockStore.retireTerminalRecordAtomic(context, key)
        val docAfterRetire = DirectBootLockStore.readDocument(context) as DirectBootReadResult.Valid
        assertTrue(docAfterRetire.document.terminals.isEmpty())

        // Reconcile expiration -> cache invalidates immediately.
        val expiring = sampleSnapshot(
            lockId = "expiring_lock",
            startWallMs = 1_000L,
            startElapsedMs = 100L,
            durationMs = 500L,
            bootCount = 7,
            instanceId = "exp-1"
        )
        DirectBootLockStore.upsertActiveAtomic(context, expiring)
        assertEquals(1, DirectBootLockStore.loadAll(context).size)
        DirectBootLockStore.reconcileAll(
            context = context,
            currentElapsedMs = 10_000L,
            nowWallMs = 50_000L,
            currentBootCount = 7
        )
        assertTrue(DirectBootLockStore.loadAll(context).isEmpty())

        // clearForTest invalidates both DirectBootLockStore cache and DetoxTimerManager boot count cache.
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
        assertEquals(7, DetoxTimerManager.getCurrentBootCount(context))
        assertEquals(1, DetoxTimerManager.bootCountQueryCountForTest.get())

        DirectBootLockStore.clearForTest(context)
        assertEquals(0, DetoxTimerManager.bootCountQueryCountForTest.get())
        assertEquals(DirectBootReadResult.Missing, DirectBootLockStore.readDocument(context))
    }

    @Test
    fun directBootLockStore_neverCachesCorruptOrUnsupportedVersion_andBypassesCustomPrefs() {
        val defaultPrefs = DirectBootLockStore.prefs(context)

        // Corrupt state is not cached across external repair.
        defaultPrefs.edit()
            .putInt(DirectBootLockStore.KEY_METADATA_VERSION, DirectBootLockStore.METADATA_VERSION)
            .putString(DirectBootLockStore.KEY_LOCKS_JSON, "{corrupt")
            .putString(DirectBootLockStore.KEY_TERMINALS_JSON, "[]")
            .commit()
        assertTrue(DirectBootLockStore.readDocument(context) is DirectBootReadResult.Corrupt)

        defaultPrefs.edit()
            .putInt(DirectBootLockStore.KEY_METADATA_VERSION, DirectBootLockStore.METADATA_VERSION)
            .putString(DirectBootLockStore.KEY_LOCKS_JSON, "[]")
            .putString(DirectBootLockStore.KEY_TERMINALS_JSON, "[]")
            .commit()
        assertTrue(DirectBootLockStore.readDocument(context) is DirectBootReadResult.Valid)

        // UnsupportedVersion is not cached across external repair.
        DirectBootLockStore.clearForTest(context)
        defaultPrefs.edit()
            .putInt(DirectBootLockStore.KEY_METADATA_VERSION, 99)
            .putString(DirectBootLockStore.KEY_LOCKS_JSON, "[]")
            .putString(DirectBootLockStore.KEY_TERMINALS_JSON, "[]")
            .commit()
        assertEquals(
            DirectBootReadResult.UnsupportedVersion(99),
            DirectBootLockStore.readDocument(context)
        )

        defaultPrefs.edit()
            .putInt(DirectBootLockStore.KEY_METADATA_VERSION, DirectBootLockStore.METADATA_VERSION)
            .putString(DirectBootLockStore.KEY_LOCKS_JSON, "[]")
            .putString(DirectBootLockStore.KEY_TERMINALS_JSON, "[]")
            .commit()
        assertTrue(DirectBootLockStore.readDocument(context) is DirectBootReadResult.Valid)

        // Custom test SharedPreferences bypasses the cache on every readDocument(prefs) call.
        val customPrefs = context.getSharedPreferences("custom_bypass_test_prefs", Context.MODE_PRIVATE)
        customPrefs.edit()
            .putInt(DirectBootLockStore.KEY_METADATA_VERSION, DirectBootLockStore.METADATA_VERSION)
            .putString(DirectBootLockStore.KEY_LOCKS_JSON, "[]")
            .putString(DirectBootLockStore.KEY_TERMINALS_JSON, "[]")
            .commit()
        DirectBootLockStore.resetParseCountForTest()
        assertTrue(DirectBootLockStore.readDocument(customPrefs) is DirectBootReadResult.Valid)
        assertTrue(DirectBootLockStore.readDocument(customPrefs) is DirectBootReadResult.Valid)
        assertEquals(2, DirectBootLockStore.parseCountForTest)
    }

    @Test
    fun coordinatorGuards_matchIdenticallyWithAndWithoutSnapshotAcrossToggleAndExpiration() {
        val bootCount = 5
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, bootCount)
        DetoxTimerManager.resetBootCountCacheForTest()

        val nowElapsed = maxOf(SystemClock.elapsedRealtime(), 50_000L)
        val nowWall = System.currentTimeMillis()
        val inactiveDetox = DetoxTimerManager.TimerState(isActive = false, remainingMillis = 0L, justExpired = false)
        val storage = DetoxTimerManager.SharedPrefsStorage(
            context.getSharedPreferences("detox_parity_test", Context.MODE_PRIVATE)
        )

        val activeSnap = sampleSnapshot(
            startWallMs = nowWall - 5_000L,
            startElapsedMs = 0L,
            durationMs = 600_000L,
            bootCount = bootCount,
            hideHomeScreen = true,
            blockSplitScreen = true,
            blockFloatingWindow = false,
            uninstallProtected = true
        )
        val activeEntity = activeSnap.toEntity()
        DirectBootLockStore.upsertActiveAtomic(context, activeSnap)
        BlockerEngineCoordinator.setSnapshotForTest(
            coordinator,
            BlockerRulesSnapshot(isInitialized = true, strictLocks = listOf(activeEntity))
        )

        val snapshot = coordinator.snapshotActiveStrictLocks(
            nowElapsedMs = nowElapsed,
            nowWallMs = nowWall,
            bootCount = bootCount
        )
        assertEquals(
            coordinator.isStrictModeActive(inactiveDetox, inactiveDetox, storage),
            coordinator.isStrictModeActive(inactiveDetox, inactiveDetox, storage, snapshot)
        )
        assertEquals(
            coordinator.isUninstallProtectedNow(ytDetoxStrict = false, igDetoxStrict = false),
            coordinator.isUninstallProtectedNow(ytDetoxStrict = false, igDetoxStrict = false, activeLocks = snapshot)
        )
        assertEquals(
            coordinator.isSplitScreenBlockedNow(),
            coordinator.isSplitScreenBlockedNow(snapshot)
        )
        assertEquals(
            coordinator.isFloatingWindowBlockedNow(),
            coordinator.isFloatingWindowBlockedNow(snapshot)
        )
        assertEquals(
            coordinator.isHideHomeScreenActive(),
            coordinator.isHideHomeScreenActive(snapshot)
        )
        assertTrue(coordinator.isStrictModeActive(inactiveDetox, inactiveDetox, storage, snapshot))
        assertTrue(coordinator.isUninstallProtectedNow(false, false, snapshot))
        assertTrue(coordinator.isSplitScreenBlockedNow(snapshot))
        assertFalse(coordinator.isFloatingWindowBlockedNow(snapshot))
        assertTrue(coordinator.isHideHomeScreenActive(snapshot))

        // After expiration, both uncached and snapshotted paths immediately return false.
        val expiredSnap = activeSnap.copy(
            startWallMs = 1_000L,
            startElapsedRealtimeMs = 100L,
            lastKnownElapsedRealtimeMs = 200L,
            lastKnownWallMs = 1_100L,
            durationMs = 500L
        )
        val expiredEntity = expiredSnap.toEntity()
        DirectBootLockStore.upsertActiveAtomic(context, expiredSnap)
        BlockerEngineCoordinator.setSnapshotForTest(
            coordinator,
            BlockerRulesSnapshot(isInitialized = true, strictLocks = listOf(expiredEntity))
        )
        val expiredSnapshot = coordinator.snapshotActiveStrictLocks(
            nowElapsedMs = nowElapsed + 10_000L,
            nowWallMs = nowWall + 10_000L,
            bootCount = bootCount
        )
        assertTrue(expiredSnapshot.isEmpty())
        assertFalse(coordinator.isStrictModeActive(inactiveDetox, inactiveDetox, storage, expiredSnapshot))
        assertFalse(coordinator.isUninstallProtectedNow(false, false, expiredSnapshot))
        assertFalse(coordinator.isSplitScreenBlockedNow(expiredSnapshot))
        assertFalse(coordinator.isFloatingWindowBlockedNow(expiredSnapshot))
        assertFalse(coordinator.isHideHomeScreenActive(expiredSnapshot))
    }

    @Test
    fun benchmark_1000SimulatedInspectionPasses_beforeVsAfterCachingAndSnapshotting() {
        val bootCount = 11
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, bootCount)

        val nowElapsed = maxOf(SystemClock.elapsedRealtime(), 50_000L)
        val nowWall = System.currentTimeMillis()
        val inactiveDetox = DetoxTimerManager.TimerState(isActive = false, remainingMillis = 0L, justExpired = false)
        val storage = DetoxTimerManager.SharedPrefsStorage(
            context.getSharedPreferences("detox_bench_test", Context.MODE_PRIVATE)
        )

        // Seed realistic active locks + terminal tombstones.
        val activeLocks = listOf(
            sampleSnapshot(
                lockId = "active_focus_session",
                sourceType = "FOCUS_SESSION",
                sourceId = "101",
                startWallMs = nowWall - 30_000L,
                startElapsedMs = 0L,
                durationMs = 3_600_000L,
                bootCount = bootCount,
                hideHomeScreen = true,
                blockSplitScreen = true,
                blockFloatingWindow = false,
                uninstallProtected = true,
                instanceId = "focus-101"
            ),
            sampleSnapshot(
                lockId = "schedule_12",
                sourceType = "SCHEDULE",
                sourceId = "12",
                startWallMs = nowWall - 20_000L,
                startElapsedMs = 0L,
                durationMs = 7_200_000L,
                bootCount = bootCount,
                hideHomeScreen = false,
                blockSplitScreen = false,
                blockFloatingWindow = true,
                uninstallProtected = true,
                instanceId = "sched-12"
            )
        )
        activeLocks.forEach { DirectBootLockStore.upsertActiveAtomic(context, it) }
        repeat(8) { idx ->
            val key = LockInstanceKey(
                LockOwnerKey("old_lock_$idx", "FOCUS_SESSION", "$idx"),
                "inst-old-$idx"
            )
            DirectBootLockStore.terminateInstanceAtomic(
                context,
                key,
                LockTerminalReason.EXPIRED,
                terminalWallMs = nowWall - 100_000L - idx
            )
        }

        BlockerEngineCoordinator.setSnapshotForTest(
            coordinator,
            BlockerRulesSnapshot(
                isInitialized = true,
                strictLocks = activeLocks.map { it.toEntity() }
            )
        )

        val iterations = 1_000

        // --- Baseline (simulating pre-fix behavior: uncached BOOT_COUNT + uncached document + 5 independent activeStrictLocks calls per pass) ---
        DirectBootLockStore.resetParseCountForTest()
        DetoxTimerManager.resetBootCountCacheForTest()
        var baselineBootQueries = 0
        val baselineStartNs = System.nanoTime()
        var baselineResults = BooleanArray(5)
        repeat(iterations) {
            // Simulate uncached bootCount at top of runInspection
            DetoxTimerManager.resetBootCountCacheForTest()
            DetoxTimerManager.getCurrentBootCount(context)
            baselineBootQueries += DetoxTimerManager.bootCountQueryCountForTest.get()

            // Each of the 5 coordinator checks previously reparsed DE JSON and re-queried BOOT_COUNT.
            val checks = arrayOf(
                { coordinator.isStrictModeActive(inactiveDetox, inactiveDetox, storage) },
                { coordinator.isUninstallProtectedNow(false, false) },
                { coordinator.isSplitScreenBlockedNow() },
                { coordinator.isFloatingWindowBlockedNow() },
                { coordinator.isHideHomeScreenActive() }
            )
            for (i in checks.indices) {
                DirectBootLockStore.invalidateCacheForTest()
                DetoxTimerManager.resetBootCountCacheForTest()
                baselineResults[i] = checks[i]()
                baselineBootQueries += DetoxTimerManager.bootCountQueryCountForTest.get()
            }
        }
        val baselineElapsedMs = (System.nanoTime() - baselineStartNs) / 1_000_000.0
        val baselineParses = DirectBootLockStore.parseCountForTest

        // --- Post-fix (cached BOOT_COUNT + cached document + single per-pass lock snapshot) ---
        DirectBootLockStore.invalidateCacheForTest()
        DirectBootLockStore.resetParseCountForTest()
        DetoxTimerManager.resetBootCountCacheForTest()

        val postFixStartNs = System.nanoTime()
        var postFixResults = BooleanArray(5)
        repeat(iterations) {
            val resolvedBoot = DetoxTimerManager.getCurrentBootCount(context)
            val snap = coordinator.snapshotActiveStrictLocks(
                nowElapsedMs = SystemClock.elapsedRealtime(),
                bootCount = resolvedBoot
            )
            postFixResults[0] = coordinator.isStrictModeActive(inactiveDetox, inactiveDetox, storage, snap)
            postFixResults[1] = coordinator.isUninstallProtectedNow(false, false, snap)
            postFixResults[2] = coordinator.isSplitScreenBlockedNow(snap)
            postFixResults[3] = coordinator.isFloatingWindowBlockedNow(snap)
            postFixResults[4] = coordinator.isHideHomeScreenActive(snap)
        }
        val postFixElapsedMs = (System.nanoTime() - postFixStartNs) / 1_000_000.0
        val postFixParses = DirectBootLockStore.parseCountForTest
        val postFixBootQueries = DetoxTimerManager.bootCountQueryCountForTest.get()

        println(
            "BENCHMARK_1000_INSPECTIONS: " +
                "baseline_parses=$baselineParses, post_fix_parses=$postFixParses, " +
                "baseline_boot_queries=$baselineBootQueries, post_fix_boot_queries=$postFixBootQueries, " +
                "baseline_ms=${"%.2f".format(baselineElapsedMs)}, post_fix_ms=${"%.2f".format(postFixElapsedMs)}"
        )

        // Exact parity across all five guard results.
        assertEquals(baselineResults.toList(), postFixResults.toList())
        assertEquals(listOf(true, true, true, true, true), postFixResults.toList())

        // Baseline: 5 parses * 1000 = 5000, 6 boot queries * 1000 = 6000.
        assertEquals(5_000, baselineParses)
        assertEquals(6_000, baselineBootQueries)

        // Post-fix: 1 startup parse total (0 steady-state parses), 1 startup boot query total (0 steady-state IPCs).
        assertEquals(1, postFixParses)
        assertEquals(1, postFixBootQueries)
    }
}

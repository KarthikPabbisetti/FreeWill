package com.example.gemvault.data.usage

import com.example.gemvault.data.local.DirectBootLockMath
import com.example.gemvault.data.local.DirectBootLockSnapshot
import com.example.gemvault.data.local.entity.AppLimitEntity
import com.example.gemvault.data.local.entity.ShortFormRuleEntity
import com.example.gemvault.data.local.model.AppLimitPolicy
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure calendar-day midnight reset logic ensuring daily usage counters, emergency uses,
 * and daily strict locks reset strictly on [LocalDate] calendar-day boundaries at 00:00 local time,
 * never on a rolling 24-hour cycle, while preventing wall-clock shifts from clearing active
 * monotonic strict locks before their monotonic duration elapses.
 */
object DailyLimitResetHelper {

    fun nextMidnightEpochMs(
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long = today.plusDays(1)
        .atStartOfDay(zoneId)
        .toInstant()
        .toEpochMilli()

    fun isNewCalendarDay(lastResetDayKey: String, today: LocalDate = LocalDate.now()): Boolean =
        lastResetDayKey.isBlank() || today.toString() > lastResetDayKey

    fun isMonotonicStrictLockActive(
        monotonicLock: DirectBootLockSnapshot?,
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int,
        isWallClockTrusted: Boolean = true
    ): Boolean {
        if (monotonicLock == null) return false
        return DirectBootLockMath.reconcile(
            lock = monotonicLock,
            currentElapsedMs = nowElapsedMs,
            nowWallMs = nowWallMs,
            currentBootCount = currentBootCount,
            isWallClockTrusted = isWallClockTrusted
        ).isActive
    }

    fun reconcileAppLimit(
        limit: AppLimitEntity,
        today: LocalDate = LocalDate.now(),
        nowMs: Long = System.currentTimeMillis(),
        monotonicLockActive: Boolean = false
    ): AppLimitEntity {
        val todayKey = today.toString()
        val shouldResetDay = !monotonicLockActive &&
            (limit.lastResetDayKey.isBlank() || todayKey > limit.lastResetDayKey)
        val shouldClearLock = !monotonicLockActive &&
            limit.strictLockedUntilMs > 0L && nowMs >= limit.strictLockedUntilMs
        return when {
            shouldResetDay -> limit.copy(
                emergencyMinutesUsedToday = 0,
                strictLockedUntilMs = if (shouldClearLock) 0L else limit.strictLockedUntilMs,
                lastResetDayKey = todayKey
            )
            shouldClearLock -> limit.copy(strictLockedUntilMs = 0L)
            else -> limit
        }
    }

    fun reconcileShortFormRule(
        rule: ShortFormRuleEntity,
        today: LocalDate = LocalDate.now()
    ): ShortFormRuleEntity {
        val todayKey = today.toString()
        return if (rule.lastResetDayKey.isBlank() || todayKey > rule.lastResetDayKey) {
            rule.copy(
                usedTodayMs = 0L,
                lastResetDayKey = todayKey
            )
        } else {
            rule
        }
    }

    fun effectiveDailyBudgetMs(
        limit: AppLimitEntity,
        today: LocalDate = LocalDate.now(),
        monotonicLockActive: Boolean = false
    ): Long {
        val reconciled = reconcileAppLimit(limit, today, monotonicLockActive = monotonicLockActive)
        val bonusMs = reconciled.emergencyMinutesUsedToday.coerceAtLeast(0).toLong() * 60_000L
        return reconciled.dailyBudgetMs.coerceAtLeast(0L) + bonusMs
    }

    fun isLimitReached(
        limit: AppLimitEntity,
        usedTodayMs: Long,
        today: LocalDate = LocalDate.now(),
        monotonicLockActive: Boolean = false
    ): Boolean {
        if (!limit.isEnabled) return false
        return usedTodayMs >= effectiveDailyBudgetMs(limit, today, monotonicLockActive = monotonicLockActive)
    }

    fun isStrictLockedForToday(
        limit: AppLimitEntity,
        policy: AppLimitPolicy?,
        today: LocalDate = LocalDate.now(),
        nowMs: Long = System.currentTimeMillis(),
        monotonicLockActive: Boolean = false
    ): Boolean {
        if (monotonicLockActive) return true
        val reconciled = reconcileAppLimit(limit, today, nowMs, monotonicLockActive = false)
        return (reconciled.strictLockedUntilMs > nowMs) || (policy?.strictMode == true && reconciled.isEnabled)
    }

    /**
     * Prevents deleting, disabling, or raising budget on a Strict Mode limit once locked today
     * (`strictLockedUntilMs > nowMs`), while an active monotonic strict lock remains,
     * or after reaching its daily limit on a subsequent day.
     */
    fun isLimitModificationLockedToday(
        limit: AppLimitEntity,
        policy: AppLimitPolicy?,
        usedTodayMs: Long,
        today: LocalDate = LocalDate.now(),
        nowMs: Long = System.currentTimeMillis(),
        monotonicLockActive: Boolean = false
    ): Boolean {
        if (monotonicLockActive) return true
        val reconciled = reconcileAppLimit(limit, today, nowMs, monotonicLockActive = false)
        if (reconciled.strictLockedUntilMs > nowMs) return true
        return policy?.strictMode == true &&
            reconciled.isEnabled &&
            usedTodayMs >= effectiveDailyBudgetMs(reconciled, today)
    }
}

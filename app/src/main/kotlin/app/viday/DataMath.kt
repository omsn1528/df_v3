package app.viday

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

data class DayBar(val startMs: Long, val dayLetter: String, val dateLabel: String, val bytes: Long)

/**
 * Pure Kotlin shared calculation engine used identically by the Main App,
 * Home-Screen Widgets, and JVM Unit Tests (Single Source of Truth).
 */
object DataMath {

    fun bytesFrom(value: Float, unit: String, base: Int): Long {
        val b = if (base == 1000) 1000.0 else 1024.0
        val mult = if (unit == "MB") b * b else b * b * b
        return (value.toDouble() * mult).toLong().coerceAtLeast(1L)
    }

    fun formatAmountLabel(value: Float, unit: String): String {
        val txt = if (value == Math.floor(value.toDouble()).toFloat()) value.toInt().toString() else value.toString()
        return "$txt $unit"
    }

    fun formatBytes(bytes: Long, base: Int, hidden: Boolean = false): String {
        if (hidden) return "••••"
        val k = if (base == 1000) 1000.0 else 1024.0
        val safe = bytes.coerceAtLeast(0L)
        val v = safe.toDouble()
        return when {
            v >= k * k * k -> String.format(Locale.US, "%.2f GB", v / (k * k * k))
            v >= k * k -> String.format(Locale.US, "%.1f MB", v / (k * k))
            v >= k -> String.format(Locale.US, "%.0f KB", v / k)
            else -> "$safe B"
        }
    }

    fun spanMin(sm: Int, em: Int): Int {
        val d = em - sm
        return if (d > 0) d else d + 1440
    }

    fun formatDurationMin(mins: Int): String {
        val h = mins / 60
        val m = mins % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    /** Unused quota carried over from prior finished window, capped at 1x baseLimit. */
    fun rolloverBonus(rolloverOn: Boolean, baseLimit: Long, prevLimit: Long?, prevTotal: Long?): Long {
        if (!rolloverOn || prevLimit == null || prevTotal == null) return 0L
        val unused = (prevLimit - prevTotal).coerceAtLeast(0L)
        return minOf(unused, baseLimit.coerceAtLeast(0L))
    }

    fun percentUsed(usedBytes: Long, limitBytes: Long): Int {
        val safeLim = limitBytes.coerceAtLeast(1L)
        val safeUsed = usedBytes.coerceAtLeast(0L)
        return ((safeUsed * 100L) / safeLim).toInt().coerceAtLeast(0)
    }

    fun remainingBytes(usedBytes: Long, limitBytes: Long): Long =
        (limitBytes - usedBytes).coerceAtLeast(0L)

    fun overBytes(usedBytes: Long, limitBytes: Long): Long =
        (usedBytes - limitBytes).coerceAtLeast(0L)

    fun forecastTotal(
        usedBytes: Long,
        elapsedMs: Long,
        windowDurationMs: Long,
        ok: Boolean,
        isLateStart: Boolean
    ): Long? {
        if (!ok || isLateStart || elapsedMs < 30 * 60_000L || windowDurationMs <= 0L) return null
        return (usedBytes.toDouble() * windowDurationMs / elapsedMs).toLong().coerceAtLeast(0L)
    }

    fun daysAndTimeRemaining(nowMs: Long, endMs: Long): Pair<Int, String> {
        val diff = (endMs - nowMs).coerceAtLeast(0L)
        if (diff == 0L) return Pair(0, "Resets soon")
        val totalMins = diff / 60_000L
        val days = (diff / 86_400_000L).toInt()
        val remHours = ((diff % 86_400_000L) / 3_600_000L).toInt()
        val remMins = ((diff % 3_600_000L) / 60_000L).toInt()
        val label = when {
            days >= 2 -> "${days}d left"
            days == 1 -> if (remHours > 0) "1d ${remHours}h left" else "1d left"
            remHours >= 1 -> if (remMins > 0) "${remHours}h ${remMins}m left" else "${remHours}h left"
            totalMins >= 1 -> "${totalMins}m left"
            else -> "< 1m left"
        }
        return Pair(days, label)
    }

    fun dailyTargetBytes(isDailyMode: Boolean, dailyLimitBytes: Long, monthlyLimitBytes: Long, cycleDays: Int): Long {
        return if (isDailyMode) dailyLimitBytes.coerceAtLeast(1L)
        else (monthlyLimitBytes / cycleDays.coerceAtLeast(1)).coerceAtLeast(1L)
    }

    fun calendarDaysBetween(startMs: Long, endMs: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
        val sDate = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
        val eDate = Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
        return ChronoUnit.DAYS.between(sDate, eDate).toInt().coerceAtLeast(1)
    }

    enum class UidProfileKind { NONE, DUAL, WORK }

    fun userIdOf(uid: Int): Int = if (uid >= 100_000) uid / 100_000 else 0

    fun appIdOf(uid: Int): Int = if (uid >= 100_000) uid % 100_000 else uid

    fun profileKindOf(uid: Int): UidProfileKind {
        val u = userIdOf(uid)
        return when {
            u == 999 || u == 95 || u == 96 -> UidProfileKind.DUAL
            u > 0 -> UidProfileKind.WORK
            else -> UidProfileKind.NONE
        }
    }

    fun profileTag(uid: Int): String? = when (profileKindOf(uid)) {
        UidProfileKind.DUAL -> "Dual"
        UidProfileKind.WORK -> "Work"
        UidProfileKind.NONE -> null
    }

    fun formatProfileLabel(baseLabel: String, uid: Int): String {
        val tag = profileTag(uid) ?: return baseLabel
        val trimmed = baseLabel.trim()
        if (trimmed.isEmpty()) return "App ($tag)"
        val suffix = "($tag)"
        return if (trimmed.endsWith(suffix, ignoreCase = true)) trimmed else "$trimmed $suffix"
    }

    fun stripUidPackageSuffix(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim()
        if (t.startsWith("shared:", ignoreCase = true) || t.startsWith("android.uid.", ignoreCase = true)) {
            return null
        }
        val pkg = t.substringBefore(':').substringBefore('@').trim()
        return if (pkg.contains('.') && !pkg.contains(' ')) pkg else null
    }
}


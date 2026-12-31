package app.viday

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

class DataMathTest {

    @Test
    fun bytesFromHandlesBinaryAndDecimalBases() {
        assertEquals(2L * 1024L * 1024L * 1024L, DataMath.bytesFrom(2f, "GB", 1024))
        assertEquals(2L * 1000L * 1000L * 1000L, DataMath.bytesFrom(2f, "GB", 1000))
        assertEquals(500L * 1024L * 1024L, DataMath.bytesFrom(500f, "MB", 1024))
        assertEquals(1_500_000_000L, DataMath.bytesFrom(1.5f, "GB", 1000))
    }

    @Test
    fun formatBytesFormatsAndRespectsPrivacyRedaction() {
        assertEquals("0 B", DataMath.formatBytes(0L, 1024))
        assertEquals("512 B", DataMath.formatBytes(512L, 1024))
        assertEquals("100 KB", DataMath.formatBytes(100L * 1024L, 1024))
        assertEquals("250.0 MB", DataMath.formatBytes(250L * 1024L * 1024L, 1024))
        assertEquals("1.50 GB", DataMath.formatBytes((1.5 * 1024 * 1024 * 1024).toLong(), 1024))
        assertEquals("••••", DataMath.formatBytes(2L * 1024 * 1024 * 1024, 1024, hidden = true))
    }

    @Test
    fun spanMinAndFormatDurationHandleSameAndOvernightSchedules() {
        // Normal day 12:00 AM -> 12:00 AM (0 -> 0) = 24 hours
        assertEquals(1440, DataMath.spanMin(0, 0))
        assertEquals("24h", DataMath.formatDurationMin(DataMath.spanMin(0, 0)))

        // Daytime only 12:00 PM -> 12:00 AM (720 -> 0) = 12 hours
        assertEquals(720, DataMath.spanMin(720, 0))
        assertEquals("12h", DataMath.formatDurationMin(DataMath.spanMin(720, 0)))

        // Morning to night 6:00 AM -> 12:00 AM (360 -> 0) = 18 hours
        assertEquals(1080, DataMath.spanMin(360, 0))
        assertEquals("18h", DataMath.formatDurationMin(DataMath.spanMin(360, 0)))

        // Same-day custom interval 9:30 AM -> 5:45 PM = 8h 15m
        assertEquals(495, DataMath.spanMin(570, 1065))
        assertEquals("8h 15m", DataMath.formatDurationMin(495))
    }

    @Test
    fun rolloverBonusIsZeroWhenDisabledOrExceededAndCappedAtOneBaseLimit() {
        val twoGb = 2L * 1024 * 1024 * 1024
        assertEquals(0L, DataMath.rolloverBonus(false, twoGb, twoGb, 0L))
        assertEquals(0L, DataMath.rolloverBonus(true, twoGb, twoGb, twoGb + 100L))
        assertEquals(twoGb / 2, DataMath.rolloverBonus(true, twoGb, twoGb, twoGb / 2))
        // Capped at baseLimit even if previous window had a huge rolled-over allowance
        assertEquals(twoGb, DataMath.rolloverBonus(true, twoGb, twoGb * 3, 0L))
    }

    @Test
    fun percentRemainingOverAndForecastMatchSharedMath() {
        val lim = 2_000L
        assertEquals(75, DataMath.percentUsed(1_500L, lim))
        assertEquals(500L, DataMath.remainingBytes(1_500L, lim))
        assertEquals(0L, DataMath.overBytes(1_500L, lim))

        assertEquals(125, DataMath.percentUsed(2_500L, lim))
        assertEquals(0L, DataMath.remainingBytes(2_500L, lim))
        assertEquals(500L, DataMath.overBytes(2_500L, lim))

        // Forecast returns null before 30 minutes elapsed or on late start
        assertNull(DataMath.forecastTotal(500L, 29 * 60_000L, 12 * 3_600_000L, ok = true, isLateStart = false))
        assertNull(DataMath.forecastTotal(500L, 60 * 60_000L, 12 * 3_600_000L, ok = true, isLateStart = true))
        // Halfway through window -> doubles
        assertEquals(
            1_000L,
            DataMath.forecastTotal(500L, 6 * 3_600_000L, 12 * 3_600_000L, ok = true, isLateStart = false)
        )
    }

    @Test
    fun daysRemainingAndDailyTargetsAreAccurate() {
        val now = 1_700_000_000_000L
        assertEquals(Pair(3, "3d left"), DataMath.daysAndTimeRemaining(now, now + 3 * 86_400_000L + 3_600_000L))
        assertEquals(Pair(1, "1d 4h left"), DataMath.daysAndTimeRemaining(now, now + 86_400_000L + 4 * 3_600_000L))
        assertEquals(Pair(0, "5h 30m left"), DataMath.daysAndTimeRemaining(now, now + 5 * 3_600_000L + 30 * 60_000L))
        assertEquals(Pair(0, "Resets soon"), DataMath.daysAndTimeRemaining(now, now))

        val days = DataMath.calendarDaysBetween(now, now + 30 * 86_400_000L, ZoneOffset.UTC)
        assertEquals(30, days)
        assertEquals(1_000_000_000L, DataMath.dailyTargetBytes(false, 2_000_000_000L, 30_000_000_000L, days))
        assertEquals(2_000_000_000L, DataMath.dailyTargetBytes(true, 2_000_000_000L, 30_000_000_000L, days))
    }

    @Test
    fun dualAndWorkUidClassificationAndFormatting() {
        val miuiDualUid = 999 * 100_000 + 10_234
        val samsungDualUid = 95 * 100_000 + 10_401
        val workUid = 10 * 100_000 + 10_512
        val primaryUid = 10_234

        assertEquals(999, DataMath.userIdOf(miuiDualUid))
        assertEquals(10_234, DataMath.appIdOf(miuiDualUid))
        assertEquals(DataMath.UidProfileKind.DUAL, DataMath.profileKindOf(miuiDualUid))
        assertEquals(DataMath.UidProfileKind.DUAL, DataMath.profileKindOf(samsungDualUid))
        assertEquals(DataMath.UidProfileKind.WORK, DataMath.profileKindOf(workUid))
        assertEquals(DataMath.UidProfileKind.NONE, DataMath.profileKindOf(primaryUid))

        assertEquals("WhatsApp (Dual)", DataMath.formatProfileLabel("WhatsApp", miuiDualUid))
        assertEquals("WhatsApp (Dual)", DataMath.formatProfileLabel("WhatsApp (Dual)", miuiDualUid))
        assertEquals("Slack (Work)", DataMath.formatProfileLabel("Slack", workUid))
        assertEquals("WhatsApp", DataMath.formatProfileLabel("WhatsApp", primaryUid))

        assertEquals("com.whatsapp", DataMath.stripUidPackageSuffix("com.whatsapp:999"))
        assertEquals("com.whatsapp", DataMath.stripUidPackageSuffix("com.whatsapp@999"))
        assertNull(DataMath.stripUidPackageSuffix("android.uid.system:1000"))
        assertNull(DataMath.stripUidPackageSuffix("shared:1000"))
    }
}


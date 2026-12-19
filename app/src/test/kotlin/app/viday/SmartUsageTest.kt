package app.viday

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartUsageTest {

    @Test
    fun normalUsageDoesNotTriggerWhileSustainedOneMbSpikeTriggers() {
        val key = "pkg:com.google.android.youtube"
        var baseline: AppBaseline? = null
        val tracker = ActiveBurstState()
        var wall = 1_700_000_000_000L
        var elapsed = 10_000L

        // Train normal browsing between 50 KB/s and 420 KB/s across 10 intervals
        val normalRatesKb = listOf(40, 120, 260, 420, 180, 90, 310, 480, 140, 210)
        for (kb in normalRatesKb) {
            wall += 3_000L
            elapsed += 3_000L
            val (next, alert) = SmartUsageEngine.observeInterval(
                uid = 10142,
                key = key,
                deltaBytes = kb.toLong() * 1024L * 3L,
                dtSec = 3.0,
                isSystem = false,
                sensitivity = 1,
                nowWallMs = wall,
                nowElapsedMs = elapsed,
                existingBaseline = baseline,
                burstState = tracker
            )
            assertNull("Normal traffic $kb KB/s should not alert", alert)
            baseline = next
        }

        // Single brief 3s burst at ~1.2 MB/s should NOT alert yet (requires sustained >4.5s)
        wall += 3_000L
        elapsed += 3_000L
        val (afterBrief, briefAlert) = SmartUsageEngine.observeInterval(
            uid = 10142,
            key = key,
            deltaBytes = 1_200L * 1024L * 3L,
            dtSec = 3.0,
            isSystem = false,
            sensitivity = 1,
            nowWallMs = wall,
            nowElapsedMs = elapsed,
            existingBaseline = baseline,
            burstState = tracker
        )
        assertNull("Brief 3s burst should not immediately spam user", briefAlert)
        baseline = afterBrief

        // Continued 3s at ~1.2 MB/s (total 6s sustained) SHOULD alert
        wall += 3_000L
        elapsed += 3_000L
        val (afterSustained, sustainedAlert) = SmartUsageEngine.observeInterval(
            uid = 10142,
            key = key,
            deltaBytes = 1_200L * 1024L * 3L,
            dtSec = 3.0,
            isSystem = false,
            sensitivity = 1,
            nowWallMs = wall,
            nowElapsedMs = elapsed,
            existingBaseline = baseline,
            burstState = tracker
        )
        assertNotNull("Sustained ~1.2 MB/s for 6s should trigger alert", sustainedAlert)
        assertTrue(sustainedAlert!!.durationSec >= 5)
        assertTrue(afterSustained.lastAlertWallMs == wall)
    }

    @Test
    fun okFeedbackRaisesToleranceAndAppliesCooldown() {
        val key = "pkg:com.google.android.youtube"
        val baseBefore = AppBaseline(
            key = key,
            emaBps = 200_000.0,
            madBps = 60_000.0,
            sampleCount = 12L
        )
        val prevThresh = SmartUsageEngine.computeTriggerBps(baseBefore, sensitivity = 1, isSystem = false)

        val wall = 1_700_000_050_000L
        val elapsed = 60_000L
        val adapted = SmartUsageEngine.applyOkFeedback(
            existing = baseBefore,
            key = key,
            observedBps = 1_300_000L,
            durationSec = 6,
            sensitivity = 1,
            nowWallMs = wall,
            nowElapsedMs = elapsed
        )
        val newThresh = SmartUsageEngine.computeTriggerBps(adapted, sensitivity = 1, isSystem = false)
        assertTrue("OK feedback should meaningfully raise trigger threshold", newThresh > prevThresh * 1.5)
        assertTrue(adapted.okAllowance > 1.3)

        // Immediately repeating the exact same 1.3 MB/s stream for 6s should NOT re-alert
        val tracker = ActiveBurstState()
        var cur = adapted
        for (step in 1..3) {
            val (next, alert) = SmartUsageEngine.observeInterval(
                uid = 10142,
                key = key,
                deltaBytes = 1_300_000L * 3L,
                dtSec = 3.0,
                isSystem = false,
                sensitivity = 1,
                nowWallMs = wall + step * 3_000L,
                nowElapsedMs = elapsed + step * 3_000L,
                existingBaseline = cur,
                burstState = tracker
            )
            assertNull("Adapted rate inside cooldown should not re-trigger", alert)
            cur = next
        }
    }

    @Test
    fun systemAppsHaveHigherSafetyMarginThanUserApps() {
        val base = AppBaseline(key = "sys:1000", emaBps = 180_000.0, madBps = 50_000.0, sampleCount = 10L)
        val userThresh = SmartUsageEngine.computeTriggerBps(base, sensitivity = 1, isSystem = false)
        val sysThresh = SmartUsageEngine.computeTriggerBps(base, sensitivity = 1, isSystem = true)
        assertTrue(sysThresh > userThresh)
        assertEquals(
            SmartUsageEngine.requiredSustainSec(base, 1, false) + SmartUsageEngine.SYSTEM_EXTRA_SUSTAIN_SEC,
            SmartUsageEngine.requiredSustainSec(base, 1, true),
            0.001
        )
    }
}

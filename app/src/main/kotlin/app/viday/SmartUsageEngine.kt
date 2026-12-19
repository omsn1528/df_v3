package app.viday

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/**
 * Persisted per-app baseline profile for Smart Auto High Data Usage Detection.
 * Stored strictly locally on-device (no cloud dependency).
 */
data class AppBaseline(
    val key: String,
    val emaBps: Double = 0.0,
    val madBps: Double = 0.0,
    val sampleCount: Long = 0L,
    val typicalBurstSec: Double = 2.0,
    val okAllowance: Double = 1.0,
    val alertCountRecent: Int = 0,
    val lastAlertWallMs: Long = 0L,
    val lastAlertElapsedMs: Long = 0L,
    val lastAlertRateBps: Double = 0.0,
    val lastUpdatedWallMs: Long = 0L
)

data class SensitivityProfile(
    val minAbsoluteBps: Double,
    val coldStartBps: Double,
    val spikeMultiplier: Double,
    val deviationSigma: Double,
    val minSustainSec: Double,
    val baseCooldownMs: Long,
    val okCooldownMs: Long
)

data class ActiveBurstState(
    var startElapsedMs: Long = 0L,
    var lastElapsedMs: Long = 0L,
    var burstBytes: Long = 0L,
    var peakBps: Double = 0.0,
    var sustainSec: Double = 0.0
)

data class SpikeAlert(
    val uid: Int,
    val key: String,
    val observedBps: Long,
    val baselineBps: Long,
    val burstBytes: Long,
    val durationSec: Int
)

/**
 * Pure-Kotlin adaptive baseline & sustained-spike detector.
 * Learns each app's typical mobile throughput, deviation, burst duration,
 * and positive ("OK / Allow") feedback while preventing alert fatigue.
 */
object SmartUsageEngine {

    const val MIN_LEARNABLE_BPS = 8_000.0 // Ignore tiny keepalives (~8 KB/s) so active baseline stays realistic
    const val SYSTEM_RATE_MULTIPLIER = 1.45
    const val SYSTEM_EXTRA_SUSTAIN_SEC = 2.0

    fun profileFor(sensitivity: Int): SensitivityProfile = when (sensitivity) {
        0 -> SensitivityProfile( // Conservative
            minAbsoluteBps = 900.0 * 1024.0,
            coldStartBps = 1_280.0 * 1024.0,
            spikeMultiplier = 4.0,
            deviationSigma = 3.6,
            minSustainSec = 6.0,
            baseCooldownMs = 8 * 60_000L,
            okCooldownMs = 30 * 60_000L
        )
        2 -> SensitivityProfile( // Strict
            minAbsoluteBps = 450.0 * 1024.0,
            coldStartBps = 650.0 * 1024.0,
            spikeMultiplier = 2.6,
            deviationSigma = 2.5,
            minSustainSec = 3.5,
            baseCooldownMs = 3 * 60_000L,
            okCooldownMs = 12 * 60_000L
        )
        else -> SensitivityProfile( // Balanced (default)
            minAbsoluteBps = 600.0 * 1024.0,
            coldStartBps = 850.0 * 1024.0,
            spikeMultiplier = 3.2,
            deviationSigma = 3.0,
            minSustainSec = 4.5,
            baseCooldownMs = 5 * 60_000L,
            okCooldownMs = 20 * 60_000L
        )
    }

    /** Computes the adaptive bytes/sec threshold required to trigger an alert for this app. */
    fun computeTriggerBps(
        baseline: AppBaseline?,
        sensitivity: Int,
        isSystem: Boolean
    ): Double {
        val sp = profileFor(sensitivity)
        val sysScale = if (isSystem) SYSTEM_RATE_MULTIPLIER else 1.0
        if (baseline == null || baseline.sampleCount < 6L) {
            val allow = baseline?.okAllowance?.coerceIn(0.85, 8.0) ?: 1.0
            return sp.coldStartBps * allow * sysScale
        }
        val statisticalCap = (baseline.emaBps + sp.deviationSigma * baseline.madBps) * 1.35
        val ratioCap = baseline.emaBps * sp.spikeMultiplier
        val learnedEnvelope = max(max(ratioCap, statisticalCap), sp.minAbsoluteBps)
        val allowance = baseline.okAllowance.coerceIn(0.85, 8.0)
        return max(learnedEnvelope * allowance, sp.minAbsoluteBps * sysScale) * (if (isSystem) 1.25 else 1.0)
    }

    fun requiredSustainSec(
        baseline: AppBaseline?,
        sensitivity: Int,
        isSystem: Boolean
    ): Double {
        val sp = profileFor(sensitivity)
        val burstAdapt = if (baseline != null && baseline.sampleCount >= 8L && baseline.typicalBurstSec > 1.5) {
            (baseline.typicalBurstSec * 0.65).coerceIn(0.0, 4.0)
        } else 0.0
        return sp.minSustainSec + burstAdapt + (if (isSystem) SYSTEM_EXTRA_SUSTAIN_SEC else 0.0)
    }

    /**
     * Evaluates one observed mobile interval for a single app UID.
     * Returns Pair(updatedBaseline, optionalSpikeAlert).
     */
    fun observeInterval(
        uid: Int,
        key: String,
        deltaBytes: Long,
        dtSec: Double,
        isSystem: Boolean,
        sensitivity: Int,
        nowWallMs: Long,
        nowElapsedMs: Long,
        existingBaseline: AppBaseline?,
        burstState: ActiveBurstState
    ): Pair<AppBaseline, SpikeAlert?> {
        val base = existingBaseline ?: AppBaseline(key = key, lastUpdatedWallMs = nowWallMs)
        if (dtSec <= 0.25 || deltaBytes <= 0L) {
            // Traffic stopped: fold any un-alerted micro-burst into typicalBurstSec gently.
            val nextBase = if (burstState.sustainSec >= 1.5) {
                val updatedBurst = base.typicalBurstSec * 0.85 + burstState.sustainSec * 0.15
                base.copy(typicalBurstSec = updatedBurst.coerceIn(1.5, 25.0))
            } else {
                base
            }
            burstState.sustainSec = 0.0
            burstState.burstBytes = 0L
            burstState.peakBps = 0.0
            burstState.startElapsedMs = 0L
            return Pair(nextBase, null)
        }

        val observedBps = deltaBytes.toDouble() / dtSec
        val thresholdBps = computeTriggerBps(base, sensitivity, isSystem)
        val sustainNeededSec = requiredSustainSec(base, sensitivity, isSystem)
        val prof = profileFor(sensitivity)

        val isElevated = observedBps >= thresholdBps
        if (isElevated) {
            if (burstState.startElapsedMs == 0L || nowElapsedMs - burstState.lastElapsedMs > 12_000L) {
                burstState.startElapsedMs = nowElapsedMs
                burstState.burstBytes = deltaBytes
                burstState.peakBps = observedBps
                burstState.sustainSec = dtSec
            } else {
                burstState.burstBytes += deltaBytes
                burstState.peakBps = max(burstState.peakBps, observedBps)
                burstState.sustainSec += dtSec
            }
            burstState.lastElapsedMs = nowElapsedMs

            val cooldownElapsed = if (base.lastAlertElapsedMs > 0L && nowElapsedMs >= base.lastAlertElapsedMs) {
                nowElapsedMs - base.lastAlertElapsedMs
            } else if (base.lastAlertWallMs > 0L && nowWallMs >= base.lastAlertWallMs) {
                nowWallMs - base.lastAlertWallMs
            } else {
                Long.MAX_VALUE
            }

            val recentAlertCount = if (base.lastAlertWallMs > 0L && nowWallMs - base.lastAlertWallMs > 24 * 3_600_000L) {
                0
            } else {
                base.alertCountRecent
            }
            val effectiveCooldown = prof.baseCooldownMs * (1L + (recentAlertCount.coerceAtMost(4)))
            val dramaticEscalation = base.lastAlertRateBps > 0.0 &&
                observedBps >= base.lastAlertRateBps * 3.0 &&
                cooldownElapsed >= 45_000L

            if (burstState.sustainSec >= sustainNeededSec &&
                burstState.burstBytes >= prof.minAbsoluteBps * 2.0 &&
                (cooldownElapsed >= effectiveCooldown || dramaticEscalation)
            ) {
                val triggered = base.copy(
                    alertCountRecent = recentAlertCount + 1,
                    lastAlertWallMs = nowWallMs,
                    lastAlertElapsedMs = nowElapsedMs,
                    lastAlertRateBps = observedBps,
                    lastUpdatedWallMs = nowWallMs
                )
                val alert = SpikeAlert(
                    uid = uid,
                    key = key,
                    observedBps = observedBps.toLong(),
                    baselineBps = max(base.emaBps, prof.minAbsoluteBps * 0.25).toLong(),
                    burstBytes = burstState.burstBytes,
                    durationSec = burstState.sustainSec.toInt().coerceAtLeast(1)
                )
                // Reset current burst accumulator so same surge doesn't immediately re-fire.
                burstState.sustainSec = 0.0
                burstState.burstBytes = 0L
                burstState.peakBps = 0.0
                burstState.startElapsedMs = 0L
                return Pair(triggered, alert)
            }
            return Pair(base, null)
        }

        // Normal or non-anomalous mobile traffic: close any sub-threshold micro-burst & learn baseline.
        var newTypicalBurst = base.typicalBurstSec
        if (burstState.sustainSec >= 1.5) {
            newTypicalBurst = (base.typicalBurstSec * 0.85 + burstState.sustainSec * 0.15).coerceIn(1.5, 25.0)
        }
        burstState.sustainSec = 0.0
        burstState.burstBytes = 0L
        burstState.peakBps = 0.0
        burstState.startElapsedMs = 0L

        if (observedBps < MIN_LEARNABLE_BPS) {
            return Pair(base.copy(typicalBurstSec = newTypicalBurst), null)
        }

        val nextCount = base.sampleCount + 1L
        val nextEma: Double
        val nextMad: Double
        if (base.sampleCount == 0L) {
            nextEma = observedBps
            nextMad = observedBps * 0.25
        } else {
            val alpha = if (base.sampleCount < 15L) 0.14 else 0.06
            // Gently clamp extreme un-alerted outliers during normal baseline training
            val cappedSample = observedBps.coerceAtMost(max(base.emaBps * 3.0, prof.coldStartBps))
            nextEma = base.emaBps + alpha * (cappedSample - base.emaBps)
            nextMad = base.madBps + 0.10 * (abs(cappedSample - nextEma) - base.madBps)
        }
        val decayedAllowance = (base.okAllowance * 0.998).coerceAtLeast(0.85)
        val resetRecent = if (base.lastAlertWallMs > 0L && nowWallMs - base.lastAlertWallMs > 24 * 3_600_000L) {
            0
        } else {
            base.alertCountRecent
        }

        return Pair(
            base.copy(
                emaBps = nextEma,
                madBps = nextMad.coerceAtLeast(12_000.0),
                sampleCount = nextCount,
                typicalBurstSec = newTypicalBurst,
                okAllowance = decayedAllowance,
                alertCountRecent = resetRecent,
                lastUpdatedWallMs = nowWallMs
            ),
            null
        )
    }

    /** Called when user taps "OK" on a high-usage notification — learns intentional pattern & cools down. */
    fun applyOkFeedback(
        existing: AppBaseline?,
        key: String,
        observedBps: Long,
        durationSec: Int,
        sensitivity: Int,
        nowWallMs: Long,
        nowElapsedMs: Long
    ): AppBaseline {
        val base = existing ?: AppBaseline(key = key)
        val prof = profileFor(sensitivity)
        val obs = observedBps.toDouble().coerceAtLeast(prof.minAbsoluteBps * 0.5)
        val newEma = if (base.sampleCount == 0L) obs else max(base.emaBps, base.emaBps * 0.55 + obs * 0.45)
        val newMad = max(base.madBps, abs(obs - newEma) * 0.55).coerceAtLeast(25_000.0)
        val newAllowance = (base.okAllowance * 1.45).coerceIn(1.0, 8.0)
        val newBurst = max(base.typicalBurstSec, durationSec.toDouble()).coerceIn(2.0, 45.0)
        val nextCount = (base.sampleCount + 3L)
        return base.copy(
            emaBps = newEma,
            madBps = newMad,
            sampleCount = nextCount,
            typicalBurstSec = newBurst,
            okAllowance = newAllowance,
            alertCountRecent = (base.alertCountRecent + 1).coerceAtMost(6),
            lastAlertWallMs = nowWallMs,
            lastAlertElapsedMs = nowElapsedMs,
            lastAlertRateBps = obs,
            lastUpdatedWallMs = nowWallMs
        )
    }
}

/**
 * Thread-safe local persistence for learned per-app Smart Detection baselines.
 * Kept in dedicated SharedPreferences capped at 250 active packages to stay fast and low-RAM.
 */
object SmartUsageStore {
    private const val PREF_NAME = "df_smart_baselines"
    private const val KEY_PROFILES = "profiles_v1"
    private const val MAX_PROFILES = 250

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun loadAll(c: Context): MutableMap<String, AppBaseline> {
        val out = HashMap<String, AppBaseline>()
        val raw = sp(c).getString(KEY_PROFILES, null) ?: return out
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val j = root.optJSONObject(k) ?: continue
                out[k] = AppBaseline(
                    key = k,
                    emaBps = j.optDouble("ema", 0.0).coerceAtLeast(0.0),
                    madBps = j.optDouble("mad", 0.0).coerceAtLeast(0.0),
                    sampleCount = j.optLong("cnt", 0L).coerceAtLeast(0L),
                    typicalBurstSec = j.optDouble("bst", 2.0).coerceIn(1.0, 60.0),
                    okAllowance = j.optDouble("ok", 1.0).coerceIn(0.75, 8.0),
                    alertCountRecent = j.optInt("ac", 0).coerceIn(0, 20),
                    lastAlertWallMs = j.optLong("aw", 0L).coerceAtLeast(0L),
                    lastAlertElapsedMs = 0L, // Monotonic elapsed time is session-scoped across reboots
                    lastAlertRateBps = j.optDouble("ar", 0.0).coerceAtLeast(0.0),
                    lastUpdatedWallMs = j.optLong("uw", 0L).coerceAtLeast(0L)
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    @Synchronized
    fun saveAll(c: Context, map: Map<String, AppBaseline>) {
        val entries = if (map.size > MAX_PROFILES) {
            map.entries.sortedByDescending { it.value.lastUpdatedWallMs }.take(MAX_PROFILES)
        } else {
            map.entries
        }
        val root = JSONObject()
        for ((k, b) in entries) {
            val j = JSONObject()
            j.put("ema", b.emaBps)
            j.put("mad", b.madBps)
            j.put("cnt", b.sampleCount)
            j.put("bst", b.typicalBurstSec)
            j.put("ok", b.okAllowance)
            j.put("ac", b.alertCountRecent)
            j.put("aw", b.lastAlertWallMs)
            j.put("ar", b.lastAlertRateBps)
            j.put("uw", b.lastUpdatedWallMs)
            root.put(k, j)
        }
        sp(c).edit().putString(KEY_PROFILES, root.toString()).apply()
    }

    @Synchronized
    fun recordOkFeedback(
        c: Context,
        key: String,
        observedBps: Long,
        durationSec: Int
    ) {
        val all = loadAll(c)
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val updated = SmartUsageEngine.applyOkFeedback(
            all[key],
            key,
            observedBps,
            durationSec,
            P.smartDetectSensitivity(c),
            nowWall,
            nowElapsed
        )
        all[key] = updated
        saveAll(c, all)
    }

    @Synchronized
    fun learnedCount(c: Context): Int = loadAll(c).size

    @Synchronized
    fun clearAll(c: Context) {
        sp(c).edit().remove(KEY_PROFILES).apply()
    }
}

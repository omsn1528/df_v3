package app.viday

import android.annotation.SuppressLint
import android.app.usage.NetworkStats
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.SubscriptionManager

/**
 * Battery-friendly, strictly mobile-only adaptive anomaly detector.
 * Gated by ConnectivityManager so Wi-Fi usage NEVER triggers detection or polling.
 */
object SmartMonitorController {

    private const val FAST_MOBILE_MS = 3_000L
    private const val BG_MOBILE_MS = 15_000L
    private const val NORMAL_LEARN_PULSE_MS = 30_000L
    private const val CANDIDATE_TOTAL_BPS = 180_000L

    @Volatile
    private var started = false

    @Volatile
    private var cellularOnlyActive = false

    private var appCtx: Context? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var netCallbackRegistered = false

    // Fast total-mobile traffic delta state (monotonic elapsedRealtime)
    private var lastTotalRxTx: Long = -1L
    private var lastSampleElapsed: Long = 0L
    private var lastUidProbeWall: Long = 0L
    private var lastUidProbeElapsed: Long = 0L
    private var prevNetQueryTotal: Long = -1L
    private var prevUidTotals = HashMap<Int, Long>()

    // Learned baseline cache & per-UID active burst trackers
    private var baselines: MutableMap<String, AppBaseline>? = null
    private val burstTrackers = HashMap<Int, ActiveBurstState>()
    private val uidMetaCache = HashMap<Int, Pair<String, Boolean>>() // uid -> (pkgOrKey, isSystem)
    private val uidLabelCache = HashMap<Int, Pair<String, String?>>() // uid -> (displayName, pkgName)

    private val pollRunnable = Runnable { pollTick() }

    private val defaultNetCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshNetworkState()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            refreshNetworkState()
        }

        override fun onLost(network: Network) {
            refreshNetworkState()
        }
    }

    @Synchronized
    fun sync(c: Context) {
        val ctx = c.applicationContext
        appCtx = ctx
        val want = P.smartDetectOn(ctx) && Eng.netMode(ctx) && Eng.canNotify(ctx)
        if (!want) {
            stopInternal()
            return
        }
        if (!started) {
            startInternal(ctx)
        } else {
            refreshNetworkState()
        }
    }

    private fun startInternal(ctx: Context) {
        started = true
        val t = HandlerThread("DataFlowSmartDetect").apply { start() }
        workerThread = t
        workerHandler = Handler(t.looper)

        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null && !netCallbackRegistered) {
            try {
                cm.registerDefaultNetworkCallback(defaultNetCallback)
                netCallbackRegistered = true
            } catch (_: Exception) {
                netCallbackRegistered = false
            }
        }
        refreshNetworkState()
    }

    @Synchronized
    private fun stopInternal() {
        if (!started && !netCallbackRegistered) return
        started = false
        cellularOnlyActive = false
        val ctx = appCtx
        if (ctx != null && netCallbackRegistered) {
            try {
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(defaultNetCallback)
            } catch (_: Exception) {
            }
            netCallbackRegistered = false
        }
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        resetTransientState()
    }

    private fun resetTransientState() {
        lastTotalRxTx = -1L
        lastSampleElapsed = 0L
        lastUidProbeWall = 0L
        lastUidProbeElapsed = 0L
        prevNetQueryTotal = -1L
        prevUidTotals.clear()
        burstTrackers.clear()
    }

    fun isCellularOnlyActive(c: Context): Boolean {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return computeCellularOnly(cm)
    }

    private fun computeCellularOnly(cm: ConnectivityManager): Boolean {
        return try {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            // Hard Wi-Fi & Ethernet exclusion
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            ) {
                return false
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                @Suppress("DEPRECATION")
                val anyWifiConnected = cm.allNetworks.any { net ->
                    val nc = cm.getNetworkCapabilities(net)
                    nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                }
                if (anyWifiConnected) return false
                @Suppress("DEPRECATION")
                return cm.allNetworks.any { net ->
                    val nc = cm.getNetworkCapabilities(net)
                    nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun refreshNetworkState() {
        val ctx = appCtx ?: return
        if (!started || !P.smartDetectOn(ctx)) {
            cellularOnlyActive = false
            workerHandler?.removeCallbacks(pollRunnable)
            return
        }
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val wasMobile = cellularOnlyActive
        val isMobile = computeCellularOnly(cm)
        cellularOnlyActive = isMobile
        val h = workerHandler ?: return
        h.removeCallbacks(pollRunnable)
        if (!isMobile) {
            if (wasMobile) resetTransientState()
            return
        }
        if (!wasMobile) resetTransientState()
        h.post(pollRunnable)
    }

    fun refreshBaselinesFromDisk() {
        val ctx = appCtx ?: return
        baselines = SmartUsageStore.loadAll(ctx)
    }

    @SuppressLint("MissingPermission")
    private fun activeSimBadge(ctx: Context): Int {
        val userSlot = P.simSlot(ctx)
        if (userSlot > 0) return userSlot
        if (Build.VERSION.SDK_INT >= 24 && Eng.hasPhonePermission(ctx)) {
            try {
                val subId = SubscriptionManager.getDefaultDataSubscriptionId()
                if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    val sm = ctx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                    val slotIdx = sm?.getActiveSubscriptionInfo(subId)?.simSlotIndex ?: -1
                    if (slotIdx >= 0) return slotIdx + 1
                }
            } catch (_: Exception) {
            }
        }
        return 0
    }

    private fun nextPollDelay(ctx: Context): Long {
        val interactive = try {
            (ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        } catch (_: Exception) {
            true
        }
        return if (interactive) FAST_MOBILE_MS else BG_MOBILE_MS
    }

    private fun pollTick() {
        val ctx = appCtx ?: return
        val h = workerHandler ?: return
        try {
            if (!started || !P.smartDetectOn(ctx) || !Eng.netMode(ctx) || !Eng.canNotify(ctx)) {
                stopInternal()
                return
            }
            if (!isCellularOnlyActive(ctx)) {
                cellularOnlyActive = false
                resetTransientState()
                return
            }

            val rx = TrafficStats.getMobileRxBytes()
            val tx = TrafficStats.getMobileTxBytes()
            val nowElapsed = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            if (rx < 0L || tx < 0L) {
                h.postDelayed(pollRunnable, nextPollDelay(ctx))
                return
            }
            val curTotal = rx + tx

            if (lastTotalRxTx < 0L || curTotal < lastTotalRxTx || lastSampleElapsed == 0L) {
                lastTotalRxTx = curTotal
                lastSampleElapsed = nowElapsed
                seedUidSnapshot(ctx, nowWall, nowElapsed)
                h.postDelayed(pollRunnable, nextPollDelay(ctx))
                return
            }

            val dtMs = (nowElapsed - lastSampleElapsed).coerceAtLeast(1L)
            val totalBps = ((curTotal - lastTotalRxTx) * 1000L) / dtMs
            lastTotalRxTx = curTotal
            lastSampleElapsed = nowElapsed

            val elapsedSinceUidProbe = nowElapsed - lastUidProbeElapsed
            val elevatedCandidate = totalBps >= CANDIDATE_TOTAL_BPS || burstTrackers.values.any { it.sustainSec > 0.0 }
            val needUidProbe = elevatedCandidate || elapsedSinceUidProbe >= NORMAL_LEARN_PULSE_MS

            if (needUidProbe && elapsedSinceUidProbe >= 1_500L) {
                probeAndEvaluateApps(ctx, nowWall, nowElapsed)
            }
        } catch (_: Exception) {
        }
        if (started && cellularOnlyActive) {
            h.postDelayed(pollRunnable, nextPollDelay(ctx))
        }
    }

    private fun seedUidSnapshot(ctx: Context, nowWall: Long, nowElapsed: Long) {
        val w = Cycle.containing(ctx, nowWall) ?: return
        val res = Eng.netQuery(ctx, w.s, nowWall, ConnectivityManager.TYPE_MOBILE) ?: return
        prevUidTotals.clear()
        for (a in res.apps) prevUidTotals[a.uid] = a.total
        prevNetQueryTotal = res.rx + res.tx
        lastUidProbeWall = nowWall
        lastUidProbeElapsed = nowElapsed
    }

    @Suppress("DEPRECATION")
    private fun probeAndEvaluateApps(ctx: Context, nowWall: Long, nowElapsed: Long) {
        val w = Cycle.containing(ctx, nowWall)
        val qStart = w?.s ?: (nowWall - 3_600_000L)
        if (nowWall <= qStart) return
        val elapsedSinceProbe = (nowElapsed - lastUidProbeElapsed).coerceAtLeast(1000L)
        val res = Eng.netQuery(ctx, qStart, nowWall, ConnectivityManager.TYPE_MOBILE) ?: return
        val curNetTotal = res.rx + res.tx
        // Wait up to 12s during active mobile bursts if OEM NetworkStatsManager hasn't flushed a new bucket yet
        if (prevNetQueryTotal >= 0L && curNetTotal == prevNetQueryTotal && elapsedSinceProbe < 12_000L) {
            return
        }
        prevNetQueryTotal = curNetTotal
        val dtSec = elapsedSinceProbe / 1000.0

        if (baselines == null) baselines = SmartUsageStore.loadAll(ctx)
        val storeMap = baselines!!
        val sens = P.smartDetectSensitivity(ctx)
        var storeDirty = false

        val seenUids = HashSet<Int>()
        for (au in res.apps) {
            if (au.uid == ctx.applicationInfo.uid) continue
            seenUids.add(au.uid)
            val prev = prevUidTotals[au.uid]
            prevUidTotals[au.uid] = au.total
            if (prev == null || au.total < prev) continue // Window reset or first observation

            val delta = au.total - prev
            val (key, isSys) = resolveKeyAndSys(ctx, au.uid)
            if (au.uid == android.os.Process.SYSTEM_UID || key == "uid_0") continue

            val tracker = burstTrackers.getOrPut(au.uid) { ActiveBurstState() }
            val oldBase = storeMap[key]
            val (newBase, alert) = SmartUsageEngine.observeInterval(
                uid = au.uid,
                key = key,
                deltaBytes = delta,
                dtSec = dtSec,
                isSystem = isSys,
                sensitivity = sens,
                nowWallMs = nowWall,
                nowElapsedMs = nowElapsed,
                existingBaseline = oldBase,
                burstState = tracker
            )
            if (newBase != oldBase) {
                storeMap[key] = newBase
                storeDirty = true
            }
            if (alert != null && isCellularOnlyActive(ctx)) {
                val (appName, pkgName) = resolveDisplayAndPkg(ctx, au.uid)
                Eng.sendHighUsageAlert(ctx, alert, appName, pkgName, activeSimBadge(ctx), isTest = false)
            }
        }

        // Cool down burst trackers for UIDs that didn't appear in this slice
        val it = burstTrackers.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in seenUids) {
                if (nowElapsed - e.value.lastElapsedMs > 20_000L) it.remove()
            }
        }

        if (storeDirty) {
            SmartUsageStore.saveAll(ctx, storeMap)
        }
        lastUidProbeWall = nowWall
        lastUidProbeElapsed = nowElapsed
    }

    private fun resolveKeyAndSys(ctx: Context, uid: Int): Pair<String, Boolean> {
        uidMetaCache[uid]?.let { return it }
        val baseUid = DataMath.appIdOf(uid)
        val isSys = baseUid in 0 until 10000 &&
            uid != NetworkStats.Bucket.UID_TETHERING &&
            uid != NetworkStats.Bucket.UID_REMOVED
        val (_, pkg) = resolveDisplayAndPkg(ctx, uid)
        val uId = DataMath.userIdOf(uid)
        val key = if (!pkg.isNullOrBlank()) {
            if (uId > 0) "pkg:$pkg:u$uId" else "pkg:$pkg"
        } else {
            "uid:$uid"
        }
        val pair = Pair(key, isSys)
        uidMetaCache[uid] = pair
        return pair
    }

    private fun resolveDisplayAndPkg(ctx: Context, uid: Int): Pair<String, String?> {
        uidLabelCache[uid]?.let { return it }
        val pm = ctx.packageManager
        val res = when (uid) {
            NetworkStats.Bucket.UID_TETHERING -> Pair("Mobile Hotspot & Tethering", null)
            NetworkStats.Bucket.UID_REMOVED -> Pair("Removed app", null)
            1000 -> Pair("Android System", "android")
            else -> {
                val baseUid = DataMath.appIdOf(uid)
                val chosen = try {
                    pm.getPackagesForUid(uid)?.firstOrNull()
                        ?: DataMath.stripUidPackageSuffix(pm.getNameForUid(uid))
                        ?: (if (uid != baseUid) pm.getPackagesForUid(baseUid)?.firstOrNull()
                            ?: DataMath.stripUidPackageSuffix(pm.getNameForUid(baseUid)) else null)
                } catch (_: Throwable) {
                    null
                }
                if (chosen.isNullOrBlank()) {
                    Pair(DataMath.formatProfileLabel("App $uid", uid), null)
                } else {
                    try {
                        val ai = if (Build.VERSION.SDK_INT >= 33) {
                            pm.getApplicationInfo(chosen, PackageManager.ApplicationInfoFlags.of(0L))
                        } else {
                            @Suppress("DEPRECATION")
                            pm.getApplicationInfo(chosen, 0)
                        }
                        val rawLabel = pm.getApplicationLabel(ai).toString().ifBlank { chosen }
                        Pair(DataMath.formatProfileLabel(rawLabel, uid), chosen)
                    } catch (_: Throwable) {
                        Pair(DataMath.formatProfileLabel(chosen, uid), chosen)
                    }
                }
            }
        }
        uidLabelCache[uid] = res
        return res
    }
}

package app.viday

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import java.time.ZoneId
import kotlin.math.abs

class AppUse(val uid: Int, val rx: Long, val tx: Long, val fg: Long, val bg: Long) {
    val total: Long get() = rx + tx
}

class HourUse(val s: Long, val e: Long, val bytes: Long)

class NetRes(val rx: Long, val tx: Long, val apps: List<AppUse>)

data class SimSlotInfo(
    val slotNumber: Int,
    val label: String,
    val subscriberId: String?
)

/** Usage for the current window. src: 0 = system statistics, 1 = counter snapshots. */
class Usage(
    val win: Win?, val rx: Long, val tx: Long, val src: Int, val flags: Int,
    val unc: Long, val apps: List<AppUse>, val ok: Boolean, val at: Long
) {
    val total: Long get() = rx + tx
}

object Eng {
    const val F_LATE_START = 1
    const val F_REBOOT = 2
    const val F_RESET = 4
    const val F_LATE_END = 8
    const val F_CUT = 16

    private const val TOLERANCE_MS = 120_000L
    const val ONGOING_ID = 998
    const val HIGH_USAGE_CHANNEL = "high_usage"
    const val ACTION_SMART_OK = "app.viday.ACTION_SMART_OK"
    const val ACTION_STOP_APP_DATA = "app.viday.ACTION_STOP_APP_DATA"

    // ---------- permissions / mode ----------

    @Suppress("DEPRECATION")
    fun hasUsageAccess(c: Context): Boolean {
        return try {
            val ao = c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            ao.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) ==
                AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun hasPhonePermission(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /** True when exact figures from Android's own statistics can be used. */
    fun netMode(c: Context): Boolean = Build.VERSION.SDK_INT >= 29 && hasUsageAccess(c)

    @SuppressLint("MissingPermission", "HardwareIds")
    fun activeSims(c: Context): List<SimSlotInfo> {
        if (!hasPhonePermission(c)) return emptyList()
        return try {
            val sm = c.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                ?: return emptyList()
            val tm = c.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val list = sm.activeSubscriptionInfoList ?: return emptyList()
            list.sortedBy { it.simSlotIndex }.map { sub ->
                val slotNum = sub.simSlotIndex + 1
                val carrier = (sub.displayName ?: sub.carrierName ?: "SIM $slotNum").toString().ifBlank { "SIM $slotNum" }
                val subIdStr: String? = try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        null
                    } else {
                        tm?.createForSubscriptionId(sub.subscriptionId)?.subscriberId
                    }
                } catch (_: SecurityException) {
                    null
                } catch (_: Exception) {
                    null
                }
                SimSlotInfo(slotNum, "SIM $slotNum ($carrier)", subIdStr)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Returns Pair(subscriberId, perSimIsolated). If null, Android combines all mobile SIMs. */
    fun resolvedSubscriberId(c: Context, slotOverride: Int = -1): Pair<String?, Boolean> {
        val slot = if (slotOverride in 0..2) slotOverride else P.simSlot(c)
        if (slot == 0) return Pair(null, true)
        val sims = activeSims(c)
        val match = sims.firstOrNull { it.slotNumber == slot }
        return if (match?.subscriberId != null) Pair(match.subscriberId, true) else Pair(null, false)
    }

    // ---------- system network statistics ----------

    @Suppress("DEPRECATION")
    fun netQuery(
        c: Context,
        s: Long,
        e: Long,
        netType: Int = ConnectivityManager.TYPE_MOBILE,
        overrideSubId: String? = null
    ): NetRes? {
        if (e <= s) return NetRes(0, 0, emptyList())
        return try {
            val subId = if (netType == ConnectivityManager.TYPE_MOBILE) {
                overrideSubId ?: resolvedSubscriberId(c).first
            } else {
                null
            }
            val m = c.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
            val map = HashMap<Int, LongArray>()
            var st: NetworkStats? = null
            try {
                st = m.querySummary(netType, subId, s, e)
                val b = NetworkStats.Bucket()
                while (st.hasNextBucket()) {
                    st.getNextBucket(b)
                    if (b.uid == NetworkStats.Bucket.UID_ALL) continue
                    val a = map.getOrPut(b.uid) { LongArray(4) }
                    a[0] += b.rxBytes
                    a[1] += b.txBytes
                    val t = b.rxBytes + b.txBytes
                    if (b.state == NetworkStats.Bucket.STATE_FOREGROUND) a[2] += t
                    else if (b.state == NetworkStats.Bucket.STATE_DEFAULT) a[3] += t
                }
            } finally {
                try { st?.close() } catch (_: Throwable) {}
            }

            // Capture Dual/Clone/Work profile UIDs (uid >= 100_000) if omitted or zeroed by OEM querySummary
            if (Build.VERSION.SDK_INT >= 29) {
                var det: NetworkStats? = null
                try {
                    det = m.queryDetails(netType, subId, s, e)
                    val secMap = HashMap<Int, DoubleArray>()
                    val b = NetworkStats.Bucket()
                    while (det.hasNextBucket()) {
                        det.getNextBucket(b)
                        if (b.uid < 100_000) continue
                        val brx = b.rxBytes.toDouble()
                        val btx = b.txBytes.toDouble()
                        if (brx <= 0.0 && btx <= 0.0) continue
                        val bs = b.startTimeStamp
                        val be = b.endTimeStamp
                        val factor = if (be > bs && (bs < s || be > e)) {
                            val ov = minOf(be, e) - maxOf(bs, s)
                            if (ov <= 0L) 0.0 else ov.toDouble() / (be - bs).toDouble()
                        } else {
                            1.0
                        }
                        if (factor <= 0.0) continue
                        val sr = brx * factor
                        val stx = btx * factor
                        val stot = sr + stx
                        val arr = secMap.getOrPut(b.uid) { DoubleArray(4) }
                        arr[0] += sr
                        arr[1] += stx
                        if (b.state == NetworkStats.Bucket.STATE_FOREGROUND) arr[2] += stot
                        else if (b.state == NetworkStats.Bucket.STATE_DEFAULT) arr[3] += stot
                    }
                    for ((uid, dArr) in secMap) {
                        val existing = map[uid]
                        val existingTotal = if (existing == null) 0L else existing[0] + existing[1]
                        val detRx = dArr[0].toLong().coerceAtLeast(0L)
                        val detTx = dArr[1].toLong().coerceAtLeast(0L)
                        val detTotal = detRx + detTx
                        if (existing == null || detTotal > existingTotal) {
                            map[uid] = longArrayOf(
                                detRx,
                                detTx,
                                dArr[2].toLong().coerceAtLeast(0L),
                                dArr[3].toLong().coerceAtLeast(0L)
                            )
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { det?.close() } catch (_: Throwable) {}
                }
            }

            var rx = 0L
            var tx = 0L
            val apps = ArrayList<AppUse>(map.size)
            for ((uid, a) in map) {
                rx += a[0]; tx += a[1]
                apps.add(AppUse(uid, a[0], a[1], a[2], a[3]))
            }
            NetRes(rx, tx, apps)
        } catch (_: Throwable) {
            null
        }
    }

    /** Batched hourly breakdown across window [w.s, w.e) using a single NetworkStatsManager.queryDetails pass. */
    @Suppress("DEPRECATION")
    fun netQueryWindowHourly(
        c: Context,
        w: Win,
        netType: Int = ConnectivityManager.TYPE_MOBILE
    ): List<Double> {
        val now = System.currentTimeMillis()
        val slots = ArrayList<Win>()
        var s = w.s
        while (s < w.e && slots.size < 48) {
            val e = minOf(s + 3_600_000L, w.e)
            slots.add(Win(s, e))
            s = e
        }
        if (slots.isEmpty()) return emptyList()
        val totals = DoubleArray(slots.size)
        val qEnd = minOf(w.e, now)
        if (qEnd > w.s && netMode(c)) {
            var queried = false
            var st: NetworkStats? = null
            try {
                val subId = if (netType == ConnectivityManager.TYPE_MOBILE) resolvedSubscriberId(c).first else null
                val m = c.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
                st = m.queryDetails(netType, subId, w.s, qEnd)
                queried = true
                val b = NetworkStats.Bucket()
                while (st.hasNextBucket()) {
                    st.getNextBucket(b)
                    val bt = (b.rxBytes + b.txBytes).toDouble()
                    if (bt <= 0.0) continue
                    val bs = b.startTimeStamp
                    val be = b.endTimeStamp
                    if (be <= bs) {
                        for (i in slots.indices) {
                            if (bs >= slots[i].s && bs < slots[i].e) {
                                totals[i] += bt
                                break
                            }
                        }
                    } else {
                        val bDur = (be - bs).toDouble()
                        for (i in slots.indices) {
                            val ov = minOf(be, slots[i].e) - maxOf(bs, slots[i].s)
                            if (ov > 0L) {
                                totals[i] += bt * (ov.toDouble() / bDur)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                if (!queried) {
                    for (i in slots.indices) {
                        if (slots[i].s < now) {
                            val r = netQuery(c, slots[i].s, minOf(slots[i].e, now), netType)
                            totals[i] = ((r?.rx ?: 0L) + (r?.tx ?: 0L)).toDouble()
                        }
                    }
                }
            } finally {
                try { st?.close() } catch (_: Throwable) {}
            }
        }
        return totals.toList()
    }

    /** Hourly breakdown for a specific UID across the window [w.s, w.e). */
    @Suppress("DEPRECATION")
    fun netQueryUidHourly(
        c: Context,
        uid: Int,
        w: Win,
        netType: Int = ConnectivityManager.TYPE_MOBILE
    ): List<HourUse> {
        val now = System.currentTimeMillis()
        val slots = ArrayList<Win>()
        var s = w.s
        while (s < w.e && slots.size < 48) {
            val e = minOf(s + 3_600_000L, w.e)
            slots.add(Win(s, e))
            s = e
        }
        if (slots.isEmpty()) return emptyList()
        val totals = DoubleArray(slots.size)
        val qEnd = minOf(w.e, now)
        if (qEnd > w.s && netMode(c)) {
            var st: NetworkStats? = null
            try {
                val subId = if (netType == ConnectivityManager.TYPE_MOBILE) resolvedSubscriberId(c).first else null
                val m = c.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
                st = m.queryDetailsForUid(netType, subId, w.s, qEnd, uid)
                val b = NetworkStats.Bucket()
                while (st.hasNextBucket()) {
                    st.getNextBucket(b)
                    val bt = (b.rxBytes + b.txBytes).toDouble()
                    if (bt <= 0.0) continue
                    val bs = b.startTimeStamp
                    val be = b.endTimeStamp
                    if (be <= bs) {
                        for (i in slots.indices) {
                            if (bs >= slots[i].s && bs < slots[i].e) {
                                totals[i] += bt
                                break
                            }
                        }
                    } else {
                        val bDur = (be - bs).toDouble()
                        for (i in slots.indices) {
                            val ov = minOf(be, slots[i].e) - maxOf(bs, slots[i].s)
                            if (ov > 0L) {
                                totals[i] += bt * (ov.toDouble() / bDur)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { st?.close() } catch (_: Throwable) {}
            }
        }
        return slots.indices.map { i -> HourUse(slots[i].s, slots[i].e, totals[i].toLong().coerceAtLeast(0L)) }
    }

    /** Daily breakdown for a specific UID across multi-day ranges [w.s, w.e) (e.g. This month / Previous month). */
    @Suppress("DEPRECATION")
    fun netQueryUidDaily(
        c: Context,
        uid: Int,
        w: Win,
        netType: Int = ConnectivityManager.TYPE_MOBILE
    ): List<HourUse> {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val slots = Cycle.daysInRange(w).map { d ->
            val ds = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val de = d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            Win(maxOf(w.s, ds), minOf(w.e, de))
        }.filter { it.e > it.s }
        if (slots.isEmpty()) return emptyList()
        val totals = DoubleArray(slots.size)
        val qEnd = minOf(w.e, now)
        if (qEnd > w.s && netMode(c)) {
            var st: NetworkStats? = null
            try {
                val subId = if (netType == ConnectivityManager.TYPE_MOBILE) resolvedSubscriberId(c).first else null
                val m = c.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
                st = m.queryDetailsForUid(netType, subId, w.s, qEnd, uid)
                val b = NetworkStats.Bucket()
                while (st.hasNextBucket()) {
                    st.getNextBucket(b)
                    val bt = (b.rxBytes + b.txBytes).toDouble()
                    if (bt <= 0.0) continue
                    val bs = b.startTimeStamp
                    val be = b.endTimeStamp
                    if (be <= bs) {
                        for (i in slots.indices) {
                            if (bs >= slots[i].s && bs < slots[i].e) {
                                totals[i] += bt
                                break
                            }
                        }
                    } else {
                        val bDur = (be - bs).toDouble()
                        for (i in slots.indices) {
                            val ov = minOf(be, slots[i].e) - maxOf(bs, slots[i].s)
                            if (ov > 0L) totals[i] += bt * (ov.toDouble() / bDur)
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { st?.close() } catch (_: Throwable) {}
            }
        }
        return slots.indices.map { i -> HourUse(slots[i].s, slots[i].e, totals[i].toLong().coerceAtLeast(0L)) }
    }

    // ---------- counter snapshots (fallback) ----------

    private fun bootCount(c: Context): Int =
        try { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1) } catch (_: Exception) { -1 }

    private fun clearSession(c: Context) {
        P.sp(c).edit().putLong("ts_s", 0L).putLong("ts_e", 0L).putLong("ts_rx", 0L).putLong("ts_tx", 0L)
            .putInt("ts_fl", 0).putLong("ts_unc", 0L).apply()
    }

    @Synchronized
    fun trafficSample(c: Context) {
        val sp = P.sp(c)
        val now = System.currentTimeMillis()
        val rx = TrafficStats.getMobileRxBytes()
        val tx = TrafficStats.getMobileTxBytes()
        if (rx < 0 || tx < 0) {
            sp.edit().putBoolean("ts_na", true).apply()
            return
        }
        sp.edit().putBoolean("ts_na", false).apply()
        val boot = bootCount(c)
        val el = SystemClock.elapsedRealtime()
        var s = sp.getLong("ts_s", 0L)
        if (s != 0L) {
            val end = sp.getLong("ts_e", 0L)
            var aR = sp.getLong("ts_rx", 0L)
            var aT = sp.getLong("ts_tx", 0L)
            var fl = sp.getInt("ts_fl", 0)
            var unc = sp.getLong("ts_unc", 0L)
            var dR = rx - sp.getLong("ts_lr", 0L)
            var dT = tx - sp.getLong("ts_lt", 0L)
            val lb = sp.getInt("ts_lb", -1)
            val reboot = (boot != -1 && lb != -1 && boot != lb) || el < sp.getLong("ts_le", 0L)
            if (reboot) {
                dR = rx; dT = tx; fl = fl or F_REBOOT
            } else if (dR < 0 || dT < 0) {
                dR = 0; dT = 0; fl = fl or F_RESET
            }
            if (now > end) {
                if (now - end <= TOLERANCE_MS) {
                    aR += dR; aT += dT
                } else {
                    unc += dR + dT; fl = fl or F_LATE_END
                }
                if (!netMode(c)) {
                    Db.get(c).save(Day(s, end, aR, aT, P.effectiveLimitBytes(c, s), 1, fl, unc, 0))
                }
                clearSession(c)
                s = 0L
            } else {
                aR += dR; aT += dT
                sp.edit().putLong("ts_rx", aR).putLong("ts_tx", aT).putInt("ts_fl", fl).putLong("ts_unc", unc).apply()
            }
        }
        if (s == 0L) {
            val w = Cycle.containing(c, now)
            if (w != null) {
                sp.edit().putLong("ts_s", w.s).putLong("ts_e", w.e).putLong("ts_rx", 0L).putLong("ts_tx", 0L)
                    .putInt("ts_fl", if (now - w.s > TOLERANCE_MS) F_LATE_START else 0).putLong("ts_unc", 0L).apply()
            }
        }
        sp.edit().putLong("ts_lr", rx).putLong("ts_lt", tx).putInt("ts_lb", boot).putLong("ts_le", el).apply()
    }

    /** Closes the running snapshot session now (used when the schedule changes). */
    @Synchronized
    fun cutSession(c: Context) {
        trafficSample(c)
        val sp = P.sp(c)
        val s = sp.getLong("ts_s", 0L)
        if (s != 0L) {
            if (!netMode(c)) {
                Db.get(c).save(
                    Day(s, System.currentTimeMillis(), sp.getLong("ts_rx", 0L), sp.getLong("ts_tx", 0L),
                        P.effectiveLimitBytes(c, s), 1, sp.getInt("ts_fl", 0) or F_CUT, sp.getLong("ts_unc", 0L), 0)
                )
            }
            clearSession(c)
        }
        trafficSample(c)
    }

    // ---------- live usage ----------

    fun live(c: Context): Usage {
        val now = System.currentTimeMillis()
        val w = Cycle.containing(c, now)
        val net = netMode(c)
        if (w == null) return Usage(null, 0, 0, if (net) 0 else 1, 0, 0, emptyList(), true, now)
        if (net) {
            val r = netQuery(c, w.s, now)
            if (r != null) return Usage(w, r.rx, r.tx, 0, 0, 0, r.apps, true, now)
        }
        trafficSample(c)
        val sp = P.sp(c)
        val inSession = sp.getLong("ts_s", 0L) == w.s
        return Usage(
            w, sp.getLong("ts_rx", 0L), sp.getLong("ts_tx", 0L), 1, sp.getInt("ts_fl", 0),
            sp.getLong("ts_unc", 0L), emptyList(), inSession && !sp.getBoolean("ts_na", false), now
        )
    }

    /** Queries App Usage across period tabs: 0=Today, 1=Yesterday, 2=Day before yesterday, 3=This month, 4=Previous month. */
    fun usageForAppPeriod(c: Context, period: Int, netType: Int): Usage? {
        val now = System.currentTimeMillis()
        val net = netMode(c)
        if (period == 0) {
            if (netType == ConnectivityManager.TYPE_MOBILE) return live(c)
            val cw = Cycle.containing(c, now) ?: return null
            if (!net) return Usage(cw, 0L, 0L, 1, 0, 0L, emptyList(), false, now)
            val wr = netQuery(c, cw.s, now, ConnectivityManager.TYPE_WIFI) ?: return null
            return Usage(cw, wr.rx, wr.tx, 0, 0, 0L, wr.apps, true, now)
        }
        val wins = when (period) {
            1, 2 -> Cycle.appDayWindows(c, period, now)
            3 -> listOf(Cycle.monthRange(c, now))
            else -> listOf(Cycle.previousMonthRange(c, now))
        }
        if (wins.isEmpty()) return null
        val bound = Win(wins.minOf { it.s }, wins.maxOf { it.e })
        if (!net) return Usage(bound, 0L, 0L, 1, 0, 0L, emptyList(), false, now)
        val mergedApps = HashMap<Int, LongArray>()
        var sumRx = 0L
        var sumTx = 0L
        var anyOk = false
        for (sw in wins) {
            val qEnd = minOf(sw.e, now)
            if (qEnd <= sw.s) continue
            val r = netQuery(c, sw.s, qEnd, netType) ?: continue
            anyOk = true
            sumRx += r.rx
            sumTx += r.tx
            for (au in r.apps) {
                val arr = mergedApps.getOrPut(au.uid) { LongArray(4) }
                arr[0] += au.rx
                arr[1] += au.tx
                arr[2] += au.fg
                arr[3] += au.bg
            }
        }
        val appList = mergedApps.entries.map { (uid, a) -> AppUse(uid, a[0], a[1], a[2], a[3]) }
        return Usage(bound, sumRx, sumTx, 0, 0, 0L, appList, anyOk, now)
    }

    fun liveForWidget(c: Context, simOverride: Int = -1, cycleOverride: Int = -1): Usage {
        if (simOverride == -1 && cycleOverride == -1) return live(c)
        val now = System.currentTimeMillis()
        val net = netMode(c)
        val subId = if (simOverride in 0..2) resolvedSubscriberId(c, simOverride).first else null
        val targetMonthly = when (cycleOverride) {
            1 -> true
            0 -> false
            else -> P.mode(c) == 1
        }
        val appIsMonthly = P.mode(c) == 1
        if (targetMonthly == appIsMonthly && simOverride == -1) return live(c)

        val w: Win? = if (targetMonthly) {
            Cycle.monthRange(c, now)
        } else if (!appIsMonthly) {
            Cycle.containing(c, now)
        } else {
            val d = Cycle.dateOf(now)
            val sm = P.startMin(c)
            val em = P.endMin(c)
            val s = d.atStartOfDay(java.time.ZoneId.systemDefault()).plusMinutes(sm.toLong()).toInstant().toEpochMilli()
            val e = d.atStartOfDay(java.time.ZoneId.systemDefault()).plusMinutes((sm + DataMath.spanMin(sm, em)).toLong()).toInstant().toEpochMilli()
            if (now in s until e) Win(s, e, 0) else null
        }

        if (w == null) return Usage(null, 0, 0, if (net) 0 else 1, 0, 0, emptyList(), true, now)
        if (net) {
            val r = netQuery(c, w.s, now, ConnectivityManager.TYPE_MOBILE, subId)
            if (r != null) return Usage(w, r.rx, r.tx, 0, 0, 0, r.apps, true, now)
        }
        return if (targetMonthly == appIsMonthly) live(c) else Usage(w, 0, 0, 1, F_LATE_START, 0, emptyList(), false, now)
    }

    /** Fills in finished windows (last 30 days only) and prunes older records. */
    fun finalizeNet(c: Context, force: Boolean) {
        val sp = P.sp(c)
        val now = System.currentTimeMillis()
        if (!force && now - sp.getLong("fin_at", 0L) < 10 * 60_000L) return
        sp.edit().putLong("fin_at", now).apply()
        val db = Db.get(c)
        val thirtyDaysAgo = now - 30L * 86_400_000L
        val n = if (P.mode(c) == 1) 2 else if (P.secondWinOn(c)) 60 else 30
        for (w in Cycle.list(c, n, now)) {
            if (w.e > now || w.s < thirtyDaysAgo) continue
            val ex = db.get(w.s)
            if (ex != null && ex.cor == 1) continue
            val recent = now - w.e < 3 * 86_400_000L
            if (ex != null && ex.src == 0 && !recent) continue
            val r = netQuery(c, w.s, w.e) ?: continue
            db.save(Day(w.s, w.e, r.rx, r.tx, ex?.lim ?: P.baseLimitForWindow(c, w.s), 0, 0, 0L, 0))
        }
        db.pruneOlderThan(thirtyDaysAgo)
    }

    // ---------- alarms ----------

    fun tick(c: Context) {
        try {
            trafficSample(c)
            if (netMode(c)) {
                val sp = P.sp(c)
                val cur = Cycle.containing(c, System.currentTimeMillis())?.s ?: 0L
                finalizeNet(c, cur != sp.getLong("c_w", 0L))
            }
            val u = live(c)
            checkAlerts(c, u)
            updateOngoingNotification(c, u)
            val wantLive = P.isOngoingActive(c, u.at) && canNotify(c)
            if (wantLive && !LiveMonitorService.isRunning) {
                LiveMonitorService.sync(c)
            } else if (!wantLive && LiveMonitorService.isRunning) {
                LiveMonitorService.sync(c)
            }
            SmartMonitorController.sync(c)
            DataFlowWidgetHub.refreshAllWidgets(c, u)
        } catch (_: Throwable) {
            // Never crash a background receiver.
        }
        schedule(c)
    }

    fun canExact(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.canScheduleExactAlarms()
        } catch (_: Throwable) {
            false
        }
    }

    fun schedule(c: Context) {
        try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val sp = P.sp(c)
            val now = System.currentTimeMillis()
            val w = Cycle.containing(c, now)
            val alertsOn = (P.notif(c) && P.thresholds(c).any { it.on }) ||
                P.isOngoingActive(c, now) ||
                P.autoOngoingOn(c) ||
                P.smartDetectOn(c)
            var at = (w?.e ?: Cycle.nextStart(c, now)) + 1000L
            var boundary = true
            if (w != null && alertsOn) {
                val pct = if (sp.getLong("c_w", 0L) == w.s) sp.getInt("c_pct", -1) else -1
                val nextThr = P.thresholds(c).filter { it.on && it.pct > pct }.minByOrNull { it.pct }?.pct
                val autoTarget = if (P.autoOngoingOn(c) && !P.isOngoingActive(c, now) && P.autoOngoingPct(c) > pct) P.autoOngoingPct(c) else null
                val next = listOfNotNull(nextThr, autoTarget).minOrNull()
                val near = next != null && pct >= 0 && next - pct <= 10
                val minutes = if (P.mode(c) == 1) (if (near) 20L else 45L) else (if (near || P.smartDetectOn(c)) 5L else 15L)
                val step = minutes * 60_000L
                if (now + step < at) { at = now + step; boundary = false }
            }
            val pi = PendingIntent.getBroadcast(
                c, 0, Intent(c, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            try {
                if (boundary && canExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } catch (_: Throwable) {
                try { am.set(AlarmManager.RTC, at, pi) } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
        }
    }

    // ---------- alerts & ongoing notification ----------

    fun ensureChannel(c: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel("alerts", "Data usage alerts", NotificationManager.IMPORTANCE_DEFAULT)
        ch.description = "Alerts you when usage crosses one of your chosen thresholds."
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)

        val liveCh = NotificationChannel("ongoing", "Live data status", NotificationManager.IMPORTANCE_LOW)
        liveCh.description = "Ongoing meter showing data used and progress bar."
        liveCh.setShowBadge(false)
        liveCh.setSound(null, null)
        nm.createNotificationChannel(liveCh)

        val highCh = NotificationChannel(
            HIGH_USAGE_CHANNEL,
            "Smart high data usage alerts",
            NotificationManager.IMPORTANCE_HIGH
        )
        highCh.description = "Heads-up alerts when an app uses unusually high mobile data."
        highCh.setShowBadge(true)
        highCh.enableVibration(true)
        highCh.vibrationPattern = longArrayOf(0L, 120L, 80L, 180L)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        highCh.setSound(Settings.System.DEFAULT_NOTIFICATION_URI, audioAttrs)
        nm.createNotificationChannel(highCh)
    }

    fun canNotify(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.areNotificationsEnabled()
    }

    fun ongoingDisplaySignature(c: Context, u: Usage): String {
        val w = u.win
        if (w == null) return "paused"
        val lim = P.effectiveLimitBytes(c, w.s).coerceAtLeast(1L)
        val pct = DataMath.percentUsed(u.total, lim)
        val barStep = ((u.total.toDouble() / lim.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        return "${w.s}|${fmt(c, u.total)}|${fmt(c, lim)}|$pct|$barStep"
    }

    fun buildOngoingNotification(c: Context, u: Usage? = null): android.app.Notification {
        ensureChannel(c)
        val cur = u ?: live(c)
        val w = cur.win
        val pi = PendingIntent.getActivity(
            c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val titleFallback: String
        val textFallback: String
        val pctVal: Int
        val accentCol: Int
        if (w == null) {
            titleFallback = "DataFlow · Paused"
            textFallback = "Outside active hours"
            pctVal = 0
            accentCol = 0xFF64748B.toInt()
        } else {
            val lim = P.effectiveLimitBytes(c, w.s).coerceAtLeast(1L)
            pctVal = DataMath.percentUsed(cur.total, lim)
            P.evaluateAutoOngoing(c, w, pctVal)
            titleFallback = "DataFlow · $pctVal%"
            textFallback = "${fmt(c, cur.total)} / ${fmt(c, lim)} used"
            accentCol = when {
                pctVal >= 90 -> 0xFFDC2626.toInt()
                pctVal >= 65 -> 0xFFEAB308.toInt()
                else -> 0xFF16A34A.toInt()
            }
        }

        val b = NotificationCompat.Builder(c, "ongoing")
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(accentCol)
            .setContentTitle(titleFallback)
            .setContentText(textFallback)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)

        try {
            val rv = RemoteViews(c.packageName, R.layout.notif_live_usage)
            if (w == null) {
                rv.setTextViewText(R.id.live_used_tv, "Outside active hours")
                rv.setTextViewText(R.id.live_pct_tv, "Paused")
                rv.setProgressBar(R.id.live_prog, 1000, 0, false)
            } else {
                val lim = P.effectiveLimitBytes(c, w.s).coerceAtLeast(1L)
                val barProg = ((cur.total.toDouble() / lim.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
                rv.setTextViewText(R.id.live_used_tv, "${fmt(c, cur.total)} / ${fmt(c, lim)} used")
                rv.setTextViewText(R.id.live_pct_tv, "$pctVal%")
                rv.setProgressBar(R.id.live_prog, 1000, barProg, false)
            }
            b.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(rv)
        } catch (_: Throwable) {
            // Fall back to standard system notification if OEM rejects custom RemoteViews
            b.setProgress(100, pctVal.coerceIn(0, 100), false)
        }

        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }

    fun updateOngoingNotification(c: Context, u: Usage? = null) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val cur = u ?: live(c)
            if (cur.win != null && cur.ok) {
                val lim = P.effectiveLimitBytes(c, cur.win.s)
                val pct = DataMath.percentUsed(cur.total, lim)
                P.evaluateAutoOngoing(c, cur.win, pct)
            }
            if (!P.isOngoingActive(c, cur.at) || !canNotify(c)) {
                nm.cancel(ONGOING_ID)
                return
            }
            nm.notify(ONGOING_ID, buildOngoingNotification(c, cur))
        } catch (_: Throwable) {
        }
    }

    fun sendHighUsageAlert(
        c: Context,
        alert: SpikeAlert,
        appName: String,
        pkgName: String?,
        simIdx: Int,
        isTest: Boolean = false
    ) {
        if (!canNotify(c)) return
        ensureChannel(c)
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifId = if (isTest) 1997 else 2000 + (abs(alert.uid) % 500)

        val openIntent = Intent(c, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            c, notifId, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val okIntent = Intent(c, SmartDetectReceiver::class.java).apply {
            action = ACTION_SMART_OK
            putExtra("nonce", P.internalNonce(c))
            putExtra("key", alert.key)
            putExtra("rate", alert.observedBps)
            putExtra("dur", alert.durationSec)
            putExtra("notif_id", notifId)
        }
        val okPi = PendingIntent.getBroadcast(
            c, notifId * 2, okIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(c, MainActivity::class.java).apply {
            action = ACTION_STOP_APP_DATA
            putExtra("pkg", pkgName ?: "")
            putExtra("uid", alert.uid)
            putExtra("notif_id", notifId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val stopPi = PendingIntent.getActivity(
            c, notifId * 2 + 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val simNote = if (simIdx > 0) "Mobile · SIM $simIdx" else "Mobile data"
        val sub = if (isTest) "$simNote · Test" else simNote
        val title = "$appName is using data rapidly"
        val line = "${fmt(c, alert.observedBps)}/s · ${fmt(c, alert.burstBytes)} in ${alert.durationSec}s"
        val big = "$appName used ${fmt(c, alert.burstBytes)} on mobile data in ${alert.durationSec}s (~${fmt(c, alert.observedBps)}/s, usual ~${fmt(c, alert.baselineBps)}/s)."

        val b = NotificationCompat.Builder(c, HIGH_USAGE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(0xFFD02F2F.toInt())
            .setSubText(sub)
            .setContentTitle(title)
            .setContentText(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .addAction(R.drawable.ic_stat, "OK", okPi)
            .addAction(R.drawable.ic_stat, "Stop App Data", stopPi)
            .setContentIntent(contentPi)
        if (Build.VERSION.SDK_INT < 26) {
            b.setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
        }
        nm.notify(notifId, b.build())
    }

    @Synchronized
    fun checkAlerts(c: Context, u: Usage) {
        val w = u.win
        if (w == null) {
            P.evaluateAutoOngoing(c, null, 0)
            return
        }
        if (!u.ok) return
        val sp = P.sp(c)
        val lim = P.effectiveLimitBytes(c, w.s)
        val pct = (u.total * 100 / lim).toInt()
        P.evaluateAutoOngoing(c, w, pct)
        sp.edit().putInt("c_pct", pct).putLong("c_w", w.s).apply()
        if (!sp.getBoolean("notif", false)) return
        if (!canNotify(c)) return
        if (sp.getLong("al_w", 0L) != w.s) sp.edit().putLong("al_w", w.s).putString("al_s", "").apply()
        val done = (sp.getString("al_s", "") ?: "").split(",").filter { it.isNotEmpty() }.toMutableSet()
        done.removeAll { (it.toIntOrNull() ?: 0) > pct }
        val hit = P.thresholds(c).filter { it.on && pct >= it.pct && it.pct.toString() !in done }
        hit.forEach { done.add(it.pct.toString()) }
        sp.edit().putString("al_s", done.joinToString(",")).apply()
        if (hit.isEmpty()) return
        notifyUser(c, hit.maxOf { it.pct }, u.total, lim, pct, false)
    }

    fun sendTest(c: Context): Boolean {
        if (!canNotify(c)) return false
        val w = Cycle.containing(c, System.currentTimeMillis())
        val lim = if (w != null) P.effectiveLimitBytes(c, w.s) else P.limitBytes(c)
        notifyUser(c, 50, lim / 2, lim, 50, true)
        return true
    }

    private fun notifyUser(c: Context, threshold: Int, used: Long, lim: Long, pct: Int, test: Boolean) {
        ensureChannel(c)
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = PendingIntent.getActivity(
            c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val left = if (used > lim) "${fmt(c, used - lim)} over limit" else "${fmt(c, lim - used)} left"
        val head = when {
            test -> "Test alert — everything is ready"
            threshold >= 100 -> "Data limit reached ($pct%)"
            else -> "$threshold% of data used"
        }
        val line = "${fmt(c, used)} of ${fmt(c, lim)} used · $left"
        val big = "Used ${fmt(c, used)} of ${fmt(c, lim)} ($pct%)\n$left"
        val accentCol = when {
            pct >= 100 -> 0xFFD02F2F.toInt()
            pct >= 75 -> 0xFFC47A00.toInt()
            else -> 0xFF0A84E6.toInt()
        }
        val n = NotificationCompat.Builder(c, "alerts")
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(accentCol)
            .setSubText(if (test) "Test" else "Data alert")
            .setContentTitle(head)
            .setContentText(line)
            .setProgress(100, pct.coerceIn(0, 100), false)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(if (test) 999 else 1000 + threshold, n)
    }
}

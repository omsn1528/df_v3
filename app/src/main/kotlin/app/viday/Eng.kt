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
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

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
    private const val ONGOING_ID = 998
    const val ACTION_REFRESH_NOTIF = "app.viday.ACTION_REFRESH_NOTIF"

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
            val st = m.querySummary(netType, subId, s, e)
            val map = HashMap<Int, LongArray>()
            val b = NetworkStats.Bucket()
            while (st.hasNextBucket()) {
                st.getNextBucket(b)
                val a = map.getOrPut(b.uid) { LongArray(4) }
                a[0] += b.rxBytes
                a[1] += b.txBytes
                val t = b.rxBytes + b.txBytes
                if (b.state == NetworkStats.Bucket.STATE_FOREGROUND) a[2] += t
                else if (b.state == NetworkStats.Bucket.STATE_DEFAULT) a[3] += t
            }
            st.close()
            var rx = 0L
            var tx = 0L
            val apps = ArrayList<AppUse>()
            for ((uid, a) in map) {
                rx += a[0]; tx += a[1]
                apps.add(AppUse(uid, a[0], a[1], a[2], a[3]))
            }
            NetRes(rx, tx, apps)
        } catch (_: Exception) {
            null
        }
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
            try {
                val subId = if (netType == ConnectivityManager.TYPE_MOBILE) resolvedSubscriberId(c).first else null
                val m = c.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
                val st = m.queryDetailsForUid(netType, subId, w.s, qEnd, uid)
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
                st.close()
            } catch (_: Exception) {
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

    /** Fills in finished windows from Android's own statistics. Only used when netMode is on. */
    fun finalizeNet(c: Context, force: Boolean) {
        val sp = P.sp(c)
        val now = System.currentTimeMillis()
        if (!force && now - sp.getLong("fin_at", 0L) < 10 * 60_000L) return
        sp.edit().putLong("fin_at", now).apply()
        val db = Db.get(c)
        val n = if (P.mode(c) == 1) 3 else if (P.secondWinOn(c)) 70 else 35
        for (w in Cycle.list(c, n, now)) {
            if (w.e > now) continue
            val ex = db.get(w.s)
            if (ex != null && ex.cor == 1) continue
            val recent = now - w.e < 3 * 86_400_000L
            if (ex != null && ex.src == 0 && !recent) continue
            val r = netQuery(c, w.s, w.e) ?: continue
            db.save(Day(w.s, w.e, r.rx, r.tx, ex?.lim ?: P.baseLimitForWindow(c, w.s), 0, 0, 0L, 0))
        }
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
            DataFlowWidgetHub.refreshAllWidgets(c, u)
        } catch (_: Exception) {
            // Never crash a background receiver.
        }
        schedule(c)
    }

    fun canExact(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    fun schedule(c: Context) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val sp = P.sp(c)
        val now = System.currentTimeMillis()
        val w = Cycle.containing(c, now)
        val alertsOn = (P.notif(c) && P.thresholds(c).any { it.on }) || P.ongoingNotif(c)
        var at = (w?.e ?: Cycle.nextStart(c, now)) + 1000L
        var boundary = true
        if (w != null && alertsOn) {
            val pct = if (sp.getLong("c_w", 0L) == w.s) sp.getInt("c_pct", -1) else -1
            val next = P.thresholds(c).filter { it.on && it.pct > pct }.minByOrNull { it.pct }
            val near = next != null && pct >= 0 && next.pct - pct <= 10
            val minutes = if (P.mode(c) == 1) (if (near) 30L else 60L) else (if (near) 5L else 15L)
            val step = minutes * 60_000L
            if (now + step < at) { at = now + step; boundary = false }
        }
        val pi = PendingIntent.getBroadcast(
            c, 0, Intent(c, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        try {
            if (boundary && canExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: SecurityException) {
            am.set(AlarmManager.RTC, at, pi)
        }
    }

    // ---------- alerts & ongoing notification ----------

    fun ensureChannel(c: Context) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel("alerts", "Data usage alerts", NotificationManager.IMPORTANCE_DEFAULT)
        ch.description = "Alerts you when usage crosses one of your chosen thresholds."
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)

        val liveCh = NotificationChannel("ongoing", "Live data status", NotificationManager.IMPORTANCE_LOW)
        liveCh.description = "Ongoing meter showing remaining data for the active window."
        liveCh.setShowBadge(false)
        liveCh.setSound(null, null)
        nm.createNotificationChannel(liveCh)
    }

    fun canNotify(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.areNotificationsEnabled()
    }

    private fun notifTimeLabel(ms: Long): String =
        java.time.Instant.ofEpochMilli(ms)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("h:mm a"))

    fun updateOngoingNotification(c: Context, u: Usage? = null) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!P.ongoingNotif(c) || !canNotify(c)) {
            nm.cancel(ONGOING_ID)
            return
        }
        ensureChannel(c)
        val cur = u ?: live(c)
        val w = cur.win
        val pi = PendingIntent.getActivity(
            c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val refreshIntent = Intent(c, AlarmReceiver::class.java).apply { action = ACTION_REFRESH_NOTIF }
        val refreshPi = PendingIntent.getBroadcast(
            c, 3, refreshIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val modeTxt = if (P.mode(c) == 1) "Monthly" else "Daily"
        val simIdx = P.simSlot(c)
        val subTxt = if (simIdx > 0) "$modeTxt · SIM $simIdx" else modeTxt

        val title: String
        val body: String
        val big: String
        val progPct: Int
        val accentCol: Int

        if (w == null) {
            val nextResume = notifTimeLabel(Cycle.nextStart(c, cur.at))
            title = "Outside active hours"
            body = "Resumes at $nextResume"
            big = "Tracking is paused right now and will resume automatically at $nextResume."
            progPct = 0
            accentCol = 0xFF64748B.toInt()
        } else {
            val lim = P.effectiveLimitBytes(c, w.s)
            val pct = DataMath.percentUsed(cur.total, lim)
            progPct = pct.coerceIn(0, 100)
            accentCol = when {
                cur.total > lim -> 0xFFD02F2F.toInt()
                pct >= 75 -> 0xFFC47A00.toInt()
                else -> 0xFF0A84E6.toInt()
            }
            val remStr = if (cur.total > lim) "${fmt(c, cur.total - lim)} over limit" else "${fmt(c, lim - cur.total)} left"
            val endsAt = notifTimeLabel(w.e)
            title = "$remStr · $pct%"
            body = "${fmt(c, cur.total)} of ${fmt(c, lim)} used"
            big = "${fmt(c, cur.total)} of ${fmt(c, lim)} used ($pct%)\n↓ ${fmt(c, cur.rx)}  ·  ↑ ${fmt(c, cur.tx)}\nWindow resets at $endsAt"
        }

        val refreshAction = android.app.Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_stat),
            "Refresh",
            refreshPi
        ).build()

        val b = android.app.Notification.Builder(c, "ongoing")
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(accentCol)
            .setSubText(subTxt)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(android.app.Notification.BigTextStyle().bigText(big))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setWhen(cur.at)
            .addAction(refreshAction)
            .setContentIntent(pi)
        if (w != null) b.setProgress(100, progPct, false)
        nm.notify(ONGOING_ID, b.build())
    }

    @Synchronized
    fun checkAlerts(c: Context, u: Usage) {
        val w = u.win ?: return
        if (!u.ok) return
        val sp = P.sp(c)
        val lim = P.effectiveLimitBytes(c, w.s)
        val pct = (u.total * 100 / lim).toInt()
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
        val n = android.app.Notification.Builder(c, "alerts")
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(accentCol)
            .setSubText(if (test) "Test" else "Data alert")
            .setContentTitle(head)
            .setContentText(line)
            .setProgress(100, pct.coerceIn(0, 100), false)
            .setStyle(android.app.Notification.BigTextStyle().bigText(big))
            .setCategory(android.app.Notification.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(if (test) 999 else 1000 + threshold, n)
    }
}

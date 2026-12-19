package app.viday

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** A counting window [s, e) in epoch milliseconds. */
data class Win(val s: Long, val e: Long, val slot: Int = 0)

/** One alert threshold (percent of limit) that can be switched on or off. */
data class Thr(val pct: Int, val on: Boolean)

/** Per-app user customization: custom name, hidden flag, or edited rx/tx bytes. */
data class AppOv(
    val name: String? = null,
    val hidden: Boolean = false,
    val rx: Long? = null,
    val tx: Long? = null
) {
    val isEmpty: Boolean
        get() = name.isNullOrBlank() && !hidden && rx == null && tx == null
}

object P {
    fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("df", Context.MODE_PRIVATE)

    /** 1024 (binary) or 1000 (decimal). */
    fun base(c: Context): Int = sp(c).getInt("base", 1024)

    fun bytesFrom(c: Context, v: Float, u: String): Long =
        DataMath.bytesFrom(v, u, base(c))

    fun formatAmountLabel(v: Float, u: String): String =
        DataMath.formatAmountLabel(v, u)

    fun limitBytes(c: Context): Long {
        val s = sp(c)
        return bytesFrom(c, s.getFloat("lim_v", 2f), s.getString("lim_u", "GB") ?: "GB")
    }

    fun limitLabel(c: Context): String {
        val s = sp(c)
        return formatAmountLabel(s.getFloat("lim_v", 2f), s.getString("lim_u", "GB") ?: "GB")
    }

    fun weekendLimitOn(c: Context): Boolean = sp(c).getBoolean("wknd_on", false)
    fun weekendLimitBytes(c: Context): Long {
        val s = sp(c)
        return bytesFrom(c, s.getFloat("wknd_v", 3f), s.getString("wknd_u", "GB") ?: "GB")
    }

    fun weekendLimitLabel(c: Context): String {
        val s = sp(c)
        return formatAmountLabel(s.getFloat("wknd_v", 3f), s.getString("wknd_u", "GB") ?: "GB")
    }

    fun rolloverOn(c: Context): Boolean = sp(c).getBoolean("rollover", false)

    fun baseLimitForWindow(c: Context, winStartMs: Long): Long {
        if (weekendLimitOn(c) && mode(c) == 0) {
            val dow = Cycle.dateOf(winStartMs).dayOfWeek
            if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
                return weekendLimitBytes(c)
            }
        }
        return limitBytes(c)
    }

    /** Unused quota carried over from the most recent prior finished window (capped at 1x base limit). */
    fun rolloverBonusBytes(c: Context, winStartMs: Long): Long {
        if (!rolloverOn(c)) return 0L
        val prev = Db.get(c).all().firstOrNull { it.s < winStartMs }
        return DataMath.rolloverBonus(true, baseLimitForWindow(c, winStartMs), prev?.lim, prev?.total)
    }

    fun effectiveLimitBytes(c: Context, winStartMs: Long): Long =
        baseLimitForWindow(c, winStartMs) + rolloverBonusBytes(c, winStartMs)

    fun startMin(c: Context): Int = sp(c).getInt("sm", 720)
    fun endMin(c: Context): Int = sp(c).getInt("em", 0)
    fun secondWinOn(c: Context): Boolean = sp(c).getBoolean("w2_on", false)
    fun startMin2(c: Context): Int = sp(c).getInt("w2_sm", 0)
    fun endMin2(c: Context): Int = sp(c).getInt("w2_em", 360)

    fun mode(c: Context): Int = sp(c).getInt("mode", 0)
    fun cycleDay(c: Context): Int = sp(c).getInt("cday", 1).coerceIn(1, 28)
    fun monthStartDay(c: Context): Int = sp(c).getInt("mday", 1).coerceIn(1, 28)
    fun notif(c: Context): Boolean = sp(c).getBoolean("notif", false)
    fun ongoingNotif(c: Context): Boolean = sp(c).getBoolean("ongoing", false)
    fun autoOngoingOn(c: Context): Boolean = sp(c).getBoolean("auto_ongoing_on", false)
    fun autoOngoingPct(c: Context): Int = sp(c).getInt("auto_ongoing_pct", 100).coerceIn(10, 1000)
    fun autoOngoingWinStart(c: Context): Long = sp(c).getLong("auto_ongoing_win", 0L)

    fun setAutoOngoingActive(c: Context, winStart: Long) {
        sp(c).edit().putLong("auto_ongoing_win", winStart).apply()
    }

    fun clearAutoOngoingActive(c: Context) {
        if (sp(c).getLong("auto_ongoing_win", 0L) != 0L) {
            sp(c).edit().putLong("auto_ongoing_win", 0L).apply()
        }
    }

    /** Evaluates auto-enable trigger on current window and resets automatically when next cycle starts. */
    fun evaluateAutoOngoing(c: Context, win: Win?, pctUsed: Int) {
        val curWinStart = win?.s ?: 0L
        val activeWin = autoOngoingWinStart(c)
        if (activeWin != 0L && (curWinStart == 0L || activeWin != curWinStart)) {
            clearAutoOngoingActive(c)
        }
        val suppressedWin = sp(c).getLong("auto_ongoing_sup_win", 0L)
        if (suppressedWin != 0L && curWinStart != 0L && suppressedWin != curWinStart) {
            sp(c).edit().putLong("auto_ongoing_sup_win", 0L).apply()
        }
        if (autoOngoingOn(c) && curWinStart != 0L && pctUsed >= autoOngoingPct(c)) {
            if (sp(c).getLong("auto_ongoing_sup_win", 0L) != curWinStart) {
                setAutoOngoingActive(c, curWinStart)
            }
        }
    }

    fun isOngoingActive(c: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (ongoingNotif(c)) return true
        if (!autoOngoingOn(c)) return false
        val activeWin = autoOngoingWinStart(c)
        if (activeWin == 0L) return false
        val curWin = Cycle.containing(c, now)?.s ?: 0L
        if (curWin != activeWin) {
            clearAutoOngoingActive(c)
            return false
        }
        return true
    }

    fun suppressAutoOngoingForCurrentWindow(c: Context, now: Long = System.currentTimeMillis()) {
        val curWin = Cycle.containing(c, now)?.s ?: 0L
        sp(c).edit()
            .putLong("auto_ongoing_win", 0L)
            .putLong("auto_ongoing_sup_win", curWin)
            .apply()
    }

    fun smartDetectOn(c: Context): Boolean = sp(c).getBoolean("smart_detect_on", false)
    fun smartDetectSensitivity(c: Context): Int = sp(c).getInt("smart_detect_sens", 1).coerceIn(0, 2)

    /** 0 = Combined (All SIMs), 1 = SIM 1, 2 = SIM 2 */
    fun simSlot(c: Context): Int = sp(c).getInt("sim_slot", 0).coerceIn(0, 2)

    /** App usage filters: period (0=Today, 1=Yesterday, 2=Day before yesterday, 3=This month, 4=Previous month), minKb threshold. */
    fun appPeriod(c: Context): Int = sp(c).getInt("app_period", 0).coerceIn(0, 4)
    fun appSort(c: Context): Int = sp(c).getInt("app_sort", 0).coerceIn(0, 3)
    fun appMinKb(c: Context): Int = sp(c).getInt("min_kb", 100).coerceAtLeast(0)

    fun thresholds(c: Context): List<Thr> {
        val raw = sp(c).getString("thr", "50:1,75:1,90:1,100:1") ?: ""
        return parseThr(raw)
    }

    fun saveThresholds(c: Context, l: List<Thr>) {
        sp(c).edit().putString("thr", l.joinToString(",") { "${it.pct}:${if (it.on) 1 else 0}" }).apply()
    }

    fun parseThr(raw: String): List<Thr> =
        raw.split(",").mapNotNull {
            val p = it.split(":")
            val pct = p.getOrNull(0)?.toIntOrNull()
            if (p.size == 2 && pct != null && pct in 1..300) Thr(pct, p[1] == "1") else null
        }.distinctBy { it.pct }.sortedBy { it.pct }

    fun appOverrides(c: Context): MutableMap<Int, AppOv> {
        val map = HashMap<Int, AppOv>()
        val raw = sp(c).getString("app_ov", null) ?: return map
        try {
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val uid = k.toIntOrNull() ?: continue
                val j = o.optJSONObject(k) ?: continue
                val nm = if (j.has("name")) j.optString("name", "").takeIf { it.isNotBlank() } else null
                val hid = j.optBoolean("hidden", false)
                val rx = if (j.has("rx")) j.optLong("rx", -1L).takeIf { it >= 0L } else null
                val tx = if (j.has("tx")) j.optLong("tx", -1L).takeIf { it >= 0L } else null
                val ov = AppOv(nm, hid, rx, tx)
                if (!ov.isEmpty) map[uid] = ov
            }
        } catch (_: Exception) {
        }
        return map
    }

    fun saveAppOverrides(c: Context, map: Map<Int, AppOv>) {
        val o = JSONObject()
        for ((uid, ov) in map) {
            if (ov.isEmpty) continue
            val j = JSONObject()
            if (!ov.name.isNullOrBlank()) j.put("name", ov.name.trim())
            if (ov.hidden) j.put("hidden", true)
            if (ov.rx != null && ov.rx >= 0L) j.put("rx", ov.rx)
            if (ov.tx != null && ov.tx >= 0L) j.put("tx", ov.tx)
            o.put(uid.toString(), j)
        }
        sp(c).edit().putString("app_ov", o.toString()).apply()
    }

    fun updateAppOverride(c: Context, uid: Int, ov: AppOv) {
        val map = appOverrides(c)
        if (ov.isEmpty) map.remove(uid) else map[uid] = ov
        saveAppOverrides(c, map)
    }

    fun resetAppOverride(c: Context, uid: Int) {
        val map = appOverrides(c)
        map.remove(uid)
        saveAppOverrides(c, map)
    }

    @Synchronized
    fun internalNonce(c: Context): String {
        val s = sp(c)
        val existing = s.getString("ipc_nonce", null)
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        s.edit().putString("ipc_nonce", token).apply()
        return token
    }

    fun saveUsageSnapshot(c: Context, u: Usage) {
        val w = u.win ?: return
        if (!u.ok) return
        val j = JSONObject()
        j.put("ws", w.s)
        j.put("we", w.e)
        j.put("slot", w.slot)
        j.put("sim", simSlot(c))
        j.put("rx", u.rx)
        j.put("tx", u.tx)
        j.put("src", u.src)
        j.put("fl", u.flags)
        j.put("unc", u.unc)
        j.put("at", u.at)
        sp(c).edit().putString("ui_snap", j.toString()).apply()
    }

    fun clearUsageSnapshot(c: Context) {
        sp(c).edit().remove("ui_snap").apply()
    }

    fun loadUsageSnapshot(c: Context, now: Long = System.currentTimeMillis()): Usage? {
        val raw = sp(c).getString("ui_snap", null) ?: return null
        return try {
            val j = JSONObject(raw)
            val ws = j.getLong("ws")
            val we = j.getLong("we")
            if (j.optInt("sim", 0) != simSlot(c)) return null
            val cur = Cycle.containing(c, now)
            if (cur == null || cur.s != ws) return null
            Usage(
                win = Win(ws, we, j.optInt("slot", 0)),
                rx = j.optLong("rx", 0L),
                tx = j.optLong("tx", 0L),
                src = j.optInt("src", 0),
                flags = j.optInt("fl", 0),
                unc = j.optLong("unc", 0L),
                apps = emptyList(),
                ok = true,
                at = j.optLong("at", now)
            )
        } catch (_: Exception) {
            null
        }
    }
}

fun fmt(c: Context, bytes: Long, hidden: Boolean = false): String =
    DataMath.formatBytes(bytes, P.base(c), hidden)

object Cycle {
    private fun zone(): ZoneId = ZoneId.systemDefault()

    private fun at(d: LocalDate, min: Int): Long =
        d.atStartOfDay(zone()).plusMinutes(min.toLong()).toInstant().toEpochMilli()

    fun spanMin(sm: Int, em: Int): Int = DataMath.spanMin(sm, em)

    fun dailyDurMin(c: Context): Int = spanMin(P.startMin(c), P.endMin(c))

    private fun dailySpan(d: LocalDate, sm: Int, em: Int, slot: Int): Win {
        val s = at(d, sm)
        val e = d.atStartOfDay(zone()).plusMinutes((sm + spanMin(sm, em)).toLong()).toInstant().toEpochMilli()
        return Win(s, e, slot)
    }

    private fun dailyWindows(c: Context, d: LocalDate): List<Win> {
        val out = ArrayList<Win>(2)
        val w1 = dailySpan(d, P.startMin(c), P.endMin(c), 0)
        out.add(w1)
        if (P.secondWinOn(c)) {
            val w2 = dailySpan(d, P.startMin2(c), P.endMin2(c), 1)
            if (w2.s != w1.s) out.add(w2)
        }
        out.sortBy { it.s }
        return out
    }

    private fun monthly(c: Context, ym: YearMonth): Win {
        val day = P.cycleDay(c).coerceIn(1, 28)
        val sm = P.startMin(c)
        return Win(at(ym.atDay(day), sm), at(ym.plusMonths(1).atDay(day), sm), 0)
    }

    /** Custom "This month" period [s, e) based on P.monthStartDay(c). */
    fun monthRange(c: Context, now: Long): Win {
        val mday = P.monthStartDay(c)
        val d = dateOf(now)
        var ym = YearMonth.from(d)
        if (d.dayOfMonth < mday) ym = ym.minusMonths(1)
        val start = ym.atDay(mday)
        val end = ym.plusMonths(1).atDay(mday)
        return Win(at(start, 0), at(end, 0))
    }

    /** Custom "Previous month" period [s, e) strictly preceding monthRange(c, now). */
    fun previousMonthRange(c: Context, now: Long): Win {
        val mday = P.monthStartDay(c)
        val d = dateOf(now)
        var ym = YearMonth.from(d)
        if (d.dayOfMonth < mday) ym = ym.minusMonths(1)
        val prevYm = ym.minusMonths(1)
        val start = prevYm.atDay(mday)
        val end = ym.atDay(mday)
        return Win(at(start, 0), at(end, 0))
    }

    /** Each LocalDate within the custom "This month" period. */
    fun monthDays(c: Context, now: Long): List<LocalDate> =
        daysInRange(monthRange(c, now))

    /** Each LocalDate covered by a multi-day period [w.s, w.e). */
    fun daysInRange(w: Win): List<LocalDate> {
        var cur = dateOf(w.s)
        val endDate = dateOf((w.e - 1L).coerceAtLeast(w.s))
        val out = ArrayList<LocalDate>()
        while (!cur.isAfter(endDate) && out.size < 35) {
            out.add(cur)
            cur = cur.plusDays(1)
        }
        return out
    }

    /** Resolves configured schedule windows for Today (0), Yesterday (1), or Day before yesterday (2). */
    fun appDayWindows(c: Context, daysAgo: Int, now: Long): List<Win> {
        if (daysAgo <= 0) {
            if (P.mode(c) == 0) {
                val cur = containing(c, now) ?: return emptyList()
                val curDate = dateOf(cur.s)
                return dailyWindows(c, curDate).filter { it.s <= now }
            }
            val d = dateOf(now)
            val span = dailySpan(d, P.startMin(c), P.endMin(c), 0)
            val targetDate = if (now < span.s) d.minusDays(1) else d
            return dailyWindows(c, targetDate).filter { it.s <= now }
        }
        val baseDate = if (P.mode(c) == 0) {
            containing(c, now)?.let { dateOf(it.s) } ?: run {
                val d = dateOf(now)
                if (now >= at(d, P.startMin(c))) d else d.minusDays(1)
            }
        } else {
            val d = dateOf(now)
            if (now >= at(d, P.startMin(c))) d else d.minusDays(1)
        }
        return dailyWindows(c, baseDate.minusDays(daysAgo.toLong()))
    }

    /** Resolves the summary Win representing an App Usage period tab (0..4). */
    fun appPeriodRange(c: Context, period: Int, now: Long): Win? = when (period) {
        1, 2 -> {
            val wins = appDayWindows(c, period, now)
            if (wins.isEmpty()) null else Win(wins.minOf { it.s }, wins.maxOf { it.e })
        }
        3 -> monthRange(c, now)
        4 -> previousMonthRange(c, now)
        else -> {
            val cur = containing(c, now)
            if (cur != null) cur else null
        }
    }

    fun dateOf(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone()).toLocalDate()

    /** The window containing t, or null when t is in the excluded period. */
    fun containing(c: Context, t: Long): Win? {
        val d = dateOf(t)
        if (P.mode(c) == 1) {
            val ym = YearMonth.from(d)
            var w = monthly(c, ym)
            if (t < w.s) w = monthly(c, ym.minusMonths(1))
            return w
        }
        for (k in 0..1) {
            for (w in dailyWindows(c, d.minusDays(k.toLong()))) {
                if (t >= w.s && t < w.e) return w
            }
        }
        return null
    }

    /** Start of the next window strictly after t. */
    fun nextStart(c: Context, t: Long): Long {
        if (P.mode(c) == 1) return containing(c, t)?.e ?: (t + 3600_000L)
        val d = dateOf(t)
        var best = Long.MAX_VALUE
        for (k in -1..2) {
            for (w in dailyWindows(c, d.plusDays(k.toLong()))) {
                if (w.s > t && w.s < best) best = w.s
            }
        }
        return if (best < Long.MAX_VALUE) best else t + 3600_000L
    }

    /** Up to n windows, newest first: the current one (or the latest finished one) and earlier ones. */
    fun list(c: Context, n: Int, now: Long): List<Win> {
        val out = ArrayList<Win>()
        val d = dateOf(now)
        if (P.mode(c) == 1) {
            var ym = YearMonth.from(d)
            if (now < monthly(c, ym).s) ym = ym.minusMonths(1)
            for (i in 0 until n) out.add(monthly(c, ym.minusMonths(i.toLong())))
        } else {
            val candidates = ArrayList<Win>()
            val daysBack = if (P.secondWinOn(c)) n + 2 else n + 1
            for (i in -1..daysBack) {
                candidates.addAll(dailyWindows(c, d.minusDays(i.toLong())))
            }
            candidates.filter { it.s <= now }.sortedByDescending { it.s }.take(n).forEach { out.add(it) }
        }
        return out
    }

    fun dateOfWin(w: Win): LocalDate = dateOf(w.s)
}

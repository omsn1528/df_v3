package app.viday

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Extensible widget catalog.
 * Active implementations: DASHBOARD, COMPACT, DAILY_STATS.
 * Reserved architecture slots: NETWORK_SPEED, BILLING_COUNTDOWN, DUAL_SIM, DATA_ALERT.
 */
enum class WidgetKind(val key: String, val title: String) {
    DASHBOARD("dashboard", "Live Data Usage Dashboard"),
    COMPACT("compact", "Compact Data Usage"),
    DAILY_STATS("daily_stats", "Daily Usage Statistics"),
    NETWORK_SPEED("network_speed", "Live Network Speed"),
    BILLING_COUNTDOWN("billing_countdown", "Billing Countdown"),
    DUAL_SIM("dual_sim", "Dual-SIM Usage"),
    DATA_ALERT("data_alert", "Data Alert Status")
}

data class WidgetConfig(
    val widgetId: Int,
    val kind: WidgetKind = WidgetKind.DASHBOARD,
    /** 0 = Auto, 1 = Dark (Nothing/Pixel), 2 = Light, 3 = Transparent Dark, 4 = Transparent Light */
    val theme: Int = 1,
    /** 0 = Cyan/Blue, 1 = Emerald, 2 = Amber, 3 = Crimson (Nothing Red), 4 = Dynamic Material You */
    val accent: Int = 0,
    /** 0 = Auto (adaptive to launcher bounds), 1 = Compact, 2 = Expanded */
    val density: Int = 0,
    val hideNumbers: Boolean = false,
    /** -1 = Follow app setting, 0 = Combined, 1 = SIM 1, 2 = SIM 2 */
    val simFilter: Int = -1,
    /** -1 = Follow app setting, 0 = Daily window, 1 = Monthly cycle */
    val cycleOverride: Int = -1
)

data class WidgetThemePalette(
    val isDark: Boolean,
    val bgDrawableRes: Int,
    val pillDrawableRes: Int,
    val circleBtnDrawableRes: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textMuted: Int,
    val trackColor: Int,
    val accentColor: Int,
    val goodColor: Int,
    val warnColor: Int,
    val badColor: Int
)

data class WidgetSnapshot(
    val usedBytes: Long,
    val rxBytes: Long,
    val txBytes: Long,
    val limitBytes: Long,
    val remainingBytes: Long,
    val overBytes: Long,
    val percent: Int,
    val isPausedWindow: Boolean,
    val isMonthly: Boolean,
    val resetLabel: String,
    val daysRemainingLabel: String,
    val updatedLabel: String,
    val todayBytes: Long,
    val yesterdayBytes: Long,
    val dailyAvgBytes: Long,
    val dailyTargetBytes: Long,
    val sevenDayBars: List<DayBar>,
    val hasUsageAccess: Boolean,
    val isOk: Boolean,
    val simBadge: String?
)

object WidgetPrefs {
    private const val PREF = "df_widgets"

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun load(c: Context, widgetId: Int, defaultKind: WidgetKind = WidgetKind.DASHBOARD): WidgetConfig {
        val s = sp(c)
        val p = "w_${widgetId}_"
        val kindStr = s.getString("${p}kind", defaultKind.key)
        val kind = WidgetKind.values().firstOrNull { it.key == kindStr } ?: defaultKind
        val defTheme = when (kind) {
            WidgetKind.COMPACT -> 4 // Frosted Glass Light
            else -> 3 // Frosted Glass Dark
        }
        val defAccent = when (kind) {
            WidgetKind.COMPACT -> 2 // Amber
            WidgetKind.DAILY_STATS -> 3 // Coral Red
            else -> 0 // Cyan/Blue
        }
        return WidgetConfig(
            widgetId = widgetId,
            kind = kind,
            theme = s.getInt("${p}theme", defTheme).coerceIn(0, 4),
            accent = s.getInt("${p}accent", defAccent).coerceIn(0, 4),
            density = s.getInt("${p}density", 0).coerceIn(0, 2),
            hideNumbers = s.getBoolean("${p}hide", false),
            simFilter = s.getInt("${p}sim", -1).coerceIn(-1, 2),
            cycleOverride = s.getInt("${p}cyc", -1).coerceIn(-1, 1)
        )
    }

    fun save(c: Context, cfg: WidgetConfig) {
        val p = "w_${cfg.widgetId}_"
        sp(c).edit()
            .putString("${p}kind", cfg.kind.key)
            .putInt("${p}theme", cfg.theme)
            .putInt("${p}accent", cfg.accent)
            .putInt("${p}density", cfg.density)
            .putBoolean("${p}hide", cfg.hideNumbers)
            .putInt("${p}sim", cfg.simFilter)
            .putInt("${p}cyc", cfg.cycleOverride)
            .apply()
    }

    fun delete(c: Context, widgetId: Int) {
        val p = "w_${widgetId}_"
        sp(c).edit()
            .remove("${p}kind").remove("${p}theme").remove("${p}accent")
            .remove("${p}density").remove("${p}hide").remove("${p}sim").remove("${p}cyc")
            .apply()
    }
}

object WidgetThemeResolver {
    fun resolve(c: Context, cfg: WidgetConfig): WidgetThemePalette {
        val sysDark = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val useDark = when (cfg.theme) {
            1, 3 -> true
            2, 4 -> false
            else -> sysDark
        }
        val isGlass = cfg.theme == 3 || cfg.theme == 4
        val bgRes = when (cfg.theme) {
            3 -> R.drawable.widget_bg_trans_dark
            4 -> R.drawable.widget_bg_trans_light
            2 -> R.drawable.widget_bg_light
            1 -> R.drawable.widget_bg_dark
            else -> if (sysDark) R.drawable.widget_bg_dark else R.drawable.widget_bg_light
        }
        val pillRes = when {
            cfg.theme == 3 -> R.drawable.widget_pill_glass_dark
            cfg.theme == 4 -> R.drawable.widget_pill_glass_light
            useDark -> R.drawable.widget_pill_dark
            else -> R.drawable.widget_pill_light
        }
        val circleBtnRes = if (useDark) R.drawable.widget_circle_btn_dark else R.drawable.widget_circle_btn_light
        val accent = when (cfg.accent) {
            1 -> if (useDark) 0xFF2FD6A0.toInt() else 0xFF0E8F63.toInt()
            2 -> if (useDark) 0xFFFFB84D.toInt() else 0xFFD97706.toInt()
            3 -> if (useDark) 0xFFF25C54.toInt() else 0xFFD71921.toInt()
            4 -> dynamicAccent(c, useDark)
            else -> if (useDark) 0xFF38BDF8.toInt() else 0xFF0A84E6.toInt()
        }
        val trackCol = when {
            cfg.theme == 3 -> 0x38FFFFFF
            cfg.theme == 4 -> 0x220F172A
            useDark -> 0xFF242B38.toInt()
            else -> 0xFFE2E8F0.toInt()
        }
        return WidgetThemePalette(
            isDark = useDark,
            bgDrawableRes = bgRes,
            pillDrawableRes = pillRes,
            circleBtnDrawableRes = circleBtnRes,
            textPrimary = if (useDark) 0xFFFFFFFF.toInt() else 0xFF0F172A.toInt(),
            textSecondary = if (useDark) (if (isGlass) 0xFFD0D8E8.toInt() else 0xFF9AA3B2.toInt()) else 0xFF475569.toInt(),
            textMuted = if (useDark) (if (isGlass) 0xFFB8C2D4.toInt() else 0xFF7D8798.toInt()) else 0xFF64748B.toInt(),
            trackColor = trackCol,
            accentColor = accent,
            goodColor = if (useDark) 0xFF34D399.toInt() else 0xFF0E8F63.toInt(),
            warnColor = if (useDark) 0xFFFBBF24.toInt() else 0xFFA86400.toInt(),
            badColor = if (useDark) 0xFFF25C54.toInt() else 0xFFD02F2F.toInt()
        )
    }

    private fun dynamicAccent(c: Context, dark: Boolean): Int {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                val resId = if (dark) android.R.color.system_accent1_300 else android.R.color.system_accent1_600
                return c.getColor(resId)
            } catch (_: Exception) {
            }
        }
        return if (dark) 0xFF3DB2FF.toInt() else 0xFF0A84E6.toInt()
    }
}

object WidgetDataLoader {

    fun load(c: Context, cfg: WidgetConfig, preloadedAppUsage: Usage? = null): WidgetSnapshot {
        val now = System.currentTimeMillis()
        val u = if (preloadedAppUsage != null && cfg.simFilter == -1 && cfg.cycleOverride == -1) {
            preloadedAppUsage
        } else {
            Eng.liveForWidget(c, cfg.simFilter, cfg.cycleOverride)
        }
        val w = u.win
        val monthly = when (cfg.cycleOverride) {
            1 -> true
            0 -> false
            else -> P.mode(c) == 1
        }
        val lim = if (w != null && !monthly) P.effectiveLimitBytes(c, w.s) else P.limitBytes(c)
        val used = u.total
        val pct = DataMath.percentUsed(used, lim)
        val rem = DataMath.remainingBytes(used, lim)
        val over = DataMath.overBytes(used, lim)

        val zone = ZoneId.systemDefault()
        val resetMs = if (monthly) Cycle.monthRange(c, now).e else (w?.e ?: Cycle.nextStart(c, now))
        val (_, daysLbl) = DataMath.daysAndTimeRemaining(now, resetMs)
        val resetFmt = if (monthly) {
            "Resets " + Instant.ofEpochMilli(resetMs).atZone(zone).format(DateTimeFormatter.ofPattern("d MMM"))
        } else {
            val tm = Instant.ofEpochMilli(resetMs).atZone(zone).format(DateTimeFormatter.ofPattern("h:mm a"))
            if (w == null) "Starts $tm" else "Resets $tm"
        }

        val updatedLbl = "Updated " + Instant.ofEpochMilli(u.at).atZone(zone)
            .format(DateTimeFormatter.ofPattern("h:mm a"))

        // Build exact 7-day series using Db + live usage (single source of truth matching Analytics)
        val dbDays = Db.get(c).all()
        val dbMap = HashMap<Long, Day>(dbDays.size)
        for (d in dbDays) dbMap[d.s] = d
        val liveApp = if (cfg.simFilter == -1 && cfg.cycleOverride == -1) u else Eng.live(c)
        val liveWin = liveApp.win
        if (liveWin != null && liveApp.ok) {
            dbMap[liveWin.s] = Day(
                liveWin.s, liveWin.e, liveApp.rx, liveApp.tx,
                P.effectiveLimitBytes(c, liveWin.s), liveApp.src, liveApp.flags, liveApp.unc, 0
            )
        }

        val dailyBars = ArrayList<DayBar>(7)
        val todayDate = Cycle.dateOf(now)
        val netOk = Eng.netMode(c)
        if (P.mode(c) == 0) {
            val winsAsc = Cycle.list(c, 7, now).reversed()
            for (win in winsAsc) {
                val rec = dbMap[win.s]
                val totalB = rec?.total ?: 0L
                val dt = Cycle.dateOfWin(win)
                val letter = dt.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault())
                val dLbl = dt.format(DateTimeFormatter.ofPattern("d MMM"))
                dailyBars.add(DayBar(win.s, letter, dLbl, totalB))
            }
        } else {
            // In Monthly mode, query last 7 calendar days cleanly from NetStats when available
            for (offset in 6 downTo 0) {
                val d = todayDate.minusDays(offset.toLong())
                val ds = d.atStartOfDay(zone).toInstant().toEpochMilli()
                val de = minOf(now, d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                val bytes = if (netOk && de > ds) {
                    val subId = if (cfg.simFilter in 0..2) Eng.resolvedSubscriberId(c, cfg.simFilter).first else null
                    val r = Eng.netQuery(c, ds, de, android.net.ConnectivityManager.TYPE_MOBILE, subId)
                    (r?.rx ?: 0L) + (r?.tx ?: 0L)
                } else 0L
                val letter = d.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault())
                dailyBars.add(DayBar(ds, letter, d.format(DateTimeFormatter.ofPattern("d MMM")), bytes))
            }
        }

        val todayB = if (monthly) (dailyBars.lastOrNull()?.bytes ?: 0L) else (liveApp.win?.let { liveApp.total } ?: (dailyBars.lastOrNull()?.bytes ?: 0L))
        val ydayB = if (dailyBars.size >= 2) dailyBars[dailyBars.size - 2].bytes else 0L
        val nonZeroDays = dailyBars.filter { it.bytes > 0L }
        val avgB = if (nonZeroDays.isNotEmpty()) nonZeroDays.sumOf { it.bytes } / nonZeroDays.size else 0L

        val mr = Cycle.monthRange(c, now)
        val cycleDaysCount = DataMath.calendarDaysBetween(mr.s, mr.e, zone)
        val dailyTarget = DataMath.dailyTargetBytes(
            isDailyMode = !monthly,
            dailyLimitBytes = if (w != null && !monthly) P.effectiveLimitBytes(c, w.s) else P.limitBytes(c),
            monthlyLimitBytes = P.limitBytes(c),
            cycleDays = cycleDaysCount
        )

        val activeSim = if (cfg.simFilter in 0..2) cfg.simFilter else P.simSlot(c)
        val simBadge = when (activeSim) {
            1 -> "SIM 1"
            2 -> "SIM 2"
            else -> null
        }

        return WidgetSnapshot(
            usedBytes = used,
            rxBytes = u.rx,
            txBytes = u.tx,
            limitBytes = lim,
            remainingBytes = rem,
            overBytes = over,
            percent = pct,
            isPausedWindow = w == null,
            isMonthly = monthly,
            resetLabel = resetFmt,
            daysRemainingLabel = daysLbl,
            updatedLabel = updatedLbl,
            todayBytes = todayB,
            yesterdayBytes = ydayB,
            dailyAvgBytes = avgB,
            dailyTargetBytes = dailyTarget,
            sevenDayBars = dailyBars,
            hasUsageAccess = netOk,
            isOk = u.ok,
            simBadge = simBadge
        )
    }
}

object WidgetBitmapRenderer {

    fun horizontalBar(c: Context, frac: Float, pal: WidgetThemePalette, barColor: Int): Bitmap {
        val d = c.resources.displayMetrics.density.coerceIn(1f, 2.5f)
        val w = (260 * d).toInt().coerceAtLeast(32)
        val h = (7 * d).toInt().coerceAtLeast(6)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = h / 2f
        p.color = pal.trackColor
        cv.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, p)
        val clamped = frac.coerceIn(0f, 1f)
        if (clamped > 0f) {
            val fillW = maxOf(h.toFloat(), w * clamped)
            p.shader = LinearGradient(0f, 0f, fillW, 0f, barColor, barColor, Shader.TileMode.CLAMP)
            cv.drawRoundRect(RectF(0f, 0f, fillW, h.toFloat()), r, r, p)
            p.shader = null
        }
        return bmp
    }

    fun circularRing(c: Context, frac: Float, pct: Int, pal: WidgetThemePalette, ringColor: Int): Bitmap {
        val d = c.resources.displayMetrics.density.coerceIn(1f, 2.5f)
        val size = (62 * d).toInt().coerceAtLeast(32)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val sw = 5.5f * d
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = sw
            strokeCap = Paint.Cap.ROUND
        }
        val box = RectF(sw / 2f + 1f, sw / 2f + 1f, size - sw / 2f - 1f, size - sw / 2f - 1f)
        p.color = pal.trackColor
        cv.drawArc(box, 0f, 360f, false, p)
        val sweep = 360f * frac.coerceIn(0f, 1f)
        if (sweep > 0f) {
            p.color = ringColor
            cv.drawArc(box, -90f, sweep, false, p)
        }
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.textPrimary
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = 13f * d
        }
        val yOff = (tp.descent() + tp.ascent()) / 2f
        cv.drawText("${pct.coerceAtMost(999)}%", size / 2f, size / 2f - yOff, tp)
        return bmp
    }

    fun sevenDayChart(c: Context, bars: List<DayBar>, targetBytes: Long, pal: WidgetThemePalette): Bitmap {
        val d = c.resources.displayMetrics.density.coerceIn(1f, 2.2f)
        val w = (300 * d).toInt().coerceAtLeast(64)
        val h = (88 * d).toInt().coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)

        val n = bars.size.coerceAtLeast(1)
        val topPad = 6f * d
        val lblH = 18f * d
        val chartH = h - topPad - lblH
        val maxData = bars.maxOfOrNull { it.bytes } ?: 0L
        val maxVal = maxOf(maxData.toDouble(), targetBytes.toDouble(), 1.0) * 1.12

        val slot = w.toFloat() / n
        val barW = minOf(slot * 0.44f, 18f * d)
        val rad = 5f * d
        val bp = Paint(Paint.ANTI_ALIAS_FLAG)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 10.5f * d
        }

        // Dashed daily target guideline
        if (targetBytes > 0L) {
            val ty = topPad + chartH - (targetBytes / maxVal * chartH).toFloat()
            val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = pal.textMuted
                alpha = 140
                style = Paint.Style.STROKE
                strokeWidth = 1.2f * d
                pathEffect = DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
            }
            cv.drawLine(4f * d, ty, w - 4f * d, ty, lp)
        }

        for (i in bars.indices) {
            val b = bars[i]
            val bh = if (b.bytes > 0L) maxOf((b.bytes / maxVal * chartH).toFloat(), 5f * d) else 4f * d
            val left = i * slot + (slot - barW) / 2f
            val top = topPad + chartH - bh
            val isToday = i == bars.lastIndex
            val barCol = if (b.bytes <= 0L) pal.trackColor else pal.accentColor
            bp.shader = null
            bp.color = barCol
            bp.alpha = if (b.bytes > 0L) 245 else 180
            cv.drawRoundRect(RectF(left, top, left + barW, topPad + chartH), rad, rad, bp)

            tp.color = if (isToday) pal.textPrimary else pal.textMuted
            tp.typeface = if (isToday) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            cv.drawText(b.dayLetter, i * slot + slot / 2f, h - 3f * d, tp)
        }
        return bmp
    }
}

object WidgetRenderer {

    fun buildRemoteViews(c: Context, cfg: WidgetConfig, snap: WidgetSnapshot, options: Bundle?): RemoteViews {
        return when (cfg.kind) {
            WidgetKind.COMPACT -> buildCompact(c, cfg, snap)
            WidgetKind.DAILY_STATS -> buildDailyStats(c, cfg, snap, options)
            else -> buildDashboard(c, cfg, snap, options)
        }
    }

    private fun statusColor(snap: WidgetSnapshot, pal: WidgetThemePalette): Int = when {
        snap.percent >= 100 || snap.overBytes > 0L -> pal.badColor
        snap.percent >= 75 -> pal.warnColor
        else -> pal.accentColor
    }

    private fun openAppIntent(c: Context, widgetId: Int, targetTab: Int): PendingIntent {
        val intent = Intent(c, MainActivity::class.java).apply {
            putExtra("target_tab", targetTab)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            c, widgetId * 10 + 1, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun openUsageIntent(c: Context, widgetId: Int): PendingIntent {
        val intent = try {
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${c.packageName}"))
        } catch (_: Exception) {
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        }
        return PendingIntent.getActivity(
            c, widgetId * 10 + 2, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun refreshBroadcastIntent(c: Context, cfg: WidgetConfig): PendingIntent {
        val cls = when (cfg.kind) {
            WidgetKind.COMPACT -> CompactWidgetProvider::class.java
            WidgetKind.DAILY_STATS -> DailyStatsWidgetProvider::class.java
            else -> DashboardWidgetProvider::class.java
        }
        val intent = Intent(c, cls).apply {
            action = DataFlowWidgetHub.ACTION_REFRESH_WIDGET
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, cfg.widgetId)
            putExtra("nonce", P.internalNonce(c))
        }
        return PendingIntent.getBroadcast(
            c, cfg.widgetId * 10 + 3, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun isCompactHeight(cfg: WidgetConfig, options: Bundle?, thresholdDp: Int): Boolean {
        if (cfg.density == 1) return true
        if (cfg.density == 2) return false
        val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 999) ?: 999
        return minH in 1 until thresholdDp
    }

    private fun buildDashboard(c: Context, cfg: WidgetConfig, snap: WidgetSnapshot, options: Bundle?): RemoteViews {
        val pal = WidgetThemeResolver.resolve(c, cfg)
        val rv = RemoteViews(c.packageName, R.layout.widget_dashboard)
        val hide = cfg.hideNumbers
        val barCol = statusColor(snap, pal)
        val frac = if (snap.limitBytes > 0L) (snap.usedBytes.toDouble() / snap.limitBytes).toFloat() else 0f

        rv.setInt(R.id.dash_root, "setBackgroundResource", pal.bgDrawableRes)
        rv.setInt(R.id.dash_badge, "setBackgroundResource", pal.pillDrawableRes)
        rv.setInt(R.id.dash_refresh, "setBackgroundResource", pal.circleBtnDrawableRes)
        rv.setInt(R.id.dash_tile_dl, "setBackgroundResource", pal.pillDrawableRes)
        rv.setInt(R.id.dash_tile_ul, "setBackgroundResource", pal.pillDrawableRes)
        rv.setInt(R.id.dash_tile_reset, "setBackgroundResource", pal.pillDrawableRes)

        rv.setTextColor(R.id.dash_brand, pal.textSecondary)
        rv.setTextColor(R.id.dash_badge, pal.accentColor)
        rv.setTextColor(R.id.dash_updated, pal.textMuted)
        rv.setTextColor(R.id.dash_refresh, pal.textSecondary)
        rv.setTextColor(R.id.dash_used, pal.textPrimary)
        rv.setTextColor(R.id.dash_limit, pal.textSecondary)
        rv.setTextColor(R.id.dash_dl_lbl, pal.textMuted)
        rv.setTextColor(R.id.dash_dl_val, pal.textPrimary)
        rv.setTextColor(R.id.dash_ul_lbl, pal.textMuted)
        rv.setTextColor(R.id.dash_ul_val, pal.textPrimary)
        rv.setTextColor(R.id.dash_reset_lbl, pal.textMuted)
        rv.setTextColor(R.id.dash_days_val, pal.accentColor)

        val badgeTxt = buildString {
            append(if (snap.isMonthly) "MONTHLY" else "DAILY")
            if (snap.simBadge != null) append(" · ").append(snap.simBadge)
            if (!snap.hasUsageAccess) append(" · ~")
        }
        rv.setTextViewText(R.id.dash_badge, badgeTxt)
        rv.setTextViewText(R.id.dash_updated, snap.updatedLabel)
        rv.setTextViewText(R.id.dash_used, fmt(c, snap.usedBytes, hide))
        rv.setTextViewText(R.id.dash_limit, "of ${fmt(c, snap.limitBytes, hide)}")

        val remTxt = when {
            snap.isPausedWindow -> "Paused until next window"
            snap.overBytes > 0L -> "Over by ${fmt(c, snap.overBytes, hide)} · ${snap.percent}%"
            else -> "${fmt(c, snap.remainingBytes, hide)} left · ${snap.percent}%"
        }
        val remCol = when {
            snap.isPausedWindow -> pal.textSecondary
            snap.overBytes > 0L -> pal.badColor
            snap.percent >= 75 -> pal.warnColor
            else -> pal.goodColor
        }
        rv.setTextViewText(R.id.dash_remaining, remTxt)
        rv.setTextColor(R.id.dash_remaining, remCol)

        rv.setImageViewBitmap(R.id.dash_hbar, WidgetBitmapRenderer.horizontalBar(c, frac, pal, barCol))
        rv.setImageViewBitmap(R.id.dash_ring, WidgetBitmapRenderer.circularRing(c, frac, snap.percent, pal, barCol))

        rv.setTextViewText(R.id.dash_dl_val, fmt(c, snap.rxBytes, hide))
        rv.setTextViewText(R.id.dash_ul_val, fmt(c, snap.txBytes, hide))
        rv.setTextViewText(R.id.dash_reset_lbl, snap.resetLabel)
        rv.setTextViewText(R.id.dash_days_val, snap.daysRemainingLabel)

        val compactMode = isCompactHeight(cfg, options, 128)
        rv.setViewVisibility(R.id.dash_metrics_row, if (compactMode) View.GONE else View.VISIBLE)
        rv.setViewVisibility(R.id.dash_ring, if (compactMode) View.GONE else View.VISIBLE)

        if (!snap.hasUsageAccess && !compactMode) {
            rv.setViewVisibility(R.id.dash_warn_bar, View.VISIBLE)
            rv.setTextColor(R.id.dash_warn_bar, pal.warnColor)
            rv.setOnClickPendingIntent(R.id.dash_warn_bar, openUsageIntent(c, cfg.widgetId))
        } else {
            rv.setViewVisibility(R.id.dash_warn_bar, View.GONE)
        }

        rv.setOnClickPendingIntent(R.id.dash_root, openAppIntent(c, cfg.widgetId, 0))
        rv.setOnClickPendingIntent(R.id.dash_refresh, refreshBroadcastIntent(c, cfg))
        return rv
    }

    private fun buildCompact(c: Context, cfg: WidgetConfig, snap: WidgetSnapshot): RemoteViews {
        val pal = WidgetThemeResolver.resolve(c, cfg)
        val rv = RemoteViews(c.packageName, R.layout.widget_compact)
        val hide = cfg.hideNumbers
        val barCol = statusColor(snap, pal)
        val frac = if (snap.limitBytes > 0L) (snap.usedBytes.toDouble() / snap.limitBytes).toFloat() else 0f

        rv.setInt(R.id.cmp_root, "setBackgroundResource", pal.bgDrawableRes)
        rv.setInt(R.id.cmp_pct, "setBackgroundResource", pal.pillDrawableRes)

        rv.setTextColor(R.id.cmp_title, pal.textSecondary)
        rv.setTextColor(R.id.cmp_pct, barCol)
        rv.setTextColor(R.id.cmp_refresh, pal.textSecondary)
        rv.setTextColor(R.id.cmp_used, pal.textPrimary)
        rv.setTextColor(R.id.cmp_rem, if (snap.overBytes > 0L) pal.badColor else pal.textSecondary)

        val ttl = if (snap.simBadge != null) "DATAFLOW · ${snap.simBadge}" else "DATAFLOW"
        rv.setTextViewText(R.id.cmp_title, ttl)
        rv.setTextViewText(R.id.cmp_pct, "${snap.percent}%")
        rv.setTextViewText(R.id.cmp_used, fmt(c, snap.usedBytes, hide))
        rv.setTextViewText(
            R.id.cmp_rem,
            when {
                snap.isPausedWindow -> "Paused"
                snap.overBytes > 0L -> "+${fmt(c, snap.overBytes, hide)} over"
                else -> "${fmt(c, snap.remainingBytes, hide)} left"
            }
        )
        rv.setImageViewBitmap(R.id.cmp_hbar, WidgetBitmapRenderer.horizontalBar(c, frac, pal, barCol))

        rv.setOnClickPendingIntent(R.id.cmp_root, openAppIntent(c, cfg.widgetId, 0))
        rv.setOnClickPendingIntent(R.id.cmp_refresh, refreshBroadcastIntent(c, cfg))
        return rv
    }

    private fun buildDailyStats(c: Context, cfg: WidgetConfig, snap: WidgetSnapshot, options: Bundle?): RemoteViews {
        val pal = WidgetThemeResolver.resolve(c, cfg)
        val rv = RemoteViews(c.packageName, R.layout.widget_daily_stats)
        val hide = cfg.hideNumbers

        rv.setInt(R.id.stats_root, "setBackgroundResource", pal.bgDrawableRes)
        rv.setInt(R.id.stats_refresh, "setBackgroundResource", pal.circleBtnDrawableRes)
        rv.setInt(R.id.stats_tile_yday, "setBackgroundResource", pal.pillDrawableRes)
        rv.setInt(R.id.stats_tile_avg, "setBackgroundResource", pal.pillDrawableRes)
        rv.setInt(R.id.stats_tile_target, "setBackgroundResource", pal.pillDrawableRes)

        rv.setTextColor(R.id.stats_brand, pal.textSecondary)
        rv.setTextColor(R.id.stats_today, pal.textPrimary)
        rv.setTextColor(R.id.stats_today_lbl, pal.textSecondary)
        rv.setTextColor(R.id.stats_refresh, pal.textSecondary)
        rv.setTextColor(R.id.stats_yday_lbl, pal.textMuted)
        rv.setTextColor(R.id.stats_yday_val, pal.textPrimary)
        rv.setTextColor(R.id.stats_avg_lbl, pal.textMuted)
        rv.setTextColor(R.id.stats_avg_val, pal.textPrimary)
        rv.setTextColor(R.id.stats_tgt_lbl, pal.textMuted)
        rv.setTextColor(R.id.stats_tgt_val, pal.accentColor)

        rv.setTextViewText(R.id.stats_brand, if (snap.simBadge != null) "DAILY USAGE · ${snap.simBadge}" else "DAILY USAGE · 7 DAYS")
        rv.setTextViewText(R.id.stats_today, fmt(c, snap.todayBytes, hide))
        rv.setTextViewText(R.id.stats_today_lbl, "today · ${snap.updatedLabel.lowercase(Locale.getDefault())}")
        rv.setTextViewText(R.id.stats_yday_val, fmt(c, snap.yesterdayBytes, hide))
        rv.setTextViewText(R.id.stats_avg_val, fmt(c, snap.dailyAvgBytes, hide))
        rv.setTextViewText(R.id.stats_tgt_val, fmt(c, snap.dailyTargetBytes, hide))

        rv.setImageViewBitmap(
            R.id.stats_chart_img,
            WidgetBitmapRenderer.sevenDayChart(c, snap.sevenDayBars, snap.dailyTargetBytes, pal)
        )

        val showFooter = cfg.density == 2
        rv.setViewVisibility(R.id.stats_footer_row, if (showFooter) View.VISIBLE else View.GONE)

        rv.setOnClickPendingIntent(R.id.stats_root, openAppIntent(c, cfg.widgetId, 2))
        rv.setOnClickPendingIntent(R.id.stats_refresh, refreshBroadcastIntent(c, cfg))
        return rv
    }
}

object DataFlowWidgetHub {
    const val ACTION_REFRESH_WIDGET = "app.viday.ACTION_REFRESH_WIDGET"
    private const val JOB_ID = 7101

    private val providerSpecs = listOf(
        Pair(DashboardWidgetProvider::class.java, WidgetKind.DASHBOARD),
        Pair(CompactWidgetProvider::class.java, WidgetKind.COMPACT),
        Pair(DailyStatsWidgetProvider::class.java, WidgetKind.DAILY_STATS)
    )

    fun hasAnyWidgets(c: Context): Boolean {
        return try {
            val mgr = AppWidgetManager.getInstance(c)
            providerSpecs.any { mgr.getAppWidgetIds(ComponentName(c, it.first)).isNotEmpty() }
        } catch (_: Exception) {
            false
        }
    }

    /** Schedules a single non-duplicate periodic JobScheduler job only when widgets exist. */
    fun syncBackgroundJob(c: Context) {
        try {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (!hasAnyWidgets(c)) {
                js.cancel(JOB_ID)
                return
            }
            val alreadyScheduled = js.allPendingJobs.any { it.id == JOB_ID }
            if (alreadyScheduled) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(c, WidgetRefreshJobService::class.java))
                .setPeriodic(30 * 60_000L)
                .setPersisted(true)
                .setRequiresBatteryNotLow(true)
                .build()
            js.schedule(info)
        } catch (_: Exception) {
        }
    }

    /** Refreshes all placed widget instances across every widget provider cleanly. */
    fun refreshAllWidgets(c: Context, preloadedAppUsage: Usage? = null) {
        try {
            val mgr = AppWidgetManager.getInstance(c)
            for ((cls, kind) in providerSpecs) {
                val ids = mgr.getAppWidgetIds(ComponentName(c, cls))
                for (id in ids) {
                    val cfg = WidgetPrefs.load(c, id, kind)
                    val snap = WidgetDataLoader.load(c, cfg, preloadedAppUsage)
                    val opts = mgr.getAppWidgetOptions(id)
                    mgr.updateAppWidget(id, WidgetRenderer.buildRemoteViews(c, cfg, snap, opts))
                }
            }
            syncBackgroundJob(c)
        } catch (_: Exception) {
        }
    }

    fun refreshSingleWidget(c: Context, widgetId: Int, kind: WidgetKind) {
        try {
            val mgr = AppWidgetManager.getInstance(c)
            val cfg = WidgetPrefs.load(c, widgetId, kind)
            val snap = WidgetDataLoader.load(c, cfg)
            val opts = mgr.getAppWidgetOptions(widgetId)
            mgr.updateAppWidget(widgetId, WidgetRenderer.buildRemoteViews(c, cfg, snap, opts))
        } catch (_: Exception) {
        }
    }
}

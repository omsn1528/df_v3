package app.viday

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.view.WindowManager
import android.app.usage.NetworkStats
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.telephony.TelephonyManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class AInfo(val name: String, val icon: Drawable?, val pkg: String? = null)

class AppRow(
    val uid: Int,
    val originalName: String,
    val name: String,
    val icon: Drawable?,
    val rx: Long,
    val tx: Long,
    val fg: Long,
    val bg: Long,
    val hidden: Boolean,
    val isRenamed: Boolean,
    val isEdited: Boolean,
    val isRemoved: Boolean,
    val isSystem: Boolean = false,
    val pkgName: String? = null
) {
    val total: Long get() = rx + tx
}

@Suppress("DEPRECATION")
class MainActivity : Activity() {

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val HORIZ = LinearLayout.HORIZONTAL
    private val VERT = LinearLayout.VERTICAL

    private var dark = false
    private lateinit var pal: Pal
    private lateinit var body: FrameLayout
    private lateinit var nav: LinearLayout
    private val navPills = ArrayList<FrameLayout>()
    private val navIcons = ArrayList<IconView>()
    private val navLabels = ArrayList<TextView>()

    private var tab = 0
    private var onboarding = false
    private var obPage = 0
    private var obMode = 0
    private var obLimV = 2f
    private var obLimU = "GB"
    private var obSm = 0
    private var obEm = 0
    private var obCday = 1
    private var obNotif = true
    private var useWifi = false
    private var usage: Usage? = null
    private var wifiUsage: Usage? = null
    private var days: List<Day> = emptyList()
    private var wifiDays: List<Day> = emptyList()
    private var allAppRows: List<AppRow> = emptyList()
    private var appPeriodUsage: Usage? = null
    private var appQuery = ""
    private var showSmallApps = false
    private var showHiddenApps = false
    private var showSystemApps = false
    private var hourly: List<Double>? = null
    private var hourlyWin: Win? = null
    private var more = false
    private var speedTv: TextView? = null
    private var lastFrac = 0f
    private var pendingText: String? = null
    private var pendingExportKind: String? = null
    private var backCb: Any? = null
    private var bottomInset = 0
    private val tabScrollY = IntArray(5)
    private var activeScrollView: ScrollView? = null
    private var displayedTab: Int = -1
    private var pendingScrollRestoreTab: Int = -1

    private val hd = Handler(Looper.getMainLooper())
    private var lastR = -1L
    private var lastX = -1L
    private var lastT = 0L
    private var coldLaunchPending = false
    private var autoUpdateScheduled = false
    @Volatile private var loadSeq = 0L
    @Volatile private var updateSheetOpen = false

    companion object {
        const val Context_CONNECTIVITY = android.content.Context.CONNECTIVITY_SERVICE
        const val TELEPHONY = android.content.Context.TELEPHONY_SERVICE
        private val fastExec = Executors.newSingleThreadExecutor()
        private val bgExec = Executors.newSingleThreadExecutor()
        private val appInfoCache = ConcurrentHashMap<Int, AInfo>()
        @Volatile private var cachedHourlyWinStart: Long = 0L
        @Volatile private var cachedHourlyType: Int = -1
        @Volatile private var cachedHourlyAt: Long = 0L
        @Volatile private var cachedHourlyVals: List<Double>? = null
        @Volatile private var cachedWifiDays: List<Day> = emptyList()
        @Volatile private var cachedWifiDaysAt: Long = 0L
        @Volatile private var lastAutoUpdateAttemptMs: Long = 0L
        @Volatile private var cachedAvailableUpdate: UpdateManifest? = null
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(s: Bundle?) {
        val sp = P.sp(this)
        val th = sp.getInt("theme", 1)
        dark = th == 2 || (th == 0 &&
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
        setTheme(if (dark) R.style.Theme_DataFlow_Dark else R.style.Theme_DataFlow_Light)
        super.onCreate(s)
        pal = Pal(dark)
        window.setBackgroundDrawable(ColorDrawable(pal.bg))
        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.card
        if (!dark) {
            var f = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= 26) f = f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = f
        }
        val intentTab = intent?.getIntExtra("target_tab", -1) ?: -1
        tab = if (intentTab in 0..4) intentTab else (s?.getInt("tab", 0) ?: 0)
        s?.getIntArray("tab_scroll_y")?.let { saved ->
            for (i in 0 until minOf(tabScrollY.size, saved.size)) {
                tabScrollY[i] = saved[i]
            }
        }
        pendingExportKind = s?.getString("pending_export_kind")
        val root = LinearLayout(this)
        root.orientation = VERT
        root.setBackgroundColor(pal.bg)
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
        nav = buildNav()
        root.addView(nav, LinearLayout.LayoutParams(MATCH, WRAP))
        root.setOnApplyWindowInsetsListener { _, ins ->
            val l: Int
            val t: Int
            val r: Int
            val b: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val i = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                l = i.left; t = i.top; r = i.right; b = i.bottom
            } else {
                l = ins.systemWindowInsetLeft; t = ins.systemWindowInsetTop
                r = ins.systemWindowInsetRight; b = ins.systemWindowInsetBottom
            }
            root.setPadding(l, t, r, 0)
            bottomInset = b
            applyBottomInset()
            ins
        }
        setContentView(root)
        Eng.ensureChannel(this)
        if (!sp.getBoolean("onboarded", false)) {
            initOnboardingState(fromPrefs = false)
            showOnboarding()
        } else {
            usage = try { P.loadUsageSnapshot(this) } catch (_: Throwable) { null }
            val cutoff = System.currentTimeMillis() - 30L * 86_400_000L
            days = try { Db.get(this).recentSince(cutoff) } catch (_: Throwable) { emptyList() }
            show(tab)
            handleActionIntent(intent)
            coldLaunchPending = true
            scheduleDelayedAutoUpdateCheck()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleActionIntent(intent)) return
        val target = intent?.getIntExtra("target_tab", -1) ?: -1
        if (!onboarding && target in 0..4) {
            go(target)
        }
    }

    private fun handleActionIntent(i: Intent?): Boolean {
        if (i?.action != Eng.ACTION_STOP_APP_DATA) return false
        val nid = i.getIntExtra("notif_id", -1)
        if (nid > 0) {
            try {
                (getSystemService(NotificationManager::class.java)).cancel(nid)
            } catch (_: Exception) {
            }
        }
        val pkg = i.getStringExtra("pkg").orEmpty()
        i.action = null
        if (pkg.isNotBlank()) {
            openAppDataSettings(pkg)
        } else if (!onboarding) {
            go(1)
        }
        return true
    }

    private fun openAppDataSettings(pkg: String) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
            toast("Open Mobile data & Wi-Fi to restrict internet access.")
        } catch (_: Exception) {
            toast("Unable to open system settings for $pkg.")
            if (!onboarding) go(1)
        }
    }

    private fun saveActiveScroll() {
        val sv = activeScrollView
        if (sv != null && displayedTab in 0..4 && !onboarding && pendingScrollRestoreTab != displayedTab) {
            tabScrollY[displayedTab] = sv.scrollY
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        saveActiveScroll()
        out.putInt("tab", tab)
        out.putIntArray("tab_scroll_y", tabScrollY)
        pendingExportKind?.let { out.putString("pending_export_kind", it) }
    }

    override fun onResume() {
        super.onResume()
        val pendingApk = AppUpdater.pendingInstallFile
        if (pendingApk != null && pendingApk.exists() && AppUpdater.canInstallPackages(this)) {
            AppUpdater.pendingInstallFile = null
            AppUpdater.launchInstaller(this, pendingApk)
        }
        if (onboarding) {
            showOnboarding()
        } else {
            val isColdResume = coldLaunchPending
            coldLaunchPending = false
            bgExec.execute {
                try {
                    Eng.schedule(applicationContext)
                    LiveMonitorService.sync(applicationContext)
                    SmartMonitorController.sync(applicationContext)
                } catch (_: Throwable) {
                }
            }
            load()
            if (!isColdResume) {
                scheduleDelayedAutoUpdateCheck()
            }
            if (tab == 0 && more) startSpeed()
        }
    }

    override fun onPause() {
        saveActiveScroll()
        stopSpeed()
        super.onPause()
    }

    override fun onBackPressed() {
        if (!onboarding && tab != 0) go(0) else super.onBackPressed()
    }

    private fun applyBottomInset() {
        val navShown = nav.visibility == View.VISIBLE
        nav.setPadding(0, 0, 0, if (navShown) bottomInset else 0)
        body.setPadding(0, 0, 0, if (navShown) 0 else bottomInset)
    }

    private fun syncBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val want = !onboarding && tab != 0
        val d = onBackInvokedDispatcher
        val cur = backCb as? android.window.OnBackInvokedCallback
        if (want && cur == null) {
            val cb = android.window.OnBackInvokedCallback { go(0) }
            backCb = cb
            d.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        } else if (!want && cur != null) {
            d.unregisterOnBackInvokedCallback(cur)
            backCb = null
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun bgTick() {
        bgExec.execute {
            try {
                Eng.tick(applicationContext)
                LiveMonitorService.sync(applicationContext)
                SmartMonitorController.sync(applicationContext)
            } catch (_: Throwable) {
            }
        }
    }

    private fun safeShowDialog(dlg: Dialog): Boolean {
        if (isFinishing || isDestroyed) return false
        return try {
            val decor = window?.decorView
            if (decor != null && !decor.isAttachedToWindow) return false
            dlg.show()
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun scheduleDelayedAutoUpdateCheck() {
        if (autoUpdateScheduled || onboarding) return
        autoUpdateScheduled = true
        hd.postDelayed({
            autoUpdateScheduled = false
            if (!isFinishing && !isDestroyed && !onboarding) {
                maybeAutoCheckUpdate()
            }
        }, 1600L)
    }

    private fun openUrl(url: String) {
        try {
            val uri = Uri.parse(url)
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
                toast("Blocked unsafe link.")
                return
            }
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            toast("No app on this phone can open that link.")
        }
    }

    private fun tx(text: String, sp: Float = 14f, color: Int = pal.text, bold: Boolean = false): TextView {
        val v = TextView(this)
        v.text = text
        v.textSize = sp
        v.setTextColor(color)
        if (bold) v.setTypeface(v.typeface, Typeface.BOLD)
        return v
    }

    private fun ct(text: String, sp: Float = 14f, color: Int = pal.text, bold: Boolean = false): TextView {
        val v = tx(text, sp, color, bold)
        v.gravity = Gravity.CENTER
        return v
    }

    private fun LinearLayout.add(v: View, top: Int = 0): LinearLayout {
        addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(top) })
        return this
    }

    private fun card(pad: Int = 16): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = VERT
        c.background = roundStroke(pal.card, pal.line, 20, 1f)
        c.setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        return c
    }

    private fun segPills(options: List<String>, selected: Int, onSelect: (Int) -> Unit): View {
        val wrap = LinearLayout(this)
        wrap.orientation = HORIZ
        wrap.background = roundStroke(pal.card, pal.line, 14, 1f)
        wrap.setPadding(dp(3), dp(3), dp(3), dp(3))
        for ((idx, label) in options.withIndex()) {
            val active = idx == selected
            val b = tx(label, 12f, if (active) 0xFFFFFFFF.toInt() else pal.sub, active)
            b.gravity = Gravity.CENTER
            b.setPadding(dp(12), dp(6), dp(12), dp(6))
            b.background = if (active) round(pal.accent, 11) else round(0, 11)
            b.isClickable = true
            b.setOnClickListener { if (idx != selected) onSelect(idx) }
            wrap.addView(b)
        }
        return wrap
    }

    private fun screen(build: (LinearLayout) -> Unit): View {
        val col = LinearLayout(this)
        col.orientation = VERT
        col.setPadding(dp(16), dp(12), dp(16), dp(24))
        build(col)
        val sv = ScrollView(this)
        sv.addView(col, ViewGroup.LayoutParams(MATCH, WRAP))
        return sv
    }

    private fun iconBtn(kind: Int, desc: String, onClick: () -> Unit): View {
        val f = FrameLayout(this)
        f.contentDescription = desc
        f.isClickable = true
        f.background = rippled(0, 24, pal.line)
        f.addView(IconView(this, kind, pal.text), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        f.setOnClickListener { onClick() }
        return f
    }

    private fun btn(label: String, filled: Boolean = false, onClick: () -> Unit): TextView {
        val b = tx(label, 14f, if (filled) 0xFFFFFFFF.toInt() else pal.accent, true)
        b.gravity = Gravity.CENTER
        b.minHeight = dp(48)
        b.setPadding(dp(16), 0, dp(16), 0)
        b.isClickable = true
        b.background = rippled(if (filled) pal.accent else pal.tint, 14, pal.line)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun titleBar(col: LinearLayout, title: String, back: Boolean) {
        val r = LinearLayout(this)
        r.orientation = HORIZ
        r.gravity = Gravity.CENTER_VERTICAL
        if (back) r.addView(iconBtn(5, "Back") { go(0) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        r.addView(tx(title, 22f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        col.add(r)
    }

    private fun kv(k: String, v: String, vc: Int = pal.text): View {
        val r = LinearLayout(this)
        r.orientation = HORIZ
        r.minimumHeight = dp(36)
        r.gravity = Gravity.CENTER_VERTICAL
        r.addView(tx(k, 14f, pal.sub), LinearLayout.LayoutParams(0, WRAP, 1f))
        r.addView(tx(v, 14f, vc))
        return r
    }

    private fun tm(min: Int): String = LocalTime.of(min / 60, min % 60).format(DateTimeFormatter.ofPattern("h:mm a"))
    private fun tms(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("h:mm a"))
    private fun dts(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, h:mm a"))
    private fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    private fun dateLabel(ms: Long): String = dateOf(ms).format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy"))
    private fun dayLabel(ms: Long): String = dateOf(ms).format(DateTimeFormatter.ofPattern("d MMM"))

    private fun ver(): String =
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

    private fun notes(flags: Int, unc: Long): List<String> {
        val l = ArrayList<String>()
        if (flags and Eng.F_LATE_START != 0) l.add("Started mid-window, so earlier data isn't included here.")
        if (flags and Eng.F_REBOOT != 0) l.add("Phone rebooted during this window; a brief gap wasn't recorded.")
        if (flags and Eng.F_RESET != 0) l.add("System counter reset mid-window; that jump was skipped safely.")
        if (flags and Eng.F_LATE_END != 0 || unc > 0) l.add("Window closed late; about ${fmt(this, unc)} couldn't be assigned.")
        if (flags and Eng.F_CUT != 0) l.add("Saved early because your counting schedule changed.")
        return l
    }

    private fun hasGap(flags: Int, unc: Long): Boolean =
        (flags and (Eng.F_REBOOT or Eng.F_RESET or Eng.F_LATE_END)) != 0 || unc > 0

    // Styled EditText + custom bottom-sheet helpers
    private fun styledInput(hintText: String, initial: String = "", inputFlags: Int = InputType.TYPE_CLASS_TEXT): EditText {
        val et = EditText(this)
        et.hint = hintText
        et.setText(initial)
        et.setSelection(et.text.length)
        et.inputType = inputFlags
        et.textSize = 15f
        et.setTextColor(pal.text)
        et.setHintTextColor(pal.sub)
        et.background = roundStroke(pal.bg, pal.line, 12, 1f)
        et.setPadding(dp(14), dp(12), dp(14), dp(12))
        et.isSingleLine = true
        return et
    }

    private fun showSheet(build: (dlg: Dialog, sheet: LinearLayout) -> Unit) {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val rad = dpf(24f)
        val sheet = LinearLayout(this)
        sheet.orientation = VERT
        val bg = GradientDrawable()
        bg.setColor(pal.card)
        bg.cornerRadii = floatArrayOf(rad, rad, rad, rad, 0f, 0f, 0f, 0f)
        sheet.background = bg
        sheet.setPadding(dp(20), dp(10), dp(20), dp(24))

        val grab = View(this)
        grab.background = round(pal.line, 2)
        sheet.addView(grab, LinearLayout.LayoutParams(dp(40), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        })

        build(dlg, sheet)

        val sv = ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(sheet, ViewGroup.LayoutParams(MATCH, WRAP))
        dlg.setContentView(sv)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setGravity(Gravity.BOTTOM)
            setLayout(minOf(resources.displayMetrics.widthPixels, dp(560)), WRAP)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setWindowAnimations(R.style.DfSheetAnim)
            setDimAmount(0.52f)
        }
        dlg.setCanceledOnTouchOutside(true)
        safeShowDialog(dlg)
    }

    private fun sheetHead(dlg: Dialog, sheet: LinearLayout, title: String, subtitle: String? = null) {
        val head = LinearLayout(this)
        head.orientation = HORIZ
        head.gravity = Gravity.CENTER_VERTICAL
        val tc = LinearLayout(this)
        tc.orientation = VERT
        tc.addView(tx(title, 19f, pal.text, true))
        if (!subtitle.isNullOrBlank()) {
            tc.addView(tx(subtitle, 12.5f, pal.sub), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
        }
        head.addView(tc, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
        val close = iconBtn(8, "Close") { dlg.dismiss() }
        close.background = rippled(pal.tint, 20, pal.line)
        head.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)))
        sheet.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun sheetButtons(
        leftLabel: String,
        leftClick: () -> Unit,
        rightLabel: String,
        destructive: Boolean = false,
        rightClick: () -> Unit
    ): View {
        val row = LinearLayout(this)
        row.orientation = HORIZ
        val cancelBtn = btn(leftLabel) { leftClick() }
        cancelBtn.background = rippledStroke(pal.bg, pal.line, 14, pal.line)
        cancelBtn.setTextColor(pal.text)
        row.addView(cancelBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })

        val okBtn = tx(rightLabel, 14f, 0xFFFFFFFF.toInt(), true)
        okBtn.gravity = Gravity.CENTER
        okBtn.minHeight = dp(48)
        okBtn.setPadding(dp(16), 0, dp(16), 0)
        okBtn.isClickable = true
        okBtn.background = rippled(if (destructive) pal.bad else pal.accent, 14, pal.line)
        okBtn.setOnClickListener { rightClick() }
        row.addView(okBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
        return row
    }

    private fun confirmSheet(
        title: String,
        message: String,
        confirmLabel: String,
        destructive: Boolean = false,
        onConfirm: () -> Unit
    ) {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, title)
            val msgBox = LinearLayout(this)
            msgBox.orientation = VERT
            msgBox.background = round(if (destructive) 0x14D02F2F else pal.tint, 14)
            msgBox.setPadding(dp(14), dp(12), dp(14), dp(12))
            msgBox.add(tx(message, 13.5f, pal.text))
            sheet.add(msgBox, 12)
            sheet.add(
                sheetButtons("Cancel", { dlg.dismiss() }, confirmLabel, destructive) {
                    dlg.dismiss()
                    onConfirm()
                },
                16
            )
        }
    }

    private fun dayGridSheet(title: String, subtitle: String, selectedDay: Int, onPick: (Int) -> Unit) {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, title, subtitle)
            val grid = LinearLayout(this)
            grid.orientation = VERT
            var dayNum = 1
            for (r in 0 until 4) {
                val row = LinearLayout(this)
                row.orientation = HORIZ
                for (c in 0 until 7) {
                    val d = dayNum++
                    val active = d == selectedDay
                    val cell = ct(d.toString(), 14f, if (active) 0xFFFFFFFF.toInt() else pal.text, active)
                    cell.minHeight = dp(42)
                    cell.isClickable = true
                    cell.background = if (active) {
                        rippled(pal.accent, 12, pal.line)
                    } else {
                        rippledStroke(pal.bg, pal.line, 12, pal.line)
                    }
                    cell.setOnClickListener {
                        dlg.dismiss()
                        onPick(d)
                    }
                    val lp = LinearLayout.LayoutParams(0, dp(42), 1f)
                    if (c < 6) lp.rightMargin = dp(6)
                    row.addView(cell, lp)
                }
                grid.add(row, if (r == 0) 0 else 6)
            }
            sheet.add(grid, 14)
            sheet.add(tx("Days 1–28 work across every month including February.", 11.5f, pal.sub), 10)
            sheet.add(btn("Cancel") { dlg.dismiss() }, 12)
        }
    }

    private fun choiceSheet(
        title: String,
        subtitle: String?,
        options: List<Pair<String, String?>>,
        selectedIdx: Int,
        onPick: (Int) -> Unit
    ) {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, title, subtitle)
            for ((idx, opt) in options.withIndex()) {
                val sel = idx == selectedIdx
                val r = LinearLayout(this)
                r.orientation = HORIZ
                r.gravity = Gravity.CENTER_VERTICAL
                r.setPadding(dp(14), dp(12), dp(14), dp(12))
                r.background = rippledStroke(
                    if (sel) pal.tint else pal.bg,
                    if (sel) pal.accent else pal.line,
                    14,
                    pal.line
                )
                r.isClickable = true
                val col = LinearLayout(this)
                col.orientation = VERT
                col.addView(tx(opt.first, 14.5f, if (sel) pal.accent else pal.text, true))
                if (!opt.second.isNullOrBlank()) {
                    col.addView(tx(opt.second!!, 12f, pal.sub), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
                }
                r.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(10) })
                val dot = ct(if (sel) "✓" else "", 13f, 0xFFFFFFFF.toInt(), true)
                dot.background = if (sel) round(pal.accent, 12) else roundStroke(pal.card, pal.line, 12, 1.5f)
                r.addView(dot, LinearLayout.LayoutParams(dp(24), dp(24)))
                r.setOnClickListener {
                    dlg.dismiss()
                    onPick(idx)
                }
                sheet.add(r, if (idx == 0) 14 else 8)
            }
            sheet.add(btn("Cancel") { dlg.dismiss() }, 12)
        }
    }

    // ---------------------------------------------------------------- navigation

    private fun buildNav(): LinearLayout {
        navPills.clear()
        navIcons.clear()
        navLabels.clear()
        val wrap = LinearLayout(this)
        wrap.orientation = VERT
        wrap.setBackgroundColor(pal.card)
        val div = View(this)
        div.setBackgroundColor(pal.line)
        wrap.addView(div, LinearLayout.LayoutParams(MATCH, 1))

        val n = LinearLayout(this)
        n.orientation = HORIZ
        val names = listOf("Home", "Apps", "Analytics", "History", "Settings")
        for (i in 0..4) {
            val item = LinearLayout(this)
            item.orientation = VERT
            item.gravity = Gravity.CENTER
            item.isClickable = true
            item.contentDescription = names[i]
            item.background = rippled(0, 0, pal.line)

            val pill = FrameLayout(this)
            val ic = IconView(this, i, pal.sub)
            pill.addView(ic, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            item.addView(pill, LinearLayout.LayoutParams(dp(44), dp(28)))

            val lb = tx(names[i], 10.5f, pal.sub)
            item.addView(lb, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) })
            item.setOnClickListener { go(i) }
            navPills.add(pill)
            navIcons.add(ic)
            navLabels.add(lb)
            n.addView(item, LinearLayout.LayoutParams(0, dp(62), 1f))
        }
        wrap.addView(n, LinearLayout.LayoutParams(MATCH, WRAP))
        return wrap
    }

    private fun updateNav() {
        for (i in 0..4) {
            val sel = tab == i
            navPills[i].background = if (sel) round(pal.tint, 14) else null
            navIcons[i].tint = if (sel) pal.accent else pal.sub
            navIcons[i].invalidate()
            navLabels[i].setTextColor(if (sel) pal.accent else pal.sub)
            navLabels[i].setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun show(t: Int) {
        saveActiveScroll()
        tab = t
        displayedTab = t
        stopSpeed()
        body.removeAllViews()
        val v = when (t) {
            0 -> homeView()
            1 -> appsView()
            2 -> analyticsView()
            3 -> historyView()
            else -> settingsView()
        }
        val sv = v as? ScrollView
        activeScrollView = sv
        body.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        if (sv != null) {
            val targetY = tabScrollY[t].coerceAtLeast(0)
            if (targetY > 0) {
                pendingScrollRestoreTab = t
                val vto = sv.viewTreeObserver
                vto.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                    override fun onGlobalLayout() {
                        val observer = sv.viewTreeObserver
                        if (observer.isAlive) observer.removeOnGlobalLayoutListener(this)
                        if (pendingScrollRestoreTab == t && displayedTab == t && !onboarding) {
                            sv.scrollTo(0, targetY)
                            tabScrollY[t] = sv.scrollY
                            pendingScrollRestoreTab = -1
                        }
                    }
                })
            } else {
                pendingScrollRestoreTab = -1
            }
            sv.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                if (!onboarding && displayedTab == t && pendingScrollRestoreTab != t) {
                    tabScrollY[t] = scrollY
                }
            }
        } else {
            pendingScrollRestoreTab = -1
        }
        updateNav()
        syncBack()
        if (t == 0 && more) startSpeed()
    }

    private fun go(t: Int) {
        show(t)
        load()
    }

    // ---------------------------------------------------------------- data loading

    private fun safeScaledDrawable(d: Drawable?): Drawable? {
        if (d == null) return null
        return try {
            val sizePx = dp(36).coerceIn(48, 128)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            d.setBounds(0, 0, sizePx, sizePx)
            d.draw(cv)
            BitmapDrawable(resources, bmp)
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveProfileActivity(uid: Int): Triple<String, Drawable?, String?>? {
        if (Build.VERSION.SDK_INT < 21) return null
        return try {
            val um = getSystemService(UserManager::class.java) ?: return null
            val la = getSystemService(LauncherApps::class.java) ?: return null
            for (profile in um.userProfiles) {
                val acts = try { la.getActivityList(null, profile) } catch (_: Throwable) { emptyList() }
                for (act in acts) {
                    if (act.applicationInfo.uid == uid) {
                        val lbl = act.label?.toString()?.takeIf { it.isNotBlank() }
                            ?: act.applicationInfo.loadLabel(packageManager)?.toString()
                            ?: act.applicationInfo.packageName
                        val icon = try {
                            safeScaledDrawable(act.getBadgedIcon(0))
                        } catch (_: Throwable) {
                            safeScaledDrawable(act.applicationInfo.loadIcon(packageManager))
                        }
                        return Triple(lbl, icon, act.applicationInfo.packageName)
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun info(uid: Int): AInfo {
        appInfoCache[uid]?.let { return it }
        if (uid == NetworkStats.Bucket.UID_TETHERING) return AInfo("Hotspot (tethering)", null)
        if (uid == NetworkStats.Bucket.UID_REMOVED) return AInfo("Removed apps", null)
        val appUid = DataMath.appIdOf(uid)
        val isDualOrWork = DataMath.userIdOf(uid) > 0
        when (appUid) {
            0 -> return AInfo("Android OS / Kernel", null)
            1000 -> return AInfo("Android system", null)
            1001 -> return AInfo("Phone & Mobile Radio", null)
            1013 -> return AInfo("Media server", null)
            1051 -> return AInfo("DNS resolver (netd)", null)
            1052 -> return AInfo("Network daemon (mDNS)", null)
        }
        val pm = packageManager
        val directPkgs = try { pm.getPackagesForUid(uid)?.takeIf { it.isNotEmpty() } } catch (_: Throwable) { null }
        val namedPkg = if (directPkgs == null) {
            try { DataMath.stripUidPackageSuffix(pm.getNameForUid(uid))?.let { arrayOf(it) } } catch (_: Throwable) { null }
        } else null
        val profileResolved = if (isDualOrWork && directPkgs == null && namedPkg == null) {
            resolveProfileActivity(uid)
        } else null
        val fallbackPkgs = if (directPkgs == null && namedPkg == null && isDualOrWork) {
            try {
                pm.getPackagesForUid(appUid)?.takeIf { it.isNotEmpty() }
                    ?: DataMath.stripUidPackageSuffix(pm.getNameForUid(appUid))?.let { arrayOf(it) }
            } catch (_: Throwable) {
                null
            }
        } else null

        val pk = directPkgs ?: namedPkg ?: fallbackPkgs
        if (profileResolved != null) {
            val fullLabel = DataMath.formatProfileLabel(profileResolved.first, uid)
            val resolved = AInfo(fullLabel, profileResolved.second, profileResolved.third ?: pk?.firstOrNull())
            appInfoCache[uid] = resolved
            return resolved
        }
        if (pk == null || pk.isEmpty()) {
            val label = when {
                appUid in 0 until 10000 -> "System daemon (UID $appUid)"
                isDualOrWork -> DataMath.formatProfileLabel("App $appUid", uid)
                else -> "Other app (UID $uid)"
            }
            return AInfo(label, null)
        }
        val chosen = if (pk.size > 1) {
            pk.firstOrNull {
                try { pm.getLaunchIntentForPackage(it) != null } catch (_: Throwable) { false }
            } ?: pk[0]
        } else {
            pk[0]
        }
        val resolved = try {
            val ai = if (Build.VERSION.SDK_INT >= 33) {
                pm.getApplicationInfo(chosen, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getApplicationInfo(chosen, 0)
            }
            val baseLabel = pm.getApplicationLabel(ai).toString().ifBlank { chosen }
            val fullLabel = DataMath.formatProfileLabel(baseLabel, uid)
            val rawIcon = try { pm.getApplicationIcon(ai) } catch (_: Throwable) { null }
            AInfo(fullLabel, safeScaledDrawable(rawIcon), chosen)
        } catch (_: Throwable) {
            AInfo(DataMath.formatProfileLabel(chosen, uid), null, chosen)
        }
        appInfoCache[uid] = resolved
        return resolved
    }

    private fun buildAppRows(u: Usage?, includeZeroOverrides: Boolean = true): List<AppRow> {
        if (u == null) return emptyList()
        val ovMap = P.appOverrides(this)
        val byUid = HashMap<Int, AppUse>()
        for (au in u.apps) byUid[au.uid] = au
        if (!useWifi && includeZeroOverrides) {
            for (uid in ovMap.keys) {
                if (!byUid.containsKey(uid)) {
                    byUid[uid] = AppUse(uid, 0L, 0L, 0L, 0L)
                }
            }
        }
        val rows = ArrayList<AppRow>()
        for ((uid, au) in byUid) {
            val ov = if (useWifi) null else ovMap[uid]
            val ovForHidden = ovMap[uid]
            val ai = info(uid)
            val rx = ov?.rx ?: au.rx
            val tx = ov?.tx ?: au.tx
            val total = rx + tx
            val hidden = ovForHidden?.hidden ?: false
            if (total <= 0L && ov == null) continue
            val customName = ovForHidden?.name?.takeIf { it.isNotBlank() }
            val displayName = customName ?: ai.name
            val baseUid = if (uid >= 100000) uid % 100000 else uid
            val isSys = baseUid in 0 until 10000 &&
                uid != NetworkStats.Bucket.UID_TETHERING &&
                uid != NetworkStats.Bucket.UID_REMOVED
            rows.add(
                AppRow(
                    uid = uid,
                    originalName = ai.name,
                    name = displayName,
                    icon = ai.icon,
                    rx = rx,
                    tx = tx,
                    fg = au.fg,
                    bg = au.bg,
                    hidden = hidden,
                    isRenamed = customName != null && customName != ai.name,
                    isEdited = ov?.rx != null || ov?.tx != null,
                    isRemoved = uid == NetworkStats.Bucket.UID_REMOVED,
                    isSystem = isSys,
                    pkgName = ai.pkg
                )
            )
        }
        return rows.sortedByDescending { it.total }.take(150)
    }

    private fun hourlyOf(w: Win, netType: Int = ConnectivityManager.TYPE_MOBILE): List<Double> {
        val now = System.currentTimeMillis()
        val prevVals = cachedHourlyVals
        if (prevVals != null && cachedHourlyWinStart == w.s && cachedHourlyType == netType && now - cachedHourlyAt < 60_000L) {
            return prevVals
        }
        val out = Eng.netQueryWindowHourly(this, w, netType)
        cachedHourlyWinStart = w.s
        cachedHourlyType = netType
        cachedHourlyAt = now
        cachedHourlyVals = out
        return out
    }

    private fun load() {
        val activeTab = tab
        val needHourly = activeTab == 2
        val needApps = activeTab == 1
        val wantWifi = useWifi && (activeTab == 1 || activeTab == 2)
        val period = P.appPeriod(this)
        val seq = ++loadSeq

        fastExec.execute {
            try {
                val now = System.currentTimeMillis()
                val cutoff = now - 30L * 86_400_000L
                val u = Eng.live(this)
                P.saveUsageSnapshot(this, u)
                val net = Eng.netMode(this)
                val d = Db.get(this).recentSince(cutoff)

                var wu: Usage? = null
                var wDays: List<Day> = cachedWifiDays
                if (wantWifi && net) {
                    val cw = u.win
                    if (cw != null) {
                        val wr = Eng.netQuery(this, cw.s, now, ConnectivityManager.TYPE_WIFI)
                        if (wr != null) wu = Usage(cw, wr.rx, wr.tx, 0, 0, 0, wr.apps, true, now)
                    }
                    if (activeTab == 2 && (cachedWifiDays.isEmpty() || now - cachedWifiDaysAt > 120_000L)) {
                        val lim = P.limitBytes(this)
                        val maxWins = if (P.secondWinOn(this)) 60 else 30
                        val list = ArrayList<Day>()
                        for (win in Cycle.list(this, maxWins, now)) {
                            if (win.e <= now && win.s >= cutoff) {
                                val r = Eng.netQuery(this, win.s, win.e, ConnectivityManager.TYPE_WIFI)
                                if (r != null) list.add(Day(win.s, win.e, r.rx, r.tx, lim, 0, 0, 0L, 0))
                            }
                        }
                        wDays = list
                        cachedWifiDays = list
                        cachedWifiDaysAt = now
                    }
                }

                val periodU: Usage? = if (needApps) {
                    if (period == 0 && !useWifi && u.ok) u
                    else {
                        val netType = if (useWifi) ConnectivityManager.TYPE_WIFI else ConnectivityManager.TYPE_MOBILE
                        Eng.usageForAppPeriod(this, period, netType)
                    }
                } else {
                    null
                }
                val rows = if (needApps) buildAppRows(periodU, includeZeroOverrides = (period == 0)) else allAppRows
                val hw: Win? = if (needHourly && net && P.mode(this) == 0)
                    (u.win ?: Cycle.list(this, 1, now).firstOrNull()) else null
                val hv: List<Double>? = if (hw != null) {
                    hourlyOf(hw, if (wantWifi) ConnectivityManager.TYPE_WIFI else ConnectivityManager.TYPE_MOBILE)
                } else null

                runOnUiThread {
                    if (isFinishing || isDestroyed || seq != loadSeq) return@runOnUiThread
                    usage = u
                    if (wantWifi) wifiUsage = wu
                    if (needApps) appPeriodUsage = periodU
                    days = d.toList()
                    if (wantWifi && activeTab == 2) wifiDays = wDays.toList()
                    if (needApps) allAppRows = rows.toList()
                    if (needHourly) { hourly = hv?.toList(); hourlyWin = hw }
                    if (!onboarding) show(tab)
                }

                // Phase 2: non-blocking background maintenance
                bgExec.execute {
                    try {
                        Eng.checkAlerts(applicationContext, u)
                        Eng.updateOngoingNotification(applicationContext, u)
                        LiveMonitorService.sync(applicationContext)
                        if (net) {
                            val beforeCount = d.size
                            Eng.finalizeNet(applicationContext, false)
                            val refreshed = Db.get(applicationContext).recentSince(System.currentTimeMillis() - 30L * 86_400_000L)
                            if (refreshed.size != beforeCount || refreshed.firstOrNull()?.s != d.firstOrNull()?.s) {
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        days = refreshed.toList()
                                        if (!onboarding && (tab == 0 || tab == 2 || tab == 3)) show(tab)
                                    }
                                }
                            }
                        }
                        DataFlowWidgetHub.refreshAllWidgets(applicationContext, u)
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    /** Window start -> full Day record, from saved records plus the live window. */
    private fun dayMap(wifi: Boolean = false): Map<Long, Day> {
        val m = HashMap<Long, Day>()
        val srcDays = if (wifi) wifiDays else days
        for (d in srcDays) m[d.s] = d
        val u = if (wifi) wifiUsage else usage
        val w = u?.win
        if (u != null && w != null && u.ok) {
            val lim = if (wifi) P.limitBytes(this) else P.effectiveLimitBytes(this, w.s)
            m[w.s] = Day(w.s, w.e, u.rx, u.tx, lim, u.src, u.flags, u.unc, 0)
        }
        return m
    }

    private fun series(wifi: Boolean = false): Map<Long, Long> {
        val m = HashMap<Long, Long>()
        val srcDays = if (wifi) wifiDays else days
        for (d in srcDays) m[d.s] = d.total
        val u = if (wifi) wifiUsage else usage
        val w = u?.win
        if (u != null && w != null && u.ok) m[w.s] = u.total
        return m
    }

    private fun forecast(u: Usage?): Long? {
        if (u == null) return null
        val w = u.win ?: return null
        if (!u.ok || (u.flags and Eng.F_LATE_START) != 0) return null
        val el = u.at - w.s
        if (el < 30 * 60_000L) return null
        return (u.total.toDouble() * (w.e - w.s) / el).toLong()
    }

    // ---------------------------------------------------------------- speed

    private val speedTick = object : Runnable {
        override fun run() {
            val tv = speedTv
            if (tv != null && tab == 0 && more) {
                val r = TrafficStats.getMobileRxBytes()
                val x = TrafficStats.getMobileTxBytes()
                val t = SystemClock.elapsedRealtime()
                if (lastT > 0 && lastR >= 0 && r >= 0 && x >= 0 && t > lastT) {
                    val dr = ((r - lastR) * 1000 / (t - lastT)).coerceAtLeast(0)
                    val dx = ((x - lastX) * 1000 / (t - lastT)).coerceAtLeast(0)
                    tv.text = "Down ${fmt(this@MainActivity, dr)}/s  Up ${fmt(this@MainActivity, dx)}/s"
                }
                lastR = r; lastX = x; lastT = t
                hd.postDelayed(this, 2000)
            }
        }
    }

    private fun startSpeed() {
        lastT = 0
        hd.removeCallbacks(speedTick)
        hd.post(speedTick)
    }

    private fun stopSpeed() {
        hd.removeCallbacks(speedTick)
    }

    // ---------------------------------------------------------------- HOME

    private fun status(u: Usage?): Pair<String, Int> {
        if (u == null) return Pair("Loading...", pal.sub)
        if (!u.ok) return Pair("Data access needed", pal.bad)
        val w = u.win ?: return Pair("Paused · Resumes ${tms(Cycle.nextStart(this, u.at))}", pal.sub)
        if (hasGap(u.flags, u.unc)) return Pair("Partial data recorded", pal.warn)
        if ((u.flags and Eng.F_LATE_START) != 0) return Pair("Active · Started mid-window", pal.good)
        return Pair("Active · Resets ${tms(w.e)}", pal.good)
    }

    private fun stat(label: String, value: String, sub: String?): View {
        val c = card(14)
        c.add(tx(label, 12f, pal.sub))
        c.add(tx(value, 18f, pal.text, true), 2)
        if (sub != null) c.add(tx(sub, 11f, pal.sub), 2)
        return c
    }

    private fun connText(): String {
        return try {
            val cm = getSystemService(Context_CONNECTIVITY) as ConnectivityManager
            val n = cm.activeNetwork
            val cap = if (n != null) cm.getNetworkCapabilities(n) else null
            when {
                cap == null -> "Offline"
                cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data (counted)"
                cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi (not counted)"
                else -> "Other network (not counted)"
            }
        } catch (e: Exception) {
            "Unknown"
        }
    }

    private fun operatorName(): String {
        return try {
            val n = (getSystemService(TELEPHONY) as TelephonyManager).networkOperatorName
            if (n.isNullOrEmpty()) "Unknown" else n
        } catch (e: Exception) {
            "Unknown"
        }
    }

    private fun homeView(): View = screen { col ->
        val u = usage
        val monthly = P.mode(this) == 1

        val top = LinearLayout(this)
        top.orientation = HORIZ
        top.gravity = Gravity.CENTER_VERTICAL
        val logo = ImageView(this)
        logo.setImageResource(R.drawable.ic_logo)
        logo.contentDescription = "DataFlow logo"
        top.addView(logo, LinearLayout.LayoutParams(dp(38), dp(38)))
        val ttl = LinearLayout(this)
        ttl.orientation = VERT
        ttl.setPadding(dp(10), 0, dp(8), 0)
        ttl.addView(tx("DataFlow", 21f, pal.text, true))
        val schedSub = if (monthly) "Monthly cycle · Day ${P.cycleDay(this)}"
        else "${tm(P.startMin(this))} – ${tm(P.endMin(this))} · Daily"
        ttl.addView(tx(schedSub, 12f, pal.sub))
        top.addView(ttl, LinearLayout.LayoutParams(0, WRAP, 1f))
        val refChip = tx("Refresh", 12.5f, pal.accent, true)
        refChip.setPadding(dp(13), dp(8), dp(13), dp(8))
        refChip.background = rippled(pal.tint, 12, pal.line)
        refChip.isClickable = true
        refChip.setOnClickListener { load(); toast("Refreshed") }
        top.addView(refChip)
        col.add(top)

        val st = status(u)
        val pill = tx(st.first, 12.5f, st.second, true)
        pill.setPadding(dp(11), dp(5), dp(11), dp(5))
        pill.background = round(pal.tint, 12)
        col.addView(pill, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) })

        val curWin = u?.win
        val baseLim = if (curWin != null) P.baseLimitForWindow(this, curWin.s) else P.limitBytes(this)
        val bonus = if (curWin != null) P.rolloverBonusBytes(this, curWin.s) else 0L
        val lim = baseLim + bonus
        val used = u?.total ?: 0L
        val frac = (used.toDouble() / lim).toFloat()
        val pct = DataMath.percentUsed(used, lim)
        val main = card()
        main.gravity = Gravity.CENTER_HORIZONTAL
        val ring = RingView(this)
        ring.ringColor = if (frac >= 1f) pal.bad else if (frac >= 0.75f) pal.warn else pal.accent
        ring.trackColor = pal.line
        ring.t1 = if (u == null) "-" else "$pct%"
        ring.t2 = "used"
        ring.c1 = pal.text
        ring.c2 = pal.sub
        ring.contentDescription = "$pct percent of your data limit used"
        ring.frac = lastFrac
        ring.animateTo(minOf(frac, 1f))
        lastFrac = minOf(frac, 1f)
        main.addView(ring, LinearLayout.LayoutParams(dp(186), dp(186)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        main.add(ct(fmt(this, used), 28f, pal.text, true), 8)
        main.add(ct("of ${fmt(this, lim)}", 13.5f, pal.sub))
        val limNotes = ArrayList<String>()
        if (P.weekendLimitOn(this) && !monthly && curWin != null) {
            val dow = Cycle.dateOf(curWin.s).dayOfWeek
            if (dow == java.time.DayOfWeek.SATURDAY || dow == java.time.DayOfWeek.SUNDAY) {
                limNotes.add("Weekend limit active")
            }
        }
        if (bonus > 0L) limNotes.add("+${fmt(this, bonus)} rolled over")
        if (limNotes.isNotEmpty()) {
            main.add(ct(limNotes.joinToString(" · "), 12f, pal.accent, true), 4)
        }
        val hrDiv = View(this)
        hrDiv.setBackgroundColor(pal.line)
        main.addView(hrDiv, LinearLayout.LayoutParams(MATCH, 1).apply { topMargin = dp(12) })
        val metaRow = LinearLayout(this)
        metaRow.orientation = HORIZ
        metaRow.gravity = Gravity.CENTER_VERTICAL
        val remTv = if (used > lim) tx("${fmt(this, used - lim)} over limit", 13f, pal.bad, true)
        else tx("${fmt(this, lim - used)} left", 13f, pal.text, true)
        metaRow.addView(remTv, LinearLayout.LayoutParams(0, WRAP, 1f))
        val updTxt = if (u != null) "Updated ${tms(u.at)}" else ""
        metaRow.addView(tx(updTxt, 12f, pal.sub))
        main.addView(metaRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        col.add(main, 12)

        val m = series()
        val now = System.currentTimeMillis()
        val cur = u?.win
        val prevKey = m.keys.filter { cur == null || it < cur.s }.maxOrNull()
        val mr = Cycle.monthRange(this, now)
        val monthEntries = m.filter { it.key >= mr.s && it.key < mr.e }
        val month = monthEntries.values.sum()
        val mday = P.monthStartDay(this)
        val monthSub = if (mday == 1) null else "since ${dateOf(mr.s).format(DateTimeFormatter.ofPattern("d MMM"))}"
        val monthAvgSub = monthSub ?: "this month"
        val avgVal = if (monthEntries.isEmpty()) "-" else fmt(this, month / monthEntries.size)
        val high = monthEntries.entries.maxByOrNull { it.value }
        fun row(a: View, b: View, top: Int) {
            val r = LinearLayout(this)
            r.orientation = HORIZ
            r.addView(a, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
            r.addView(b, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
            col.add(r, top)
        }
        row(
            stat(if (monthly) "Last cycle" else "Yesterday", if (prevKey != null) fmt(this, m[prevKey] ?: 0L) else "-", null),
            stat("Average", avgVal, monthAvgSub), 12
        )
        row(
            stat("This month", fmt(this, month), monthSub),
            stat("Highest", if (high != null) fmt(this, high.value) else "-", if (high != null) dateOf(high.key).format(DateTimeFormatter.ofPattern("d MMM")) else null), 12
        )

        val moreCard = card()
        val head = LinearLayout(this)
        head.orientation = HORIZ
        head.gravity = Gravity.CENTER_VERTICAL
        head.minimumHeight = dp(40)
        head.isClickable = true
        head.addView(tx("More info", 15f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        val toggle = tx(if (more) "Hide" else "Show", 14f, pal.accent, true)
        head.addView(toggle)
        val box = LinearLayout(this)
        box.orientation = VERT
        box.visibility = if (more) View.VISIBLE else View.GONE
        if (u != null && u.ok) {
            box.add(kv("Downloaded", fmt(this, u.rx)))
            box.add(kv("Uploaded", fmt(this, u.tx)))
        }
        val sv = tx("Measuring", 14f, pal.text)
        val srow = LinearLayout(this)
        srow.orientation = HORIZ
        srow.minimumHeight = dp(36)
        srow.gravity = Gravity.CENTER_VERTICAL
        srow.addView(tx("Live speed", 14f, pal.sub), LinearLayout.LayoutParams(0, WRAP, 1f))
        srow.addView(sv)
        box.add(srow)
        speedTv = sv
        box.add(kv("Connection", connText()))
        box.add(kv("Network", operatorName()))
        if (cur != null) box.add(kv("Window", "${tms(cur.s)} to ${tms(cur.e)}"))
        if (u != null) box.add(kv("Measured with", if (u.src == 0) "System statistics" else "Counter snapshots (approx.)"))
        if (u != null) for (n in notes(u.flags, u.unc)) box.add(tx(n, 12f, pal.warn), 6)
        head.setOnClickListener {
            more = !more
            box.visibility = if (more) View.VISIBLE else View.GONE
            toggle.text = if (more) "Hide" else "Show"
            if (more) startSpeed() else stopSpeed()
        }
        moreCard.add(head)
        moreCard.add(box)
        col.add(moreCard, 12)

        col.add(ct("DataFlow ${ver()}", 11f, pal.sub), 20)
    }

    // ---------------------------------------------------------------- APPS

    private fun appMiniTag(label: String, warn: Boolean = false): TextView {
        val t = tx(label, 10f, if (warn) pal.warn else pal.accent, true)
        t.setPadding(dp(6), dp(2), dp(6), dp(2))
        val bgColor = if (warn) 0x22A86400 else pal.tint
        t.background = round(bgColor, 6)
        return t
    }

    private fun buildAppRowCard(ar: AppRow, mx: Double, windowTotal: Long): View {
        val c = LinearLayout(this)
        c.orientation = VERT
        c.setPadding(dp(14), dp(12), dp(14), dp(12))
        c.background = rippledStroke(pal.card, pal.line, 16, pal.line)
        c.isClickable = true

        val top = LinearLayout(this)
        top.orientation = HORIZ
        top.gravity = Gravity.CENTER_VERTICAL
        if (ar.icon != null) {
            val iv = ImageView(this)
            iv.setImageDrawable(ar.icon)
            top.addView(iv, LinearLayout.LayoutParams(dp(34), dp(34)))
        } else {
            val lt = ct(ar.name.take(1).uppercase(), 14f, pal.accent, true)
            lt.background = round(pal.tint, 17)
            top.addView(lt, LinearLayout.LayoutParams(dp(34), dp(34)))
        }

        val nameRow = LinearLayout(this)
        nameRow.orientation = HORIZ
        nameRow.gravity = Gravity.CENTER_VERTICAL
        nameRow.setPadding(dp(10), 0, dp(8), 0)
        val nameTv = tx(ar.name, 14.5f, pal.text, true)
        nameTv.maxLines = 1
        nameTv.ellipsize = android.text.TextUtils.TruncateAt.END
        nameRow.addView(nameTv, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (ar.isRemoved) nameRow.addView(appMiniTag("Uninstalled", true), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(5) })
        else if (ar.isRenamed) nameRow.addView(appMiniTag("Renamed"), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(5) })
        else if (ar.isEdited) nameRow.addView(appMiniTag("Edited", true), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(5) })
        else if (ar.hidden) nameRow.addView(appMiniTag("Hidden"), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(5) })

        top.addView(nameRow, LinearLayout.LayoutParams(0, WRAP, 1f))
        val share = if (windowTotal > 0L) ((ar.total * 100L) / windowTotal).toInt() else 0
        val totRow = LinearLayout(this)
        totRow.orientation = HORIZ
        totRow.gravity = Gravity.CENTER_VERTICAL
        totRow.addView(tx(fmt(this, ar.total), 14.5f, pal.text, true))
        val pctTv = tx("($share%)", 14f, pal.sub)
        totRow.addView(pctTv, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(4) })
        top.addView(totRow)
        c.addView(top)

        val frac = (ar.total / mx).toFloat().coerceIn(0.02f, 1f)
        val bar = ProgBar(this)
        bar.trackColor = pal.line
        bar.fillColor = pal.accent
        bar.setFraction(frac)
        c.addView(bar, LinearLayout.LayoutParams(MATCH, dp(6)).apply { topMargin = dp(8) })

        val subRow = LinearLayout(this)
        subRow.orientation = HORIZ
        val leftSub = when {
            ar.isRenamed -> "Orig: ${ar.originalName}"
            ar.fg + ar.bg > 0L -> "${((ar.fg * 100L) / (ar.fg + ar.bg)).toInt()}% foreground"
            ar.isSystem -> "System service"
            else -> if (useWifi) "Wi-Fi usage" else "Mobile data"
        }
        val rightSub = "↓ ${fmt(this, ar.rx)} · ↑ ${fmt(this, ar.tx)}"
        val lTv = tx(leftSub, 11.5f, pal.sub)
        lTv.maxLines = 1
        lTv.ellipsize = android.text.TextUtils.TruncateAt.END
        subRow.addView(lTv, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
        subRow.addView(tx(rightSub, 11.5f, pal.sub))
        c.addView(subRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        c.setOnClickListener { appDialog(ar) }
        return c
    }

    private fun sortApps(list: List<AppRow>, sortIdx: Int): List<AppRow> = when (sortIdx) {
        1 -> list.sortedByDescending { it.bg }
        2 -> list.sortedByDescending { it.fg }
        3 -> list.sortedBy { it.name.lowercase(Locale.getDefault()) }
        else -> list.sortedByDescending { it.total }
    }

    private fun populateAppList(listCol: LinearLayout, w: Win?) {
        listCol.removeAllViews()
        val q = appQuery.trim().lowercase(Locale.getDefault())
        val sortIdx = P.appSort(this)
        val minKb = P.appMinKb(this)
        val minBytes = minKb.toLong() * P.base(this)
        val filtered = allAppRows.filter {
            q.isEmpty() ||
                it.name.lowercase(Locale.getDefault()).contains(q) ||
                it.originalName.lowercase(Locale.getDefault()).contains(q)
        }
        val activeUser = sortApps(
            filtered.filter { !it.hidden && !it.isSystem && (it.total > 0L || it.isEdited || it.isRenamed) },
            sortIdx
        )
        val userVisible = if (minBytes > 0L && q.isEmpty()) {
            activeUser.filter { it.total >= minBytes || it.isEdited || it.isRenamed || it.isRemoved }
        } else {
            activeUser
        }
        val smallUser = if (minBytes > 0L && q.isEmpty()) {
            activeUser.filter { it.total < minBytes && !it.isEdited && !it.isRenamed && !it.isRemoved }
        } else {
            emptyList()
        }
        val sysVisible = sortApps(
            filtered.filter { !it.hidden && it.isSystem && (it.total > 0L || it.isEdited || it.isRenamed) },
            sortIdx
        )
        val hidden = sortApps(filtered.filter { it.hidden }, sortIdx)

        if (userVisible.isEmpty() && smallUser.isEmpty() && sysVisible.isEmpty() && hidden.isEmpty()) {
            val emptyMsg = when {
                q.isNotEmpty() -> "No apps match \"$appQuery\"."
                w == null -> "No counting window is available for this period."
                useWifi -> "No app has used Wi-Fi data in this period yet."
                else -> "No app has used mobile data in this period yet."
            }
            listCol.add(card().add(tx(emptyMsg, 14f, pal.sub)), 12)
            return
        }

        val activeU = appPeriodUsage ?: if (useWifi) wifiUsage else usage
        val activeTotal = activeU?.total
            ?: (userVisible.sumOf { it.total } + smallUser.sumOf { it.total } + sysVisible.sumOf { it.total })
        val mx = ((userVisible + smallUser + sysVisible).maxOfOrNull { it.total } ?: 1L).coerceAtLeast(1L).toDouble()
        for (ar in userVisible) {
            listCol.add(buildAppRowCard(ar, mx, activeTotal), 8)
        }

        if (smallUser.isNotEmpty()) {
            val smSum = smallUser.sumOf { it.total }
            val sc = card(14)
            val sHead = LinearLayout(this)
            sHead.orientation = HORIZ
            sHead.gravity = Gravity.CENTER_VERTICAL
            sHead.minimumHeight = dp(36)
            sHead.isClickable = true
            val minLabel = if (minKb >= 1024) "1 MB" else "$minKb KB"
            sHead.addView(
                tx("Small usage (< $minLabel) (${smallUser.size}) · ${fmt(this, smSum)}", 14f, pal.text, true),
                LinearLayout.LayoutParams(0, WRAP, 1f)
            )
            val sTog = tx(if (showSmallApps) "Hide" else "Show", 13f, pal.accent, true)
            sHead.addView(sTog)
            val sBox = LinearLayout(this)
            sBox.orientation = VERT
            sBox.visibility = if (showSmallApps) View.VISIBLE else View.GONE
            val sMx = (smallUser.maxOfOrNull { it.total } ?: 1L).coerceAtLeast(1L).toDouble()
            for (ar in smallUser) sBox.add(buildAppRowCard(ar, sMx, activeTotal), 8)
            sHead.setOnClickListener {
                showSmallApps = !showSmallApps
                sBox.visibility = if (showSmallApps) View.VISIBLE else View.GONE
                sTog.text = if (showSmallApps) "Hide" else "Show"
            }
            sc.add(sHead)
            sc.add(sBox)
            listCol.add(sc, 10)
        }

        if (sysVisible.isNotEmpty()) {
            val sysSum = sysVisible.sumOf { it.total }
            val sc = card(14)
            val sHead = LinearLayout(this)
            sHead.orientation = HORIZ
            sHead.gravity = Gravity.CENTER_VERTICAL
            sHead.minimumHeight = dp(36)
            sHead.isClickable = true
            sHead.addView(
                tx("System services (${sysVisible.size}) · ${fmt(this, sysSum)}", 14f, pal.text, true),
                LinearLayout.LayoutParams(0, WRAP, 1f)
            )
            val sTog = tx(if (showSystemApps) "Hide" else "Show", 13f, pal.accent, true)
            sHead.addView(sTog)
            val sBox = LinearLayout(this)
            sBox.orientation = VERT
            sBox.visibility = if (showSystemApps) View.VISIBLE else View.GONE
            val sMx = (sysVisible.maxOfOrNull { it.total } ?: 1L).coerceAtLeast(1L).toDouble()
            for (ar in sysVisible) sBox.add(buildAppRowCard(ar, sMx, activeTotal), 8)
            sHead.setOnClickListener {
                showSystemApps = !showSystemApps
                sBox.visibility = if (showSystemApps) View.VISIBLE else View.GONE
                sTog.text = if (showSystemApps) "Hide" else "Show"
            }
            sc.add(sHead)
            sc.add(sBox)
            listCol.add(sc, 10)
        }

        if (hidden.isNotEmpty()) {
            val hc = card(14)
            val hHead = LinearLayout(this)
            hHead.orientation = HORIZ
            hHead.gravity = Gravity.CENTER_VERTICAL
            hHead.minimumHeight = dp(36)
            hHead.isClickable = true
            hHead.addView(tx("Hidden apps (${hidden.size})", 14f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
            val hTog = tx(if (showHiddenApps) "Hide" else "Show", 13f, pal.accent, true)
            hHead.addView(hTog)
            val hBox = LinearLayout(this)
            hBox.orientation = VERT
            hBox.visibility = if (showHiddenApps) View.VISIBLE else View.GONE
            val hMx = (hidden.maxOfOrNull { it.total } ?: 1L).coerceAtLeast(1L).toDouble()
            for (ar in hidden) hBox.add(buildAppRowCard(ar, hMx, activeTotal), 8)
            hHead.setOnClickListener {
                showHiddenApps = !showHiddenApps
                hBox.visibility = if (showHiddenApps) View.VISIBLE else View.GONE
                hTog.text = if (showHiddenApps) "Hide" else "Show"
            }
            hc.add(hHead)
            hc.add(hBox)
            listCol.add(hc, 10)
        }
    }

    private fun appFilterSheet() {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Filter & Sort", "Customize your App usage list")
            val curSort = P.appSort(this)
            val sortNames = listOf("Total data used", "Background data", "Foreground data", "App name (A–Z)")
            sheet.add(tx("SORT ORDER", 11.5f, pal.sub, true), 12)
            for ((idx, label) in sortNames.withIndex()) {
                val active = idx == curSort
                val r = LinearLayout(this)
                r.orientation = HORIZ
                r.gravity = Gravity.CENTER_VERTICAL
                r.setPadding(dp(14), dp(12), dp(14), dp(12))
                r.background = roundStroke(if (active) pal.tint else pal.bg, if (active) pal.accent else pal.line, 12, 1f)
                r.isClickable = true
                r.addView(tx(label, 14f, if (active) pal.accent else pal.text, active), LinearLayout.LayoutParams(0, WRAP, 1f))
                if (active) r.addView(tx("✓", 14f, pal.accent, true))
                r.setOnClickListener {
                    P.sp(this).edit().putInt("app_sort", idx).apply()
                    dlg.dismiss()
                    show(1)
                }
                sheet.add(r, 8)
            }

            val curKb = P.appMinKb(this)
            val kbOpts = listOf(0 to "Show all apps individually", 100 to "Group small usage (< 100 KB)", 1024 to "Group small usage (< 1 MB)")
            sheet.add(tx("SMALL USAGE GROUPING", 11.5f, pal.sub, true), 16)
            for ((valKb, label) in kbOpts) {
                val active = curKb == valKb
                val r = LinearLayout(this)
                r.orientation = HORIZ
                r.gravity = Gravity.CENTER_VERTICAL
                r.setPadding(dp(14), dp(12), dp(14), dp(12))
                r.background = roundStroke(if (active) pal.tint else pal.bg, if (active) pal.accent else pal.line, 12, 1f)
                r.isClickable = true
                r.addView(tx(label, 14f, if (active) pal.accent else pal.text, active), LinearLayout.LayoutParams(0, WRAP, 1f))
                if (active) r.addView(tx("✓", 14f, pal.accent, true))
                r.setOnClickListener {
                    P.sp(this).edit().putInt("min_kb", valKb).apply()
                    dlg.dismiss()
                    show(1)
                }
                sheet.add(r, 8)
            }
            sheet.add(btn("Done", true) { dlg.dismiss() }, 16)
        }
    }

    private fun appsView(): View = screen { col ->
        val header = LinearLayout(this)
        header.orientation = HORIZ
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(tx("App usage", 24f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(segPills(listOf("Mobile", "Wi-Fi"), if (useWifi) 1 else 0) { idx ->
            useWifi = idx == 1
            load()
        })
        col.add(header)

        val period = P.appPeriod(this)
        val activeU = appPeriodUsage ?: if (useWifi) wifiUsage else usage
        val w = activeU?.win ?: Cycle.appPeriodRange(this, period, System.currentTimeMillis())

        if (Build.VERSION.SDK_INT < 29) {
            col.add(card().add(tx("Per-app network statistics require Android 10 or newer.", 14f, pal.sub)), 12)
        } else if (!Eng.hasUsageAccess(this)) {
            val c = card()
            c.add(tx("Per-app figures come from Android's own network statistics, which needs Usage access. DataFlow only reads data counters, never what you do inside apps.", 14f, pal.text))
            c.add(btn("Open Usage access settings", true) { openUsage() }, 12)
            col.add(c, 12)
        } else {
            val pillBg = if (dark) pal.card else 0xFFE9EEF5.toInt()
            // Search bar with left magnifier + right filter sliders inside container
            val searchWrap = LinearLayout(this)
            searchWrap.orientation = HORIZ
            searchWrap.gravity = Gravity.CENTER_VERTICAL
            searchWrap.background = roundStroke(pillBg, pal.line, 14, 1f)
            searchWrap.setPadding(dp(12), dp(2), dp(6), dp(2))
            val searchIcon = IconView(this, 10, pal.sub)
            searchWrap.addView(searchIcon, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) })
            val et = EditText(this)
            et.hint = "Search apps or original names..."
            et.setText(appQuery)
            et.setTextColor(pal.text)
            et.setHintTextColor(pal.sub)
            et.textSize = 14f
            et.background = null
            et.isSingleLine = true
            searchWrap.addView(et, LinearLayout.LayoutParams(0, WRAP, 1f))
            val clrBtn = tx("✕", 14f, pal.sub, true)
            clrBtn.setPadding(dp(8), dp(8), dp(6), dp(8))
            clrBtn.visibility = if (appQuery.isNotEmpty()) View.VISIBLE else View.GONE
            searchWrap.addView(clrBtn)
            val filterActive = P.appSort(this) != 0 || P.appMinKb(this) != 100
            val filterBtn = iconBtn(11, "Filter & Sort") { appFilterSheet() }
            (((filterBtn as? ViewGroup)?.getChildAt(0)) as? IconView)?.tint = if (filterActive) pal.accent else pal.sub
            filterBtn.setPadding(dp(8), dp(8), dp(8), dp(8))
            searchWrap.addView(filterBtn, LinearLayout.LayoutParams(dp(34), dp(34)))
            col.add(searchWrap, 12)

            // Period selector pill strip
            val listCol = LinearLayout(this)
            listCol.orientation = VERT

            val controlsScroll = HorizontalScrollView(this)
            controlsScroll.isHorizontalScrollBarEnabled = false
            val controlsRow = LinearLayout(this)
            controlsRow.orientation = HORIZ
            controlsRow.gravity = Gravity.CENTER_VERTICAL

            val periodLabels = listOf("Today", "Yesterday", "Day before yesterday", "This month", "Previous month")
            for ((idx, lbl) in periodLabels.withIndex()) {
                val active = idx == period
                val chip = tx(lbl, 12.5f, if (active) 0xFFFFFFFF.toInt() else pal.text, active)
                chip.setPadding(dp(14), dp(7), dp(14), dp(7))
                chip.background = round(if (active) pal.accent else pillBg, 18)
                chip.isClickable = true
                chip.setOnClickListener {
                    P.sp(this).edit().putInt("app_period", idx).apply()
                    load()
                }
                controlsRow.addView(chip, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) })
            }
            controlsScroll.addView(controlsRow)
            col.add(controlsScroll, 10)

            populateAppList(listCol, w)
            col.add(listCol, 4)

            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    appQuery = s?.toString() ?: ""
                    clrBtn.visibility = if (appQuery.isNotEmpty()) View.VISIBLE else View.GONE
                    populateAppList(listCol, w)
                }
            })
            clrBtn.setOnClickListener {
                et.setText("")
            }
        }
    }

    private fun appDialog(ar: AppRow) {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val period = P.appPeriod(this)
        val activeU = appPeriodUsage ?: if (useWifi) wifiUsage else usage
        val total = activeU?.total ?: 0L
        val share = if (total > 0) ar.total * 100.0 / total else 0.0

        val content = LinearLayout(this)
        content.orientation = VERT
        content.background = roundStroke(pal.card, pal.line, 20, 1f)
        content.setPadding(dp(20), dp(18), dp(20), dp(18))

        val head = LinearLayout(this)
        head.orientation = HORIZ
        head.gravity = Gravity.CENTER_VERTICAL
        val titleCol = LinearLayout(this)
        titleCol.orientation = VERT
        titleCol.addView(tx(ar.name, 20f, pal.text, true))
        val subTags = ArrayList<String>()
        if (ar.isRenamed) subTags.add("Original: ${ar.originalName}")
        if (ar.hidden) subTags.add("Hidden")
        if (ar.isEdited) subTags.add("Usage edited")
        if (ar.isRemoved) subTags.add("Uninstalled")
        if (ar.isSystem) subTags.add("System")
        if (useWifi) subTags.add("Wi-Fi view")
        if (subTags.isNotEmpty()) {
            titleCol.addView(tx(subTags.joinToString(" · "), 12f, pal.sub))
        }
        head.addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(iconBtn(8, "Close") { dlg.dismiss() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        content.add(head)

        val summary = LinearLayout(this)
        summary.orientation = VERT
        summary.background = round(pal.tint, 16)
        summary.setPadding(dp(14), dp(12), dp(14), dp(12))
        summary.add(kv("Total", fmt(this, ar.total)))
        summary.add(kv("Downloaded", fmt(this, ar.rx)))
        summary.add(kv("Uploaded", fmt(this, ar.tx)))
        summary.add(kv("Share of period", "${String.format("%.1f", share)}%"))
        if (ar.fg + ar.bg > 0) {
            summary.add(kv("Foreground", fmt(this, ar.fg)))
            summary.add(kv("Background", fmt(this, ar.bg)))
        } else {
            summary.add(tx("Foreground and background split is not reported by this device.", 12f, pal.sub), 4)
        }
        content.add(summary, 12)

        // Timely usage section (Hourly for Today/Yesterday/Day before yesterday; Daily for Month ranges)
        val timelyBox = LinearLayout(this)
        timelyBox.orientation = VERT
        timelyBox.add(tx("TIMELY USAGE", 12f, pal.sub, true), 14)
        val w = activeU?.win ?: Cycle.appPeriodRange(this, period, System.currentTimeMillis())
        val isMultiDay = period == 3 || period == 4
        val netType = if (useWifi) ConnectivityManager.TYPE_WIFI else ConnectivityManager.TYPE_MOBILE
        if (w == null || !Eng.netMode(this)) {
            timelyBox.add(tx("Breakdown is available when Usage access is enabled.", 12f, pal.sub), 4)
        } else {
            val loadingTv = tx(if (isMultiDay) "Loading daily breakdown..." else "Loading hourly breakdown...", 12f, pal.sub)
            timelyBox.add(loadingTv, 4)
            Thread {
                try {
                    val rawSlots = if (isMultiDay) {
                        Eng.netQueryUidDaily(this, ar.uid, w, netType)
                    } else {
                        Eng.netQueryUidHourly(this, ar.uid, w, netType)
                    }
                    val rawSum = rawSlots.sumOf { it.bytes }
                    val scaledSlots = if (rawSum > 0L && ar.total != rawSum) {
                        rawSlots.map { h -> HourUse(h.s, h.e, (h.bytes.toDouble() * ar.total / rawSum).toLong()) }
                    } else {
                        rawSlots
                    }
                    val nonZero = scaledSlots.filter { it.bytes > 0L }
                    runOnUiThread {
                        if (!dlg.isShowing || isFinishing || isDestroyed) return@runOnUiThread
                        timelyBox.removeView(loadingTv)
                        if (nonZero.isEmpty()) {
                            timelyBox.add(tx("No detailed usage recorded in this period.", 12f, pal.sub), 4)
                        } else {
                            val peak = nonZero.maxByOrNull { it.bytes }!!
                            val peakTitle = if (isMultiDay) {
                                "Peak day: ${dayLabel(peak.s)} (${fmt(this, peak.bytes)})"
                            } else {
                                "Peak: ${tms(peak.s)} – ${tms(peak.e)} (${fmt(this, peak.bytes)})"
                            }
                            timelyBox.add(tx(peakTitle, 12f, pal.accent, true), 4)
                            val hb = BarView(this, pal)
                            hb.vals = scaledSlots.map { it.bytes.toDouble() }
                            hb.labels = if (isMultiDay) {
                                scaledSlots.map { dateOf(it.s).dayOfMonth.toString() }
                            } else {
                                scaledSlots.map { tms(it.s).replace(":00", "").replace(" ", "") }
                            }
                            val defaultHint = if (isMultiDay) "Tap any bar to see exact day usage." else "Tap any bar to see exact hour usage."
                            val selTv = tx(defaultHint, 12f, pal.sub)
                            hb.onBarClick = { idx ->
                                if (idx in scaledSlots.indices) {
                                    val h = scaledSlots[idx]
                                    selTv.text = if (isMultiDay) {
                                        "${dayLabel(h.s)}: ${fmt(this, h.bytes)}"
                                    } else {
                                        "${tms(h.s)} – ${tms(h.e)}: ${fmt(this, h.bytes)}"
                                    }
                                    selTv.setTextColor(pal.accent)
                                } else {
                                    selTv.text = defaultHint
                                    selTv.setTextColor(pal.sub)
                                }
                            }
                            timelyBox.addView(hb, LinearLayout.LayoutParams(MATCH, dp(110)).apply { topMargin = dp(6) })
                            timelyBox.add(selTv, 4)
                        }
                    }
                } catch (_: Throwable) {
                }
            }.start()
        }
        content.add(timelyBox)

        // User Modification Buttons: Rename, Edit usage (Mobile), Hide/Unhide, Reset to original
        if (useWifi) {
            content.add(btn("Rename app") { dlg.dismiss(); renameAppDialog(ar) }, 14)
        } else {
            val r1 = LinearLayout(this)
            r1.orientation = HORIZ
            r1.addView(btn("Rename app") { dlg.dismiss(); renameAppDialog(ar) },
                LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
            r1.addView(btn("Edit data usage") { dlg.dismiss(); editAppUsageDialog(ar) },
                LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
            content.add(r1, 14)
        }

        val r2 = LinearLayout(this)
        r2.orientation = HORIZ
        r2.addView(btn(if (ar.hidden) "Unhide app" else "Hide app") {
            val cur = P.appOverrides(this)[ar.uid] ?: AppOv()
            P.updateAppOverride(this, ar.uid, cur.copy(hidden = !ar.hidden))
            dlg.dismiss()
            toast(if (ar.hidden) "App unhidden." else "App hidden.")
            load()
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })

        val resetBtn = btn("Reset to original") {
            P.resetAppOverride(this, ar.uid)
            dlg.dismiss()
            toast("Restored original app settings.")
            load()
        }
        resetBtn.setTextColor(pal.bad)
        r2.addView(resetBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
        content.add(r2, 8)

        if (!ar.pkgName.isNullOrBlank()) {
            content.add(btn("Open Android app data settings") {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ar.pkgName}")))
                } catch (_: Exception) {
                    toast("Unable to open system settings for ${ar.pkgName}")
                }
            }, 8)
        }

        content.add(btn("Close", true) { dlg.dismiss() }, 10)

        val sv = ScrollView(this)
        sv.addView(content, ViewGroup.LayoutParams(MATCH, WRAP))
        dlg.setContentView(sv)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(minOf(resources.displayMetrics.widthPixels - dp(24), dp(520)), WRAP)
            setDimAmount(0.5f)
        }
        dlg.setCanceledOnTouchOutside(true)
        safeShowDialog(dlg)
    }

    private fun renameAppDialog(ar: AppRow) {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Rename ${ar.name}", "Only affects how this app appears in DataFlow")
            val et = styledInput("App name", ar.name)
            val errTv = tx("", 12f, pal.bad, true)
            errTv.visibility = View.GONE
            sheet.add(et, 14)
            sheet.add(errTv, 6)

            if (ar.isRenamed) {
                val origChip = pillAction("Restore \"${ar.originalName}\"", true, pal.accent) {
                    val cur = P.appOverrides(this)[ar.uid] ?: AppOv()
                    P.updateAppOverride(this, ar.uid, cur.copy(name = null))
                    dlg.dismiss()
                    toast("Name restored.")
                    load()
                }
                sheet.addView(origChip, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) })
            }

            sheet.add(
                sheetButtons("Cancel", { dlg.dismiss() }, "Save name") {
                    val newName = et.text.toString().trim()
                    if (newName.isEmpty()) {
                        errTv.text = "Enter an app name."
                        errTv.visibility = View.VISIBLE
                        return@sheetButtons
                    }
                    val lower = newName.lowercase(Locale.getDefault())
                    val collision = allAppRows.any { other ->
                        other.uid != ar.uid && (
                            other.name.trim().lowercase(Locale.getDefault()) == lower ||
                                other.originalName.trim().lowercase(Locale.getDefault()) == lower
                            )
                    }
                    if (collision) {
                        errTv.text = "\"$newName\" is already used by another app."
                        errTv.visibility = View.VISIBLE
                        return@sheetButtons
                    }
                    val cur = P.appOverrides(this)[ar.uid] ?: AppOv()
                    val storedName = if (newName == ar.originalName) null else newName
                    P.updateAppOverride(this, ar.uid, cur.copy(name = storedName))
                    dlg.dismiss()
                    toast("Saved.")
                    load()
                },
                16
            )
        }
    }

    private fun editAppUsageDialog(ar: AppRow) {
        val b = P.base(this).toDouble()
        val mbUnit = b * b
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Edit ${ar.name}", "Adjust mobile download and upload figures")
            sheet.add(tx("Downloaded (MB)", 12f, pal.sub, true), 14)
            val etRx = styledInput(
                "0.00",
                String.format(Locale.US, "%.2f", ar.rx / mbUnit),
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
            sheet.add(etRx, 6)

            sheet.add(tx("Uploaded (MB)", 12f, pal.sub, true), 12)
            val etTx = styledInput(
                "0.00",
                String.format(Locale.US, "%.2f", ar.tx / mbUnit),
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
            sheet.add(etTx, 6)

            val prevTv = tx("Total: ${fmt(this, ar.total)}", 12.5f, pal.accent, true)
            prevTv.setPadding(dp(12), dp(8), dp(12), dp(8))
            prevTv.background = round(pal.tint, 10)
            sheet.add(prevTv, 12)

            val errTv = tx("", 12f, pal.bad, true)
            errTv.visibility = View.GONE
            sheet.add(errTv, 6)

            val tw = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val r = etRx.text.toString().toDoubleOrNull() ?: 0.0
                    val t = etTx.text.toString().toDoubleOrNull() ?: 0.0
                    prevTv.text = "Total: ${fmt(this@MainActivity, ((r + t).coerceAtLeast(0.0) * mbUnit).toLong())}"
                }
            }
            etRx.addTextChangedListener(tw)
            etTx.addTextChangedListener(tw)

            sheet.add(
                sheetButtons("Cancel", { dlg.dismiss() }, "Save") {
                    val rxMb = etRx.text.toString().toDoubleOrNull()
                    val txMb = etTx.text.toString().toDoubleOrNull()
                    if (rxMb == null || txMb == null || rxMb < 0 || txMb < 0 || rxMb > 10_000_000 || txMb > 10_000_000) {
                        errTv.text = "Enter valid numbers between 0 and 10,000,000 MB."
                        errTv.visibility = View.VISIBLE
                    } else {
                        val cur = P.appOverrides(this)[ar.uid] ?: AppOv()
                        P.updateAppOverride(this, ar.uid, cur.copy(rx = (rxMb * mbUnit).toLong(), tx = (txMb * mbUnit).toLong()))
                        dlg.dismiss()
                        toast("Usage updated.")
                        load()
                    }
                },
                14
            )
        }
    }

    // ---------------------------------------------------------------- ANALYTICS

    private fun analyticsView(): View = screen { col ->
        val header = LinearLayout(this)
        header.orientation = HORIZ
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(tx("Analytics", 22f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(segPills(listOf("Mobile", "Wi-Fi"), if (useWifi) 1 else 0) { idx ->
            useWifi = idx == 1
            load()
        })
        col.add(header)
        col.add(tx(if (useWifi) "Wi-Fi usage statistics" else "Mobile data statistics", 12f, pal.sub), 2)

        val dm = dayMap(useWifi)
        val m = series(useWifi)
        val now = System.currentTimeMillis()
        val lim = P.effectiveLimitBytes(this, usage?.win?.s ?: now)
        val monthly = P.mode(this) == 1
        val n = if (monthly) 6 else 7

        // Card 1: Recent cycles / Last 7 days (Interactive)
        val wc = card()
        val wcHead = LinearLayout(this)
        wcHead.orientation = HORIZ
        wcHead.addView(tx(if (monthly) "Recent cycles" else "Last 7 days", 15f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        wcHead.addView(tx("Tap a bar", 11f, pal.sub))
        wc.add(wcHead)
        val ws = Cycle.list(this, n, now).reversed()
        val bv = BarView(this, pal)
        bv.vals = ws.map { (m[it.s] ?: 0L).toDouble() }
        bv.labels = ws.map {
            if (monthly) Cycle.dateOfWin(it).format(DateTimeFormatter.ofPattern("MMM"))
            else Cycle.dateOfWin(it).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        }
        bv.limit = lim.toDouble()
        bv.contentDescription = "Bar chart of recent usage with the limit marked by a dashed line"
        wc.addView(bv, LinearLayout.LayoutParams(MATCH, dp(170)).apply { topMargin = dp(8) })

        val recentDetail = LinearLayout(this)
        recentDetail.orientation = VERT
        recentDetail.background = round(pal.tint, 14)
        recentDetail.setPadding(dp(12), dp(10), dp(12), dp(10))
        recentDetail.visibility = View.GONE
        bv.onBarClick = { idx ->
            recentDetail.removeAllViews()
            if (idx !in ws.indices) {
                recentDetail.visibility = View.GONE
            } else {
                val w = ws[idx]
                val rec = dm[w.s]
                val valBytes = rec?.total ?: 0L
                val rowLim = rec?.lim ?: lim
                val rowPct = (valBytes * 100 / rowLim.coerceAtLeast(1L)).toInt()
                recentDetail.add(tx(dateLabel(w.s), 13f, pal.text, true))
                recentDetail.add(tx("${dts(w.s)} – ${dts(w.e)}", 11f, pal.sub), 2)
                recentDetail.add(kv("Total", fmt(this, valBytes)), 4)
                if (rec != null) {
                    recentDetail.add(kv("Down / Up", "${fmt(this, rec.rx)} / ${fmt(this, rec.tx)}"))
                }
                recentDetail.add(kv("Limit ($rowPct%)", fmt(this, rowLim), if (valBytes > rowLim) pal.bad else pal.good))
                if (rec != null) {
                    val activeU = if (useWifi) wifiUsage else usage
                    val isLive = activeU?.win?.s == w.s
                    recentDetail.add(btn("Open window record") { dayDialog(rec, isLive, useWifi) }, 6)
                }
                recentDetail.visibility = View.VISIBLE
            }
        }
        wc.add(recentDetail, 8)

        val have = ws.filter { m[it.s] != null }
        if (have.isEmpty()) wc.add(tx("No saved usage yet.", 13f, pal.sub), 8)
        else {
            val tot = have.map { m[it.s] ?: 0L }
            val hi = have.maxByOrNull { m[it.s] ?: 0L }!!
            val lo = have.minByOrNull { m[it.s] ?: 0L }!!
            wc.add(kv("Average", fmt(this, tot.sum() / tot.size)), 8)
            wc.add(kv("Highest", "${fmt(this, m[hi.s] ?: 0L)} (${Cycle.dateOfWin(hi).format(DateTimeFormatter.ofPattern("d MMM"))})"))
            wc.add(kv("Lowest", "${fmt(this, m[lo.s] ?: 0L)} (${Cycle.dateOfWin(lo).format(DateTimeFormatter.ofPattern("d MMM"))})"))
        }
        col.add(wc, 12)

        // Card 2: This month (custom start day + Interactive)
        if (!monthly) {
            val mr = Cycle.monthRange(this, now)
            val mDates = Cycle.monthDays(this, now)
            val perDay = DoubleArray(mDates.size)
            val perDayRx = LongArray(mDates.size)
            val perDayTx = LongArray(mDates.size)
            val perDayHas = BooleanArray(mDates.size)
            var monthTotal = 0L
            var active = 0
            for (d in dm.values) {
                val dd = dateOf(d.s)
                val idx = mDates.indexOf(dd)
                if (idx >= 0) {
                    perDay[idx] += d.total.toDouble()
                    perDayRx[idx] += d.rx
                    perDayTx[idx] += d.tx
                    perDayHas[idx] = true
                    monthTotal += d.total
                }
            }
            for (has in perDayHas) if (has) active++

            val mc = card()
            val mcHead = LinearLayout(this)
            mcHead.orientation = HORIZ
            val mcTitleCol = LinearLayout(this)
            mcTitleCol.orientation = VERT
            mcTitleCol.addView(tx("This month", 15f, pal.text, true))
            mcTitleCol.addView(
                tx("${dateOf(mr.s).format(DateTimeFormatter.ofPattern("d MMM"))} – ${dateOf(mr.e - 1).format(DateTimeFormatter.ofPattern("d MMM"))}", 11f, pal.sub)
            )
            mcHead.addView(mcTitleCol, LinearLayout.LayoutParams(0, WRAP, 1f))
            mcHead.addView(tx("Tap a bar", 11f, pal.sub))
            mc.add(mcHead)

            val mb = BarView(this, pal)
            mb.vals = perDay.toList()
            mb.labels = mDates.map { it.dayOfMonth.toString() }
            mb.limit = lim.toDouble()
            mb.contentDescription = "Bar chart of daily usage this month"
            mc.addView(mb, LinearLayout.LayoutParams(MATCH, dp(150)).apply { topMargin = dp(8) })

            val monthDetail = LinearLayout(this)
            monthDetail.orientation = VERT
            monthDetail.background = round(pal.tint, 14)
            monthDetail.setPadding(dp(12), dp(10), dp(12), dp(10))
            monthDetail.visibility = View.GONE
            mb.onBarClick = { idx ->
                monthDetail.removeAllViews()
                if (idx !in mDates.indices) {
                    monthDetail.visibility = View.GONE
                } else {
                    val dt = mDates[idx]
                    val totB = perDay[idx].toLong()
                    val pctD = (totB * 100 / lim.coerceAtLeast(1L)).toInt()
                    monthDetail.add(tx(dt.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy")), 13f, pal.text, true))
                    monthDetail.add(kv("Total", fmt(this, totB)), 4)
                    if (perDayHas[idx]) {
                        monthDetail.add(kv("Down / Up", "${fmt(this, perDayRx[idx])} / ${fmt(this, perDayTx[idx])}"))
                    }
                    monthDetail.add(kv("Of daily limit", "$pctD%", if (totB > lim) pal.bad else pal.good))
                    monthDetail.visibility = View.VISIBLE
                }
            }
            mc.add(monthDetail, 8)

            mc.add(kv("Month total", fmt(this, monthTotal)), 8)
            mc.add(kv("Daily average", if (active > 0) fmt(this, monthTotal / active) else "-"))
            mc.add(kv("Days with data", active.toString()))
            col.add(mc, 12)
        }

        // Card 3: Forecast
        val fc = card()
        fc.add(tx("Pace outlook", 15f, pal.text, true))
        val u = if (useWifi) wifiUsage else usage
        val est = forecast(u)
        if (useWifi && !Eng.netMode(this)) fc.add(tx("Turn on Usage access to see Wi-Fi pace.", 13f, pal.sub), 6)
        else if (est == null) fc.add(tx("Checks in after 30 minutes of activity in this window.", 13f, pal.sub), 6)
        else {
            val over = est > lim
            fc.add(kv("Projected finish", fmt(this, est), if (over) pal.warn else pal.text), 6)
            fc.add(kv("Projected remaining", if (over) "0 B" else fmt(this, lim - est)))
            fc.add(tx(if (over) "At this pace, you'll pass your limit by ~${fmt(this, est - lim)}." else "At this pace, you'll finish within your limit.", 13f, if (over) pal.warn else pal.good), 6)
            fc.add(tx("Simple pace projection based on today's rate.", 11f, pal.sub), 4)
        }
        col.add(fc, 12)

        // Card 4: Hourly timeline (Interactive)
        val tc = card()
        val tcHead = LinearLayout(this)
        tcHead.orientation = HORIZ
        tcHead.addView(tx("Hourly timeline", 15f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        if (!monthly && Eng.netMode(this) && hourly != null && hourlyWin != null) {
            tcHead.addView(tx("Tap a bar", 11f, pal.sub))
        }
        tc.add(tcHead)
        val hv = hourly
        val hw = hourlyWin
        if (monthly) tc.add(tx("Available when Daily mode is active.", 13f, pal.sub), 6)
        else if (!Eng.netMode(this)) tc.add(tx("Grant Usage access to break usage down hour by hour.", 13f, pal.sub), 6)
        else if (hv == null || hw == null) tc.add(tx("Loading...", 13f, pal.sub), 6)
        else {
            val hb = BarView(this, pal)
            hb.vals = hv
            hb.labels = hv.indices.map { tms(hw.s + it * 3_600_000L).replace(":00", "").replace(" ", "") }
            hb.contentDescription = "Bar chart of hourly usage"
            tc.addView(hb, LinearLayout.LayoutParams(MATCH, dp(150)).apply { topMargin = dp(8) })

            val hourDetail = LinearLayout(this)
            hourDetail.orientation = VERT
            hourDetail.background = round(pal.tint, 14)
            hourDetail.setPadding(dp(12), dp(10), dp(12), dp(10))
            hourDetail.visibility = View.GONE
            val totalWinSum = hv.sum()
            hb.onBarClick = { idx ->
                hourDetail.removeAllViews()
                if (idx !in hv.indices) {
                    hourDetail.visibility = View.GONE
                } else {
                    val sMs = hw.s + idx * 3_600_000L
                    val eMs = minOf(sMs + 3_600_000L, hw.e)
                    val hBytes = hv[idx].toLong()
                    val sharePct = if (totalWinSum > 0) String.format("%.1f", hv[idx] * 100.0 / totalWinSum) else "0.0"
                    hourDetail.add(tx("${tms(sMs)} – ${tms(eMs)}", 13f, pal.text, true))
                    hourDetail.add(kv("Hourly usage", fmt(this, hBytes)), 4)
                    hourDetail.add(kv("Share of window", "$sharePct%"))
                    hourDetail.visibility = View.VISIBLE
                }
            }
            tc.add(hourDetail, 8)
            tc.add(tx("Android logs hourly traffic in buckets; full-window totals remain exact.", 11f, pal.sub), 6)
        }
        col.add(tc, 12)
    }

    // ---------------------------------------------------------------- HISTORY

    private fun quality(d: Day, live: Boolean): Pair<String, Int> {
        val srcTxt = if (d.src == 0) "system statistics" else "counter snapshots"
        if (d.cor == 1) return Pair("Corrected by you", pal.accent)
        if (hasGap(d.fl, d.unc)) return Pair("Gap: some usage not captured ($srcTxt)", pal.warn)
        if ((d.fl and (Eng.F_LATE_START or Eng.F_CUT)) != 0) return Pair("Partial window ($srcTxt)", pal.warn)
        return Pair((if (live) "In progress" else "Complete") + " ($srcTxt)", pal.good)
    }

    private fun historyView(): View = screen { col ->
        titleBar(col, "History", false)
        val u = usage
        val w = u?.win
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000L
        val list = ArrayList<Pair<Day, Boolean>>()
        if (u != null && w != null && u.ok) list.add(Pair(Day(w.s, w.e, u.rx, u.tx, P.effectiveLimitBytes(this, w.s), u.src, u.flags, u.unc, 0), true))
        for (d in days) {
            if ((w == null || d.s != w.s) && d.s >= cutoff) list.add(Pair(d, false))
        }
        col.add(tx("Last 30 days (${list.size} windows) · Tap any record to inspect or edit", 12.5f, pal.sub), 2)
        if (list.isEmpty()) {
            col.add(card().add(tx("No history yet. Finished windows are saved here automatically.", 14f, pal.sub)), 12)
            return@screen
        }
        for ((d, live) in list) {
            val c = card(14)
            c.isClickable = true
            c.background = rippledStroke(pal.card, pal.line, 16, pal.line)
            val pct = DataMath.percentUsed(d.total, d.lim)
            val over = d.total > d.lim
            val barCol = if (over) pal.bad else if (pct >= 75) pal.warn else pal.accent

            val top = LinearLayout(this)
            top.orientation = HORIZ
            top.gravity = Gravity.CENTER_VERTICAL
            val nameCol = LinearLayout(this)
            nameCol.orientation = HORIZ
            nameCol.gravity = Gravity.CENTER_VERTICAL
            nameCol.addView(tx(dateLabel(d.s), 14.5f, pal.text, true))
            if (live) {
                nameCol.addView(appMiniTag("Live"), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(6) })
            } else if (d.cor == 1) {
                nameCol.addView(appMiniTag("Edited", true), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(6) })
            }
            top.addView(nameCol, LinearLayout.LayoutParams(0, WRAP, 1f))
            top.addView(tx(fmt(this, d.total), 14.5f, if (over) pal.bad else pal.text, true))
            c.add(top)

            val bar = ProgBar(this)
            bar.trackColor = pal.line
            bar.fillColor = barCol
            bar.setFraction((d.total.toDouble() / d.lim.coerceAtLeast(1L)).toFloat().coerceIn(0.02f, 1f))
            c.addView(bar, LinearLayout.LayoutParams(MATCH, dp(6)).apply { topMargin = dp(8) })

            val subRow = LinearLayout(this)
            subRow.orientation = HORIZ
            val cycSpan = "${tms(d.s)} – ${tms(d.e)}"
            val leftSub = tx("$cycSpan · $pct% of ${fmt(this, d.lim)}", 11.5f, pal.sub)
            val rightSub = tx("↓ ${fmt(this, d.rx)} · ↑ ${fmt(this, d.tx)}", 11.5f, pal.sub)
            subRow.addView(leftSub, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
            subRow.addView(rightSub)
            c.addView(subRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

            val q = quality(d, live)
            if (hasGap(d.fl, d.unc) || (d.fl and (Eng.F_LATE_START or Eng.F_CUT)) != 0 || d.cor == 1) {
                c.add(tx(q.first, 11.5f, q.second), 4)
            }
            c.setOnClickListener { dayDialog(d, live) }
            col.add(c, 9)
        }
    }

    private fun sheetTile(label: String, value: String, glyph: String, color: Int): View {
        val c = LinearLayout(this)
        c.orientation = VERT
        c.background = round(pal.tint, 16)
        c.setPadding(dp(14), dp(12), dp(14), dp(12))
        val badge = ct(glyph, 16f, color, true)
        badge.background = round(pal.card, 14)
        c.addView(badge, LinearLayout.LayoutParams(dp(28), dp(28)))
        c.add(tx(value, 18f, pal.text, true), 8)
        c.add(tx(label, 12f, pal.sub), 2)
        return c
    }

    private fun chip(text: String, color: Int): TextView {
        val v = tx(text, 12f, color, true)
        v.setPadding(dp(10), dp(5), dp(10), dp(5))
        v.background = round(pal.tint, 12)
        return v
    }

    private fun dayDialog(d: Day, live: Boolean, readOnly: Boolean = false) {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val safeLim = d.lim.coerceAtLeast(1L)
        val frac = (d.total.toDouble() / safeLim).toFloat()
        val pct = DataMath.percentUsed(d.total, safeLim)
        val barCol = if (frac >= 1f) pal.bad else if (frac >= 0.75f) pal.warn else pal.good
        val cyc = d.e - d.s > 36 * 3_600_000L
        val q = quality(d, live)
        val short = if (d.cor == 1) "Corrected"
        else if (hasGap(d.fl, d.unc)) "Gap detected"
        else if ((d.fl and (Eng.F_LATE_START or Eng.F_CUT)) != 0) "Partial window"
        else if (live) "In progress" else "Complete"
        val inProgress = live && short == "In progress"

        val rad = dpf(24f)
        val sheet = LinearLayout(this)
        sheet.orientation = VERT
        val bg = GradientDrawable()
        bg.setColor(pal.card)
        bg.cornerRadii = floatArrayOf(rad, rad, rad, rad, 0f, 0f, 0f, 0f)
        sheet.background = bg
        sheet.setPadding(dp(20), dp(10), dp(20), dp(28))

        val grab = View(this)
        grab.background = round(pal.line, 2)
        sheet.addView(grab, LinearLayout.LayoutParams(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val day = dateOf(d.s)
        val head = LinearLayout(this)
        head.orientation = HORIZ
        head.gravity = Gravity.CENTER_VERTICAL
        val hc = LinearLayout(this)
        hc.orientation = VERT
        hc.addView(tx(day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()), 22f, pal.text, true))
        hc.addView(tx(day.format(DateTimeFormatter.ofPattern("d MMMM yyyy")), 14f, pal.sub))
        head.addView(hc, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(iconBtn(8, "Close") { dlg.dismiss() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        sheet.add(head, 4)

        val chips = LinearLayout(this)
        chips.orientation = HORIZ
        val statusChip = chip((if (inProgress) "● " else if (short == "Complete") "✓ " else "! ") + short,
            if (inProgress) pal.accent else q.second)
        chips.addView(statusChip)
        chips.addView(chip(if (cyc) "Billing cycle" else "Daily window", pal.sub),
            LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
        sheet.add(chips, 12)

        val total = LinearLayout(this)
        total.orientation = VERT
        total.background = round(pal.tint, 20)
        total.setPadding(dp(18), dp(16), dp(18), dp(16))
        total.add(tx("Total used", 13f, pal.sub))
        total.add(tx(fmt(this, d.total), 34f, pal.text, true), 2)
        total.add(tx("of ${fmt(this, d.lim)} ${if (cyc) "cycle" else "daily"} limit", 14f, pal.sub), 2)
        val bar = ProgBar(this)
        bar.fillColor = barCol
        bar.trackColor = pal.line
        bar.contentDescription = "$pct percent of the limit used"
        bar.setFraction(minOf(frac, 1f))
        total.addView(bar, LinearLayout.LayoutParams(MATCH, dp(10)).apply { topMargin = dp(14) })
        val pr = LinearLayout(this)
        pr.orientation = HORIZ
        pr.addView(tx("$pct% used", 13f, barCol, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        pr.addView(
            if (d.total > d.lim) tx("${fmt(this, d.total - d.lim)} over limit", 13f, pal.bad, true)
            else tx("${fmt(this, d.lim - d.total)} left", 13f, pal.text, true)
        )
        total.add(pr, 8)
        sheet.add(total, 14)

        val tiles = LinearLayout(this)
        tiles.orientation = HORIZ
        tiles.addView(sheetTile("Downloaded", fmt(this, d.rx), "↓", pal.accent),
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
        tiles.addView(sheetTile("Uploaded", fmt(this, d.tx), "↑", pal.good),
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
        sheet.add(tiles, 12)

        sheet.add(kv("Started", dts(d.s)), 12)
        sheet.add(kv("Ended", dts(d.e)))
        sheet.add(kv("Source", if (d.src == 0) "System statistics" else "Counter snapshots"))
        if (live) sheet.add(kv("Updated", tms((if (readOnly) wifiUsage?.at else usage?.at) ?: System.currentTimeMillis())))
        if (readOnly) sheet.add(tx("Wi-Fi view (read-only).", 12f, pal.sub), 4)
        for (n in notes(d.fl, d.unc)) sheet.add(tx(n, 12f, pal.warn), 6)

        val noActions = live || readOnly
        if (!noActions) {
            val br = LinearLayout(this)
            br.orientation = HORIZ
            br.addView(btn("Correct usage") { dlg.dismiss(); editDay(d) },
                LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
            val delBtn = btn("Delete") { dlg.dismiss(); confirmDelete(d) }
            delBtn.setTextColor(pal.bad)
            br.addView(delBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
            sheet.add(br, 16)
        }
        sheet.add(btn("Close", true) { dlg.dismiss() }, if (noActions) 16 else 8)

        val sv = ScrollView(this)
        sv.addView(sheet, ViewGroup.LayoutParams(MATCH, WRAP))
        dlg.setContentView(sv)
        val w = dlg.window
        if (w != null) {
            w.setBackgroundDrawable(ColorDrawable(0))
            w.setGravity(Gravity.BOTTOM)
            w.setLayout(minOf(resources.displayMetrics.widthPixels, dp(560)), WRAP)
            w.setWindowAnimations(R.style.DfSheetAnim)
            w.setDimAmount(0.5f)
        }
        dlg.setCanceledOnTouchOutside(true)
        safeShowDialog(dlg)
    }

    private fun editDay(d: Day) {
        val b = P.base(this).toDouble()
        val mbBytes = b * b
        val gbBytes = mbBytes * b
        var unit = if (d.total >= gbBytes.toLong()) "GB" else "MB"
        fun formatNum(bytes: Long, u: String): String {
            val v = bytes / if (u == "GB") gbBytes else mbBytes
            return String.format(Locale.US, if (u == "GB") "%.2f" else "%.1f", v)
        }

        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Correct saved usage", "${dateLabel(d.s)} · Limit ${fmt(this, d.lim)}")

            val row = LinearLayout(this)
            row.orientation = HORIZ
            row.gravity = Gravity.CENTER_VERTICAL
            val et = styledInput(
                "Amount",
                formatNum(d.total, unit),
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )
            row.addView(et, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })

            val unitHolder = FrameLayout(this)
            lateinit var previewTv: TextView
            fun parsedBytes(): Long? {
                val v = et.text.toString().toDoubleOrNull() ?: return null
                if (v < 0 || v > 10_000_000) return null
                return (v * if (unit == "GB") gbBytes else mbBytes).toLong()
            }
            fun syncPreview() {
                val nb = parsedBytes()
                if (nb == null) {
                    previewTv.text = "Enter a valid number"
                    previewTv.setTextColor(pal.sub)
                } else {
                    val p = DataMath.percentUsed(nb, d.lim)
                    previewTv.text = "New total: ${fmt(this, nb)} ($p% of limit)"
                    previewTv.setTextColor(if (nb > d.lim) pal.bad else pal.accent)
                }
            }
            fun rebuildUnit() {
                unitHolder.removeAllViews()
                unitHolder.addView(segPills(listOf("MB", "GB"), if (unit == "MB") 0 else 1) { idx ->
                    val oldBytes = parsedBytes() ?: d.total
                    unit = if (idx == 0) "MB" else "GB"
                    et.setText(formatNum(oldBytes, unit))
                    et.setSelection(et.text.length)
                    rebuildUnit()
                    syncPreview()
                })
            }
            row.addView(unitHolder)
            sheet.add(row, 14)

            // Quick nudge pills for fast 1-tap adjustments
            val nudgeScroll = HorizontalScrollView(this)
            nudgeScroll.isHorizontalScrollBarEnabled = false
            val nudgeRow = LinearLayout(this)
            nudgeRow.orientation = HORIZ
            val nudges = listOf("-100 MB" to -100.0, "+100 MB" to 100.0, "+500 MB" to 500.0, "+1 GB" to b)
            for ((lbl, deltaMb) in nudges) {
                val ch = pillAction(lbl, false, pal.text) {
                    val curB = parsedBytes() ?: d.total
                    val nextB = (curB + (deltaMb * mbBytes).toLong()).coerceAtLeast(0L)
                    et.setText(formatNum(nextB, unit))
                    et.setSelection(et.text.length)
                    syncPreview()
                }
                nudgeRow.addView(ch, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
            }
            nudgeScroll.addView(nudgeRow)
            sheet.add(nudgeScroll, 10)

            previewTv = tx("", 12.5f, pal.accent, true)
            previewTv.setPadding(dp(12), dp(9), dp(12), dp(9))
            previewTv.background = round(pal.tint, 10)
            sheet.add(previewTv, 10)

            rebuildUnit()
            syncPreview()

            val errTv = tx("", 12f, pal.bad, true)
            errTv.visibility = View.GONE
            sheet.add(errTv, 6)

            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { syncPreview() }
            })

            sheet.add(
                sheetButtons("Cancel", { dlg.dismiss() }, "Save") {
                    val newTotal = parsedBytes()
                    if (newTotal == null) {
                        errTv.text = "Enter a number between 0 and 10,000,000."
                        errTv.visibility = View.VISIBLE
                        return@sheetButtons
                    }
                    dlg.dismiss()
                    val rx = if (d.total > 0) (newTotal * (d.rx.toDouble() / d.total)).toLong() else newTotal
                    Thread {
                        try {
                            Db.get(this).force(d.copy(rx = rx, tx = newTotal - rx, cor = 1))
                            DataFlowWidgetHub.refreshAllWidgets(this)
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    toast("Saved.")
                                    load()
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }.start()
                },
                14
            )
        }
    }

    private fun confirmDelete(d: Day) {
        confirmSheet(
            "Remove this record?",
            "${dateLabel(d.s)} will be removed from History.",
            "Remove",
            destructive = true
        ) {
            Thread {
                try {
                    Db.get(this).delete(d.s)
                    DataFlowWidgetHub.refreshAllWidgets(this)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            toast("Record removed.")
                            load()
                        }
                    }
                } catch (_: Throwable) {
                }
            }.start()
        }
    }

    // ---------------------------------------------------------------- SETTINGS

    private fun row(title: String, value: String?, onClick: (() -> Unit)?): View {
        val r = LinearLayout(this)
        r.orientation = HORIZ
        r.gravity = Gravity.CENTER_VERTICAL
        r.minimumHeight = dp(52)
        r.setPadding(dp(16), dp(8), dp(16), dp(8))
        r.addView(tx(title, 15f, pal.text), LinearLayout.LayoutParams(0, WRAP, 1f))
        if (value != null) r.addView(tx(value, 14f, pal.sub))
        if (onClick != null) {
            r.isClickable = true
            r.background = rippled(0, 0, pal.line)
            r.setOnClickListener { onClick() }
        }
        return r
    }

    private fun linkRow(title: String, value: String, icon: Int, url: String): View {
        val r = row(title, value) { openUrl(url) } as LinearLayout
        r.addView(IconView(this, icon, pal.accent), 0, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(12) })
        r.contentDescription = "$title profile $value, opens in your browser"
        return r
    }

    private fun switchRow(title: String, sub: String?, on: Boolean, cb: (Boolean) -> Unit): View {
        val r = LinearLayout(this)
        r.orientation = HORIZ
        r.gravity = Gravity.CENTER_VERTICAL
        r.minimumHeight = dp(56)
        r.setPadding(dp(16), dp(6), dp(16), dp(6))
        val t = LinearLayout(this)
        t.orientation = VERT
        t.addView(tx(title, 15f, pal.text))
        if (sub != null) t.addView(tx(sub, 12f, pal.sub))
        r.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
        val sw = Switch(this)
        sw.isChecked = on
        sw.contentDescription = title
        sw.setOnCheckedChangeListener { _, b -> cb(b) }
        r.addView(sw)
        return r
    }

    private fun group(col: LinearLayout, title: String, vararg rows: View) {
        val h = tx(title.uppercase(), 12f, pal.sub, true)
        h.setPadding(dp(4), 0, 0, 0)
        col.add(h, 20)
        val c = LinearLayout(this)
        c.orientation = VERT
        c.background = roundStroke(pal.card, pal.line, 20, 1f)
        for ((i, r) in rows.withIndex()) {
            if (i > 0) {
                val line = View(this)
                line.setBackgroundColor(pal.line)
                c.addView(line, LinearLayout.LayoutParams(MATCH, 1).apply { leftMargin = dp(16) })
            }
            c.addView(r)
        }
        col.add(c, 6)
    }

    private fun choose(title: String, items: Array<String>, sel: Int, cb: (Int) -> Unit) {
        choiceSheet(title, null, items.map { it to null }, sel, cb)
    }

    private fun pillAction(text: String, tinted: Boolean = true, color: Int = pal.accent, onClick: () -> Unit): TextView {
        val b = tx(text, 12.5f, if (tinted) color else pal.text, true)
        b.gravity = Gravity.CENTER
        b.setPadding(dp(12), dp(7), dp(12), dp(7))
        b.background = if (tinted) round(pal.tint, 11) else roundStroke(pal.bg, pal.line, 11, 1f)
        b.isClickable = true
        b.setOnClickListener { onClick() }
        return b
    }

    private fun controlRow(title: String, sub: String? = null, trailing: View): View {
        val r = LinearLayout(this)
        r.orientation = HORIZ
        r.gravity = Gravity.CENTER_VERTICAL
        r.minimumHeight = dp(52)
        r.setPadding(dp(16), dp(8), dp(16), dp(8))
        val col = LinearLayout(this)
        col.orientation = VERT
        col.addView(tx(title, 14.5f, pal.text))
        if (sub != null) col.addView(tx(sub, 11.5f, pal.sub), 1)
        r.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(10) })
        r.addView(trailing)
        return r
    }

    private fun cardSection(col: LinearLayout, title: String, vararg rows: View) {
        val c = LinearLayout(this)
        c.orientation = VERT
        c.background = roundStroke(pal.card, pal.line, 18, 1f)
        val hdr = tx(title, 14.5f, pal.text, true)
        hdr.setPadding(dp(16), dp(14), dp(16), dp(4))
        c.addView(hdr)
        for ((i, r) in rows.withIndex()) {
            if (i > 0) {
                val line = View(this)
                line.setBackgroundColor(pal.line)
                c.addView(line, LinearLayout.LayoutParams(MATCH, 1).apply { leftMargin = dp(16); rightMargin = dp(16) })
            }
            c.addView(r)
        }
        col.add(c, 12)
    }

    private fun pinWidget(cls: Class<*>, label: String) {
        if (Build.VERSION.SDK_INT >= 26) {
            val mgr = AppWidgetManager.getInstance(this)
            if (mgr.isRequestPinAppWidgetSupported) {
                val ok = mgr.requestPinAppWidget(ComponentName(this, cls), null, null)
                if (ok) {
                    toast("Confirm adding $label on your home screen.")
                    return
                }
            }
        }
        toast("Long-press your home screen → Widgets → DataFlow to add $label.")
    }

    private fun settingsView(): View = screen { col ->
        val sp = P.sp(this)
        col.add(tx("Settings", 22f, pal.text, true))
        val availUpd = cachedAvailableUpdate
        val updateReadyUnmuted = availUpd != null &&
            availUpd.versionCode > AppUpdater.currentVersionCode(this) &&
            !AppUpdater.shouldSuppressAutoPrompt(this, availUpd.versionCode)
        if (updateReadyUnmuted && availUpd != null) {
            val updBanner = card(14)
            updBanner.background = roundStroke(pal.tint, pal.accent, 16, 1f)
            val ur = LinearLayout(this)
            ur.orientation = HORIZ
            ur.gravity = Gravity.CENTER_VERTICAL
            val ut = LinearLayout(this)
            ut.orientation = VERT
            ut.addView(tx("Update available · v${availUpd.versionName}", 14.5f, pal.accent, true))
            val bDate = if (availUpd.buildDate.isNotBlank()) " · ${availUpd.buildDate}" else ""
            ut.addView(tx("${availUpd.trackLabel}$bDate", 12f, pal.sub), 2)
            ur.addView(ut, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
            ur.addView(pillAction("Update", true, pal.accent) { showUpdateSheet(availUpd, autoTriggered = false) })
            updBanner.add(ur)
            col.add(updBanner, 10)
        }
        val mode = P.mode(this)

        val gen = ArrayList<View>()
        gen.add(controlRow("Data limit", null, pillAction(P.limitLabel(this)) { limitDialog() }))
        gen.add(controlRow("Counting mode", null, segPills(listOf("Daily", "Monthly"), mode) { i ->
            if (i != mode) confirmSchedule { sp.edit().putInt("mode", i).apply() }
        }))
        if (mode == 0) {
            val hoursWrap = LinearLayout(this)
            hoursWrap.orientation = HORIZ
            hoursWrap.gravity = Gravity.CENTER_VERTICAL
            hoursWrap.addView(pillAction(tm(P.startMin(this)), false, pal.text) {
                pickTime(P.startMin(this)) { v -> confirmSchedule { sp.edit().putInt("sm", v).apply() } }
            })
            hoursWrap.addView(tx(" – ", 13f, pal.sub))
            hoursWrap.addView(pillAction(tm(P.endMin(this)), false, pal.text) {
                pickTime(P.endMin(this)) { v -> confirmSchedule { sp.edit().putInt("em", v).apply() } }
            })
            gen.add(controlRow("Window hours", "${DataMath.formatDurationMin(DataMath.spanMin(P.startMin(this), P.endMin(this)))} active", hoursWrap))
        } else {
            gen.add(controlRow("Cycle resets on", null, pillAction("Day ${P.cycleDay(this)}", false, pal.text) {
                dayGridSheet("Cycle reset day", "Pick the day each month when your plan renews", P.cycleDay(this)) { day ->
                    confirmSchedule { sp.edit().putInt("cday", day).apply() }
                }
            }))
            gen.add(controlRow("Cycle resets at", null, pillAction(tm(P.startMin(this)), false, pal.text) {
                pickTime(P.startMin(this)) { v -> confirmSchedule { sp.edit().putInt("sm", v).apply() } }
            }))
        }
        gen.add(controlRow("Month starts on day", null,
            pillAction("Day ${P.monthStartDay(this)}", false, pal.text) {
                dayGridSheet("Month starts on day", "Used for \"This month\" totals on Home and Analytics", P.monthStartDay(this)) { day ->
                    sp.edit().putInt("mday", day).apply()
                    DataFlowWidgetHub.refreshAllWidgets(this)
                    toast("Monthly summary starts on day $day.")
                    load()
                }
            }
        ))
        gen.add(switchRow(
            "Weekend custom limit",
            if (P.weekendLimitOn(this)) "Use ${P.weekendLimitLabel(this)} on Sat & Sun" else "Use separate limit on Sat & Sun",
            P.weekendLimitOn(this)
        ) { on ->
            sp.edit().putBoolean("wknd_on", on).apply()
            DataFlowWidgetHub.refreshAllWidgets(this)
            load()
        })
        if (P.weekendLimitOn(this)) {
            gen.add(controlRow("Weekend limit", null, pillAction(P.weekendLimitLabel(this)) { weekendLimitDialog() }))
        }
        gen.add(switchRow("Carry over unused data", "Roll over unused quota from previous window", P.rolloverOn(this)) { on ->
            sp.edit().putBoolean("rollover", on).apply()
            DataFlowWidgetHub.refreshAllWidgets(this)
            load()
        })
        if (mode == 0) {
            gen.add(switchRow("Second daily window", "Track daytime + free-night windows", P.secondWinOn(this)) { on ->
                confirmSchedule { sp.edit().putBoolean("w2_on", on).apply() }
            })
            if (P.secondWinOn(this)) {
                val w2Wrap = LinearLayout(this)
                w2Wrap.orientation = HORIZ
                w2Wrap.gravity = Gravity.CENTER_VERTICAL
                w2Wrap.addView(pillAction(tm(P.startMin2(this)), false, pal.text) {
                    pickTime(P.startMin2(this)) { v -> confirmSchedule { sp.edit().putInt("w2_sm", v).apply() } }
                })
                w2Wrap.addView(tx(" – ", 13f, pal.sub))
                w2Wrap.addView(pillAction(tm(P.endMin2(this)), false, pal.text) {
                    pickTime(P.endMin2(this)) { v -> confirmSchedule { sp.edit().putInt("w2_em", v).apply() } }
                })
                gen.add(controlRow("2nd window hours", null, w2Wrap))
            }
        }
        cardSection(col, "General & Schedule", *gen.toTypedArray())

        val ovMap = P.appOverrides(this)
        val hiddenCount = ovMap.values.count { it.hidden }
        val customCount = ovMap.size
        cardSection(
            col,
            "App management",
            controlRow(
                "Hidden apps",
                if (hiddenCount == 0) "Tap any app to hide it from the list" else "$hiddenCount hidden",
                pillAction(if (hiddenCount == 0) "0 hidden · Manage" else "$hiddenCount hidden · Manage") {
                    manageHiddenAppsDialog()
                }
            ),
            controlRow(
                "Reset app customizations",
                if (customCount == 0) "No renamed or edited apps" else "$customCount modified",
                pillAction("Reset all", false, if (customCount == 0) pal.sub else pal.text) {
                    if (customCount == 0) {
                        toast("No app customizations to reset.")
                    } else {
                        confirmSheet(
                            "Reset all app edits?",
                            "This unhides all apps and clears every custom name and edited usage amount.",
                            "Reset all",
                            destructive = true
                        ) {
                            P.sp(this).edit().remove("app_ov").apply()
                            toast("All app edits cleared.")
                            load()
                        }
                    }
                }
            )
        )

        val curTheme = sp.getInt("theme", 1)
        cardSection(
            col,
            "Appearance & Units",
            controlRow("Theme", null, segPills(listOf("System", "Light", "Dark"), curTheme) { idx ->
                sp.edit().putInt("theme", idx).apply()
                DataFlowWidgetHub.refreshAllWidgets(this)
                recreate()
            }),
            controlRow("Data units", if (P.base(this) == 1024) "1 GB = 1024 MB" else "1 GB = 1000 MB",
                segPills(listOf("1024", "1000"), if (P.base(this) == 1024) 0 else 1) { idx ->
                    sp.edit().putInt("base", if (idx == 0) 1024 else 1000).apply()
                    DataFlowWidgetHub.refreshAllWidgets(this)
                    load()
                }
            )
        )

        // Home-screen Widgets management card
        val wCard = card(15)
        wCard.add(tx("Home Screen Widgets", 14.5f, pal.text, true))
        val wGrid = LinearLayout(this)
        wGrid.orientation = HORIZ
        wGrid.addView(btn("Dashboard (4×2)") { pinWidget(DashboardWidgetProvider::class.java, "Dashboard Widget") },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(4) })
        wGrid.addView(btn("Compact (2×1)") { pinWidget(CompactWidgetProvider::class.java, "Compact Widget") },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(4) })
        wCard.add(wGrid, 10)
        val wGrid2 = LinearLayout(this)
        wGrid2.orientation = HORIZ
        wGrid2.addView(btn("7-Day Stats (4×2)") { pinWidget(DailyStatsWidgetProvider::class.java, "Daily Usage Stats Widget") },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(4) })
        wGrid2.addView(btn("Refresh widgets") {
            Thread {
                DataFlowWidgetHub.refreshAllWidgets(this)
                runOnUiThread { toast("Home screen widgets updated.") }
            }.start()
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(4) })
        wCard.add(wGrid2, 8)
        col.add(wCard, 12)

        val nt = ArrayList<View>()
        val simSlot = P.simSlot(this)
        nt.add(controlRow("SIM tracking", operatorName(), segPills(listOf("All", "SIM 1", "SIM 2"), simSlot) { idx ->
            if (idx > 0 && !Eng.hasPhonePermission(this)) {
                requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 23)
            } else {
                sp.edit().putInt("sim_slot", idx).apply()
                P.clearUsageSnapshot(this)
                allAppRows = emptyList()
                cachedHourlyAt = 0L
                DataFlowWidgetHub.refreshAllWidgets(this)
                load()
            }
        }))
        val precise = Eng.netMode(this)
        val uaOk = Eng.hasUsageAccess(this)
        nt.add(controlRow(
            "Usage access",
            if (precise) "Precise system statistics active" else "Counter snapshots (approx.)",
            pillAction(if (uaOk) "Allowed ✓" else "Enable", !uaOk, if (uaOk) pal.good else pal.accent) { openUsage() }
        ))
        val nmOk = (getSystemService(NotificationManager::class.java)).areNotificationsEnabled()
        val alertSub = if (P.notif(this) && !nmOk) "Blocked in Android settings" else "Notify when usage passes a threshold"
        nt.add(switchRow("Live status notification", "Ongoing notification with data used & green-to-red % bar", P.ongoingNotif(this)) { setOngoingNotif(it) })

        // Auto-enable Live Notification sub-row (OFF by default, target defaults to 100%, tappable to customize)
        val autoOn = P.autoOngoingOn(this)
        val autoPct = P.autoOngoingPct(this)
        val autoRow = LinearLayout(this)
        autoRow.orientation = HORIZ
        autoRow.gravity = Gravity.CENTER_VERTICAL
        autoRow.setPadding(dp(16), dp(10), dp(16), dp(10))
        val autoTextCol = LinearLayout(this)
        autoTextCol.orientation = VERT
        autoTextCol.addView(tx("Auto-enable at custom %", 14f, pal.text, true))
        autoTextCol.addView(tx("Turns live notification ON at ${autoPct}% · Resets next cycle", 12f, pal.sub),
            LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) })
        autoRow.addView(autoTextCol, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(10) })
        val pctPill = tx("${autoPct}%", 12.5f, pal.accent, true)
        pctPill.setPadding(dp(10), dp(6), dp(10), dp(6))
        pctPill.background = roundStroke(pal.tint, pal.accent, 10, 1f)
        pctPill.isClickable = true
        pctPill.setOnClickListener { autoOngoingPctDialog() }
        autoRow.addView(pctPill, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
        val autoSw = Switch(this)
        autoSw.isChecked = autoOn
        autoSw.contentDescription = "Auto-enable at custom %"
        autoSw.setOnCheckedChangeListener { _, b -> setAutoOngoing(b) }
        autoRow.addView(autoSw)
        nt.add(autoRow)

        // Smart Auto High Data Usage Detection (Mobile data only, OFF by default)
        val smartOn = P.smartDetectOn(this)
        val sensIdx = P.smartDetectSensitivity(this)
        val sensLabel = when (sensIdx) { 0 -> "Conservative"; 2 -> "Strict"; else -> "Balanced" }
        val learnedCount = SmartUsageStore.learnedCount(this)
        val smartSub = if (!smartOn) {
            "Off · Detect sudden high mobile data spikes (Wi-Fi excluded)"
        } else if (!Eng.netMode(this)) {
            "Requires Usage access for per-app detection"
        } else {
            "Mobile data only · $sensLabel ($learnedCount apps learned)"
        }
        nt.add(switchRow("Smart high usage detection", smartSub, smartOn) { setSmartDetect(it) })
        if (smartOn) {
            val sdBox = LinearLayout(this)
            sdBox.orientation = VERT
            sdBox.setPadding(dp(16), dp(2), dp(16), dp(12))
            val sdScroll = HorizontalScrollView(this)
            sdScroll.isHorizontalScrollBarEnabled = false
            val sdRow = LinearLayout(this)
            sdRow.orientation = HORIZ
            for ((idx, lbl) in listOf("Conservative", "Balanced", "Strict").withIndex()) {
                val active = idx == sensIdx
                val chip = tx(lbl, 12f, if (active) pal.accent else pal.sub, active)
                chip.setPadding(dp(11), dp(6), dp(11), dp(6))
                chip.background = if (active) round(pal.tint, 10) else roundStroke(pal.bg, pal.line, 10, 1f)
                chip.isClickable = true
                chip.setOnClickListener {
                    P.sp(this).edit().putInt("smart_detect_sens", idx).apply()
                    SmartMonitorController.sync(this)
                    show(4)
                }
                sdRow.addView(chip, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
            }
            val resetLearnedChip = tx("Reset learned", 12f, pal.bad, true)
            resetLearnedChip.setPadding(dp(11), dp(6), dp(11), dp(6))
            resetLearnedChip.background = roundStroke(pal.bg, pal.line, 10, 1f)
            resetLearnedChip.isClickable = true
            resetLearnedChip.setOnClickListener {
                confirmSheet(
                    "Reset learned app baselines?",
                    "Clears all locally learned normal rates and OK feedback so Smart Detection relearns from scratch.",
                    "Reset baselines",
                    destructive = true
                ) {
                    SmartUsageStore.clearAll(this)
                    SmartMonitorController.refreshBaselinesFromDisk()
                    toast("Learned app baselines cleared.")
                    show(4)
                }
            }
            sdRow.addView(resetLearnedChip, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
            val previewSmartChip = tx("Test alert", 12f, pal.text, true)
            previewSmartChip.setPadding(dp(11), dp(6), dp(11), dp(6))
            previewSmartChip.background = roundStroke(pal.bg, pal.line, 10, 1f)
            previewSmartChip.isClickable = true
            previewSmartChip.setOnClickListener { testSmartAlert() }
            sdRow.addView(previewSmartChip)
            sdScroll.addView(sdRow)
            sdBox.addView(sdScroll)
            nt.add(sdBox)
        }

        nt.add(switchRow("Data usage alerts", alertSub, P.notif(this)) { setNotif(it) })

        val thrBox = LinearLayout(this)
        thrBox.orientation = VERT
        thrBox.setPadding(dp(16), dp(4), dp(16), dp(12))
        val thrScroll = HorizontalScrollView(this)
        thrScroll.isHorizontalScrollBarEnabled = false
        val thrRow = LinearLayout(this)
        thrRow.orientation = HORIZ
        for (t in P.thresholds(this)) {
            val chip = tx("${t.pct}% ${if (t.on) "✓" else "Off"}", 12f, if (t.on) pal.accent else pal.sub, t.on)
            chip.setPadding(dp(11), dp(6), dp(11), dp(6))
            chip.background = if (t.on) round(pal.tint, 10) else roundStroke(pal.bg, pal.line, 10, 1f)
            chip.isClickable = true
            chip.setOnClickListener {
                P.saveThresholds(this, P.thresholds(this).map { if (it.pct == t.pct) Thr(it.pct, !it.on) else it })
                bgTick()
                show(4)
            }
            chip.setOnLongClickListener {
                P.saveThresholds(this, P.thresholds(this).filter { it.pct != t.pct })
                bgTick()
                toast("Removed ${t.pct}% threshold.")
                show(4)
                true
            }
            thrRow.addView(chip, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
        }
        val addChip = tx("+ Add", 12f, pal.accent, true)
        addChip.setPadding(dp(11), dp(6), dp(11), dp(6))
        addChip.background = roundStroke(pal.card, pal.accent, 10, 1f)
        addChip.isClickable = true
        addChip.setOnClickListener { addThreshold() }
        thrRow.addView(addChip, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
        val testChip = tx("Test alert", 12f, pal.text, true)
        testChip.setPadding(dp(11), dp(6), dp(11), dp(6))
        testChip.background = roundStroke(pal.bg, pal.line, 10, 1f)
        testChip.isClickable = true
        testChip.setOnClickListener { testAlert() }
        thrRow.addView(testChip)
        thrScroll.addView(thrRow)
        thrBox.addView(thrScroll)
        thrBox.addView(tx("Tap a threshold to toggle · Long-press to remove", 11f, pal.sub), LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
        nt.add(thrBox)
        nt.add(row("Battery optimization", "Unrestricted recommended") {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (_: Exception) { toast("Open Settings, Battery, App battery saver.") }
        })
        cardSection(col, "SIM, Monitoring & Alerts", *nt.toTypedArray())

        // Data & Backups 2-column grid matching Preview
        val dataCard = card(15)
        dataCard.add(tx("Data & Backups", 14.5f, pal.text, true))
        fun gridRow(leftLabel: String, leftWarn: Boolean = false, leftClick: () -> Unit, rightLabel: String, rightWarn: Boolean = false, rightClick: () -> Unit): LinearLayout {
            val gr = LinearLayout(this)
            gr.orientation = HORIZ
            fun actionCell(lbl: String, warn: Boolean, fn: () -> Unit): TextView {
                val b = tx(lbl, 13f, if (warn) pal.bad else pal.text, true)
                b.gravity = Gravity.CENTER
                b.minHeight = dp(44)
                b.isClickable = true
                b.background = rippledStroke(if (warn) 0x1AD02F2F else pal.bg, if (warn) 0x33D02F2F else pal.line, 12, pal.line)
                b.setOnClickListener { fn() }
                return b
            }
            gr.addView(actionCell(leftLabel, leftWarn, leftClick), LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(4) })
            gr.addView(actionCell(rightLabel, rightWarn, rightClick), LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(4) })
            return gr
        }
        dataCard.add(gridRow("Compare sources", false, { compareSources() }, "Export CSV", false, {
            pendingExportKind = "csv"; pendingText = csv(); createDoc(11, "text/csv", "dataflow-history.csv")
        }), 10)
        dataCard.add(gridRow("Backup JSON", false, {
            pendingExportKind = "json"; pendingText = backupJson(); createDoc(12, "application/json", "dataflow-backup.json")
        }, "Restore JSON", false, {
            confirmSheet(
                "Restore backup?",
                "Your current history and settings will be replaced with the backup file you select.",
                "Choose file"
            ) {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                i.addCategory(Intent.CATEGORY_OPENABLE)
                i.type = "*/*"
                startActivityForResult(i, 13)
            }
        }), 8)
        dataCard.add(gridRow("Clear history", true, {
            confirmSheet(
                "Clear all history?",
                "All saved window records will be deleted permanently. Today's live window keeps counting.",
                "Clear history",
                destructive = true
            ) {
                Db.get(this).clear()
                DataFlowWidgetHub.refreshAllWidgets(this)
                load()
            }
        }, "Notification settings", false, {
            try { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
            catch (_: Exception) { toast("Open Settings, Apps, DataFlow, Notifications.") }
        }), 8)
        dataCard.add(btn("Show setup wizard") {
            initOnboardingState(fromPrefs = true)
            showOnboarding()
        }, 10)
        col.add(dataCard, 12)

        val reminderSummary = AppUpdater.activeReminderSummary(this, availUpd?.versionCode ?: 0L)
        val updBadge = if (updateReadyUnmuted && availUpd != null) {
            "v${availUpd.versionName} ready"
        } else {
            "Check"
        }
        val updSub = when {
            reminderSummary != null -> reminderSummary
            availUpd != null && availUpd.versionCode > AppUpdater.currentVersionCode(this) ->
                "New release v${availUpd.versionName} ready to install"
            else -> "Download latest compatible APK in-app"
        }
        cardSection(
            col,
            "About",
            row("Version", ver(), null),
            row("Version date", AppUpdater.buildDateLabel(this), null),
            controlRow(
                "Check for updates",
                updSub,
                pillAction(updBadge, true, pal.accent) { checkUpdatesManually() }
            ),
            linkRow("GitHub", "omsn1528", 9, "https://github.com/omsn1528"),
            row("Privacy", "Local usage · GitHub updates") { privacySheet() }
        )
    }

    private fun maybeAutoCheckUpdate() {
        if (onboarding || isFinishing || isDestroyed || updateSheetOpen) return
        val cached = cachedAvailableUpdate
        if (cached != null && cached.versionCode > AppUpdater.currentVersionCode(this)) {
            if (!AppUpdater.shouldSuppressAutoPrompt(this, cached.versionCode)) {
                showUpdateSheet(cached, autoTriggered = true)
            }
            return
        }
        val now = System.currentTimeMillis()
        if (lastAutoUpdateAttemptMs != 0L && now - lastAutoUpdateAttemptMs < 15 * 60_000L) return
        if (!AppUpdater.isOnline(this)) return
        bgExec.execute {
            try {
                val res = AppUpdater.checkForUpdate(this)
                when (res) {
                    is UpdateCheckState.Available -> {
                        lastAutoUpdateAttemptMs = System.currentTimeMillis()
                        cachedAvailableUpdate = res.manifest
                        if (!AppUpdater.shouldSuppressAutoPrompt(this, res.manifest.versionCode)) {
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && !onboarding && !updateSheetOpen) {
                                    if (tab == 4) show(4)
                                    showUpdateSheet(res.manifest, autoTriggered = true)
                                }
                            }
                        }
                    }
                    is UpdateCheckState.UpToDate -> {
                        lastAutoUpdateAttemptMs = System.currentTimeMillis()
                        cachedAvailableUpdate = null
                    }
                    is UpdateCheckState.Error -> {
                        // Allow retry on next resume
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun checkUpdatesManually() {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Check for updates", "Current: v${AppUpdater.currentVersionName(this)} · ${AppUpdater.buildDateLabel(this)}")
            val statusTv = tx("Checking GitHub releases…", 13.5f, pal.sub)
            sheet.add(statusTv, 12)
            val closeBtn = btn("Close") { dlg.dismiss() }
            sheet.add(closeBtn, 16)
            Thread {
                try {
                    val res = AppUpdater.checkForUpdate(this)
                    runOnUiThread {
                        if (!dlg.isShowing || isFinishing || isDestroyed) return@runOnUiThread
                        when (res) {
                            is UpdateCheckState.Available -> {
                                cachedAvailableUpdate = res.manifest
                                dlg.dismiss()
                                showUpdateSheet(res.manifest, autoTriggered = false)
                            }
                            is UpdateCheckState.UpToDate -> {
                                cachedAvailableUpdate = null
                                statusTv.text = "You're already on the latest version (v${res.currentVersionName})."
                                statusTv.setTextColor(pal.good)
                            }
                            is UpdateCheckState.Error -> {
                                statusTv.text = res.message
                                statusTv.setTextColor(pal.bad)
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }.start()
        }
    }

    private fun showUpdateSheet(manifest: UpdateManifest, autoTriggered: Boolean) {
        if (updateSheetOpen || isFinishing || isDestroyed) return
        updateSheetOpen = true
        showSheet { dlg, sheet ->
            var explicitChoice = false
            val downloading = java.util.concurrent.atomic.AtomicBoolean(false)
            val downloadCancelled = java.util.concurrent.atomic.AtomicBoolean(false)

            dlg.setOnDismissListener { updateSheetOpen = false }
            dlg.setOnCancelListener {
                if (autoTriggered && !explicitChoice && !downloading.get()) {
                    AppUpdater.applyReminder(this, manifest.versionCode, UpdateReminder.LATER)
                    if (tab == 4) show(4)
                }
            }

            val dateTxt = if (manifest.buildDate.isNotBlank()) " · ${manifest.buildDate}" else ""
            sheetHead(dlg, sheet, "Update available · v${manifest.versionName}", "${manifest.trackLabel}$dateTxt")

            val sizeTxt = if (manifest.apkSize > 0L) fmt(this, manifest.apkSize) else "APK"
            sheet.add(kv("New version", "v${manifest.versionName} (build ${manifest.versionCode})"), 10)
            sheet.add(kv("Download size", sizeTxt), 4)

            if (!manifest.signatureCompatible) {
                val warnCard = LinearLayout(this)
                warnCard.orientation = VERT
                warnCard.background = round(0x1AD02F2F, 12)
                warnCard.setPadding(dp(12), dp(10), dp(12), dp(10))
                warnCard.addView(tx(
                    "Note: Your current install uses an older signing key. Back up JSON in Settings and uninstall DataFlow once if Android blocks the update.",
                    12f, pal.bad
                ))
                sheet.add(warnCard, 10)
            }

            // Expandable Changelog section
            val logBox = LinearLayout(this)
            logBox.orientation = VERT
            logBox.background = round(pal.tint, 12)
            logBox.setPadding(dp(12), dp(10), dp(12), dp(10))
            logBox.visibility = View.GONE
            logBox.addView(tx("What's new", 12.5f, pal.accent, true))
            for (line in manifest.changelog) {
                logBox.addView(tx(line, 12f, pal.text), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
            }

            val logToggle = pillAction("View changelog ▾", false, pal.accent) {
                val showing = logBox.visibility == View.VISIBLE
                logBox.visibility = if (showing) View.GONE else View.VISIBLE
            }
            sheet.add(logToggle, 12)
            sheet.add(logBox, 8)

            // Deferral / Reminder options
            val remindBox = LinearLayout(this)
            remindBox.orientation = VERT
            remindBox.addView(tx("Remind me later", 12f, pal.sub, true))
            fun pickReminder(r: UpdateReminder, msg: String) {
                explicitChoice = true
                AppUpdater.applyReminder(this, manifest.versionCode, r)
                dlg.dismiss()
                if (tab == 4) show(4)
                toast(msg)
            }
            val row1 = LinearLayout(this).apply { orientation = HORIZ }
            val cTomorrow = pillAction("Tomorrow", false, pal.text) {
                pickReminder(UpdateReminder.TOMORROW, "We'll remind you tomorrow.")
            }
            val c3Days = pillAction("In 3 days", false, pal.text) {
                pickReminder(UpdateReminder.THREE_DAYS, "We'll remind you in 3 days.")
            }
            val cNextWeek = pillAction("Next week", false, pal.text) {
                pickReminder(UpdateReminder.NEXT_WEEK, "We'll remind you next week.")
            }
            val cSkip = pillAction("Skip v${manifest.versionName}", false, pal.sub) {
                pickReminder(UpdateReminder.SKIP_VERSION, "Skipped v${manifest.versionName}. You can still update from Settings.")
            }
            row1.addView(cTomorrow, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
            row1.addView(c3Days, LinearLayout.LayoutParams(WRAP, WRAP))
            val row2 = LinearLayout(this).apply { orientation = HORIZ }
            row2.addView(cNextWeek, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
            row2.addView(cSkip, LinearLayout.LayoutParams(WRAP, WRAP))
            remindBox.addView(row1, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            remindBox.addView(row2, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            sheet.add(remindBox, 12)

            // Download progress UI (revealed on Update Now)
            val progWrap = LinearLayout(this)
            progWrap.orientation = VERT
            progWrap.visibility = View.GONE
            val progBar = ProgBar(this)
            progBar.trackColor = pal.line
            progBar.fillColor = pal.accent
            progWrap.addView(progBar, LinearLayout.LayoutParams(MATCH, dp(8)))
            val progTv = tx("Starting download…", 12f, pal.sub)
            progWrap.addView(progTv, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            sheet.add(progWrap, 12)

            val btns = LinearLayout(this)
            btns.orientation = HORIZ
            lateinit var laterBtn: TextView
            laterBtn = btn(if (autoTriggered) "Later" else "Close") {
                if (downloading.get()) {
                    downloadCancelled.set(true)
                    progTv.text = "Cancelling download…"
                    return@btn
                }
                explicitChoice = true
                if (autoTriggered) {
                    AppUpdater.applyReminder(this, manifest.versionCode, UpdateReminder.LATER)
                    if (tab == 4) show(4)
                }
                dlg.dismiss()
            }
            val updateBtn = btn("Update now", true) {}
            updateBtn.setOnClickListener {
                if (downloading.get()) return@setOnClickListener
                explicitChoice = true
                downloading.set(true)
                downloadCancelled.set(false)
                AppUpdater.clearReminder(this)
                dlg.setCancelable(false)
                remindBox.visibility = View.GONE
                laterBtn.text = "Cancel"
                updateBtn.isEnabled = false
                updateBtn.alpha = 0.6f
                progWrap.visibility = View.VISIBLE
                progBar.setFraction(0.02f)
                progTv.setTextColor(pal.sub)
                progTv.text = "Downloading ${manifest.trackLabel}…"
                Thread {
                    val result = AppUpdater.downloadApk(
                        this,
                        manifest,
                        isCancelled = { downloadCancelled.get() }
                    ) { doneBytes, totalBytes, pct ->
                        runOnUiThread {
                            if (!dlg.isShowing || downloadCancelled.get()) return@runOnUiThread
                            progBar.setFraction((pct / 100f).coerceIn(0.02f, 1f))
                            val totStr = if (totalBytes > 0L) " / ${fmt(this, totalBytes)}" else ""
                            progTv.text = "Downloading… ${fmt(this, doneBytes)}$totStr ($pct%)"
                            progTv.setTextColor(pal.sub)
                        }
                    }
                    runOnUiThread {
                        downloading.set(false)
                        dlg.setCancelable(true)
                        if (!dlg.isShowing || isFinishing || isDestroyed) return@runOnUiThread
                        laterBtn.text = if (autoTriggered) "Later" else "Close"
                        if (downloadCancelled.get()) {
                            remindBox.visibility = View.VISIBLE
                            progWrap.visibility = View.GONE
                            updateBtn.isEnabled = true
                            updateBtn.alpha = 1f
                            updateBtn.text = "Update now"
                            toast("Update download cancelled.")
                            return@runOnUiThread
                        }
                        result.onSuccess { apkFile ->
                            progBar.setFraction(1f)
                            if (!AppUpdater.canInstallPackages(this)) {
                                AppUpdater.pendingInstallFile = apkFile
                                progTv.text = "Allow \"Install unknown apps\" for DataFlow, then return to finish updating."
                                progTv.setTextColor(pal.warn)
                                updateBtn.isEnabled = true
                                updateBtn.alpha = 1f
                                updateBtn.text = "Allow & Install"
                                try {
                                    startActivity(AppUpdater.installUnknownAppsIntent(this))
                                } catch (_: Exception) {
                                    toast("Enable Install unknown apps in Android Settings for DataFlow.")
                                }
                            } else {
                                progTv.text = "Verified! Launching Android installer…"
                                progTv.setTextColor(pal.good)
                                dlg.dismiss()
                                if (!AppUpdater.launchInstaller(this, apkFile)) {
                                    toast("Unable to launch Android package installer.")
                                }
                            }
                        }.onFailure { err ->
                            remindBox.visibility = View.VISIBLE
                            progTv.text = err.message ?: "Download failed. Please try again."
                            progTv.setTextColor(pal.bad)
                            updateBtn.isEnabled = true
                            updateBtn.alpha = 1f
                            updateBtn.text = "Retry"
                        }
                    }
                }.start()
            }
            btns.addView(laterBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
            btns.addView(updateBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
            sheet.add(btns, 14)
        }
    }

    private fun privacySheet() {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Your privacy", "Your usage data stays on your device")
            val points = listOf(
                Triple("Offline usage data", "DataFlow never uploads your usage logs, apps, or history anywhere. Network access is used strictly to check and download app updates from GitHub.", "✓"),
                Triple("Stays on your device", "All history logs, limits, alerts, and widget data stay locally in app storage.", "★"),
                Triple("What Usage access reads", "Reads Android's byte counters per app and hour — never app content or websites.", "≡"),
                Triple("Zero ads or trackers", "No telemetry, no analytics SDKs, and no background data collection.", "●")
            )
            for ((idx, pt) in points.withIndex()) {
                val cardRow = LinearLayout(this)
                cardRow.orientation = HORIZ
                cardRow.gravity = Gravity.CENTER_VERTICAL
                cardRow.background = round(pal.tint, 14)
                cardRow.setPadding(dp(14), dp(12), dp(14), dp(12))
                val badge = ct(pt.third, 14f, pal.accent, true)
                badge.background = round(pal.card, 10)
                cardRow.addView(badge, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(12) })
                val tc = LinearLayout(this)
                tc.orientation = VERT
                tc.addView(tx(pt.first, 14f, pal.text, true))
                tc.addView(tx(pt.second, 12.5f, pal.sub), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
                cardRow.addView(tc, LinearLayout.LayoutParams(0, WRAP, 1f))
                sheet.add(cardRow, if (idx == 0) 14 else 8)
            }
            sheet.add(btn("Done", true) { dlg.dismiss() }, 16)
        }
    }

    private fun weekendLimitDialog() {
        val sp = P.sp(this)
        val curV = sp.getFloat("wknd_v", 3f)
        val curU = sp.getString("wknd_u", "GB") ?: "GB"
        customLimitSheet(
            "Weekend custom limit",
            "Used every Saturday and Sunday instead of your weekday limit",
            curV,
            curU
        ) { v, unit ->
            sp.edit().putFloat("wknd_v", v).putString("wknd_u", unit).apply()
            Eng.schedule(this)
            DataFlowWidgetHub.refreshAllWidgets(this)
            load()
        }
    }

    private fun manageHiddenAppsDialog() {
        val ovMap = P.appOverrides(this)
        val hiddenUids = ovMap.filter { it.value.hidden }.keys.toList()
        if (hiddenUids.isEmpty()) {
            toast("No apps are currently hidden.")
            return
        }
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val content = LinearLayout(this)
        content.orientation = VERT
        content.background = roundStroke(pal.card, pal.line, 20, 1f)
        content.setPadding(dp(18), dp(16), dp(18), dp(16))
        content.add(tx("Hidden apps (${hiddenUids.size})", 18f, pal.text, true))
        content.add(tx("Tap Unhide to return an app to the main Apps list.", 12f, pal.sub), 2)

        val listBox = LinearLayout(this)
        listBox.orientation = VERT
        for (uid in hiddenUids) {
            val ov = ovMap[uid] ?: continue
            val ai = info(uid)
            val dispName = ov.name?.takeIf { it.isNotBlank() } ?: ai.name
            val row = LinearLayout(this)
            row.orientation = HORIZ
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = round(pal.tint, 14)
            row.setPadding(dp(12), dp(10), dp(10), dp(10))
            val txtCol = LinearLayout(this)
            txtCol.orientation = VERT
            txtCol.addView(tx(dispName, 14f, pal.text, true))
            if (dispName != ai.name) txtCol.addView(tx("Original: ${ai.name}", 11f, pal.sub))
            row.addView(txtCol, LinearLayout.LayoutParams(0, WRAP, 1f))
            val unBtn = tx("Unhide", 13f, pal.accent, true)
            unBtn.setPadding(dp(12), dp(8), dp(12), dp(8))
            unBtn.background = round(pal.card, 10)
            unBtn.isClickable = true
            unBtn.setOnClickListener {
                P.updateAppOverride(this, uid, ov.copy(hidden = false))
                dlg.dismiss()
                toast("$dispName unhidden.")
                load()
            }
            row.addView(unBtn)
            listBox.add(row, 8)
        }
        val sv = ScrollView(this)
        sv.addView(listBox, ViewGroup.LayoutParams(MATCH, WRAP))
        content.addView(sv, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        val btns = LinearLayout(this)
        btns.orientation = HORIZ
        btns.addView(btn("Unhide all") {
            val map = P.appOverrides(this)
            for (uid in hiddenUids) {
                val cur = map[uid] ?: continue
                val next = cur.copy(hidden = false)
                if (next.isEmpty) map.remove(uid) else map[uid] = next
            }
            P.saveAppOverrides(this, map)
            dlg.dismiss()
            toast("All hidden apps unhidden.")
            load()
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
        btns.addView(btn("Close", true) { dlg.dismiss() },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
        content.add(btns, 14)

        dlg.setContentView(content)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(minOf(resources.displayMetrics.widthPixels - dp(24), dp(480)), WRAP)
            setDimAmount(0.5f)
        }
        dlg.setCanceledOnTouchOutside(true)
        safeShowDialog(dlg)
    }

    private fun simSelectDialog() {
        if (!Eng.hasPhonePermission(this)) {
            requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 23)
            return
        }
        val sims = Eng.activeSims(this)
        val sim1Lbl = sims.firstOrNull { it.slotNumber == 1 }?.label ?: "SIM 1"
        val sim2Lbl = sims.firstOrNull { it.slotNumber == 2 }?.label ?: "SIM 2"
        val items = arrayOf("Combined (All SIMs)", sim1Lbl, sim2Lbl)
        choose("SIM tracking", items, P.simSlot(this)) { idx ->
            P.sp(this).edit().putInt("sim_slot", idx).apply()
            P.clearUsageSnapshot(this)
            allAppRows = emptyList()
            cachedHourlyAt = 0L
            DataFlowWidgetHub.refreshAllWidgets(this)
            load()
        }
    }

    private fun setOngoingNotif(on: Boolean) {
        if (on && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 24)
            return
        }
        P.sp(this).edit().putBoolean("ongoing", on).apply()
        if (!on) P.suppressAutoOngoingForCurrentWindow(this)
        LiveMonitorService.sync(this)
        bgTick()
    }

    private fun setAutoOngoing(on: Boolean) {
        if (on && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 26)
            return
        }
        P.sp(this).edit().putBoolean("auto_ongoing_on", on).apply()
        if (!on) P.clearAutoOngoingActive(this)
        bgTick()
    }

    private fun autoOngoingPctDialog() {
        val cur = P.autoOngoingPct(this)
        val presets = listOf(50, 75, 100, 150, 200, 300)
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Auto-enable Live Notification", "Currently triggers at $cur% data used")
            for (chunk in presets.chunked(3)) {
                val r = LinearLayout(this)
                r.orientation = HORIZ
                for (i in chunk.indices) {
                    val v = chunk[i]
                    val lp = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                        if (i > 0) leftMargin = dp(6)
                    }
                    val sel = cur == v
                    r.addView(pillAction("${v}%", sel, if (sel) pal.accent else pal.sub) {
                        P.sp(this).edit().putInt("auto_ongoing_pct", v).putLong("auto_ongoing_sup_win", 0L).apply()
                        dlg.dismiss()
                        bgTick()
                        show(4)
                    }, lp)
                }
                sheet.add(r, 8)
            }
            val et = styledInput("Custom percent (e.g. 85, 250)", cur.toString(), InputType.TYPE_CLASS_NUMBER)
            val errTv = tx("", 12f, pal.bad, true)
            errTv.visibility = View.GONE
            sheet.add(et, 12)
            sheet.add(errTv, 4)
            val btns = LinearLayout(this)
            btns.orientation = HORIZ
            btns.addView(btn("Cancel") { dlg.dismiss() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
            btns.addView(btn("Save", true) {
                val v = et.text.toString().trim().toIntOrNull()
                if (v == null || v !in 10..1000) {
                    errTv.text = "Enter a percentage between 10 and 1000."
                    errTv.visibility = View.VISIBLE
                } else {
                    P.sp(this).edit().putInt("auto_ongoing_pct", v).putLong("auto_ongoing_sup_win", 0L).apply()
                    dlg.dismiss()
                    bgTick()
                    show(4)
                }
            }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
            sheet.add(btns, 12)
        }
    }

    private fun setSmartDetect(on: Boolean) {
        if (on && !Eng.netMode(this)) {
            confirmSheet(
                "Usage access needed",
                "Smart High Usage Detection needs Usage access to identify which app is pulling mobile data spikes.",
                "Open Usage access"
            ) { openUsage() }
            show(4)
            return
        }
        if (on && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 25)
            return
        }
        P.sp(this).edit().putBoolean("smart_detect_on", on).apply()
        SmartMonitorController.sync(this)
        Eng.schedule(this)
        show(4)
    }

    private fun testSmartAlert() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 25)
            return
        }
        if (!Eng.canNotify(this)) {
            toast("Android is blocking DataFlow notifications. Enable them in notification settings.")
            return
        }
        val base = P.base(this).toLong()
        val rate = 1_250L * base
        val sampleAlert = SpikeAlert(
            uid = 10142,
            key = "pkg:com.google.android.youtube",
            observedBps = rate,
            baselineBps = 220L * base,
            burstBytes = rate * 6L,
            durationSec = 6
        )
        Eng.sendHighUsageAlert(
            this,
            sampleAlert,
            appName = "YouTube",
            pkgName = "com.google.android.youtube",
            simIdx = P.simSlot(this),
            isTest = true
        )
        toast("Test high-usage alert sent.")
    }

    private fun limitDialog() {
        val sp = P.sp(this)
        val curV = sp.getFloat("lim_v", 2f)
        val curU = sp.getString("lim_u", "GB") ?: "GB"
        val presets = listOf(
            500f to "MB",
            1f to "GB",
            1.5f to "GB",
            2f to "GB",
            2.5f to "GB",
            3f to "GB",
            5f to "GB",
            15f to "GB",
            25f to "GB",
            30f to "GB"
        )
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Data limit", "Current: ${DataMath.formatAmountLabel(curV, curU)}")
            val items = presets.map { (v, u) -> DataMath.formatAmountLabel(v, u) to (curV == v && curU == u) }
            var i = 0
            while (i < items.size) {
                val r = LinearLayout(this)
                r.orientation = HORIZ
                val (lbl1, sel1) = items[i]
                val p1 = presets[i]
                val b1 = ct(lbl1, 14.5f, if (sel1) 0xFFFFFFFF.toInt() else pal.text, true)
                b1.minHeight = dp(46)
                b1.isClickable = true
                b1.background = if (sel1) rippled(pal.accent, 13, pal.line) else rippledStroke(pal.bg, pal.line, 13, pal.line)
                b1.setOnClickListener { dlg.dismiss(); setLimit(p1.first, p1.second) }
                r.addView(b1, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })

                if (i + 1 < items.size) {
                    val (lbl2, sel2) = items[i + 1]
                    val p2 = presets[i + 1]
                    val b2 = ct(lbl2, 14.5f, if (sel2) 0xFFFFFFFF.toInt() else pal.text, true)
                    b2.minHeight = dp(46)
                    b2.isClickable = true
                    b2.background = if (sel2) rippled(pal.accent, 13, pal.line) else rippledStroke(pal.bg, pal.line, 13, pal.line)
                    b2.setOnClickListener { dlg.dismiss(); setLimit(p2.first, p2.second) }
                    r.addView(b2, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })
                }
                sheet.add(r, if (i == 0) 14 else 8)
                i += 2
            }
            sheet.add(btn("Custom MB / GB...", true) { dlg.dismiss(); customLimit() }, 12)
            sheet.add(btn("Cancel") { dlg.dismiss() }, 8)
        }
    }

    private fun setLimit(v: Float, u: String) {
        P.sp(this).edit().putFloat("lim_v", v).putString("lim_u", u).apply()
        Eng.schedule(this)
        DataFlowWidgetHub.refreshAllWidgets(this)
        load()
    }

    private fun customLimitSheet(
        title: String,
        subtitle: String,
        initVal: Float,
        initUnit: String,
        onSave: (Float, String) -> Unit
    ) {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, title, subtitle)
            var unit = initUnit
            val initStr = if (initVal == kotlin.math.floor(initVal.toDouble()).toFloat()) initVal.toInt().toString() else initVal.toString()
            val row = LinearLayout(this)
            row.orientation = HORIZ
            row.gravity = Gravity.CENTER_VERTICAL
            val et = styledInput("Amount", initStr, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            row.addView(et, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
            val unitHolder = FrameLayout(this)
            fun rebuildUnit() {
                unitHolder.removeAllViews()
                unitHolder.addView(segPills(listOf("MB", "GB"), if (unit == "MB") 0 else 1) { idx ->
                    unit = if (idx == 0) "MB" else "GB"
                    rebuildUnit()
                })
            }
            rebuildUnit()
            row.addView(unitHolder)
            sheet.add(row, 14)

            val errTv = tx("", 12f, pal.bad, true)
            errTv.visibility = View.GONE
            sheet.add(errTv, 6)

            sheet.add(
                sheetButtons("Cancel", { dlg.dismiss() }, "Apply") {
                    val v = et.text.toString().toFloatOrNull()
                    if (v == null || v <= 0f || v > 100000f) {
                        errTv.text = "Enter an amount between 0 and 100,000."
                        errTv.visibility = View.VISIBLE
                    } else {
                        dlg.dismiss()
                        onSave(v, unit)
                    }
                },
                14
            )
        }
    }

    private fun customLimit() {
        val sp = P.sp(this)
        val curV = sp.getFloat("lim_v", 2f)
        val curU = sp.getString("lim_u", "GB") ?: "GB"
        customLimitSheet("Custom data limit", "Enter any MB or GB amount", curV, curU) { v, u ->
            setLimit(v, u)
        }
    }

    private fun pickTime(cur: Int, cb: (Int) -> Unit) {
        TimePickerDialog(this, { _, h, m -> cb(h * 60 + m) }, cur / 60, cur % 60, false).show()
    }

    private fun confirmSchedule(change: () -> Unit) {
        confirmSheet(
            "Update counting schedule?",
            "Takes effect right away. The active window closes as a partial record, and a new window starts if now is inside your new schedule.",
            "Apply"
        ) {
            change()
            P.clearUsageSnapshot(this)
            allAppRows = emptyList()
            cachedHourlyAt = 0L
            Thread {
                Eng.cutSession(this)
                Eng.schedule(this)
                runOnUiThread { load() }
            }.start()
        }
    }

    private fun addThreshold() {
        val cur = P.thresholds(this)
        val suggestions = listOf(60, 80, 85, 95, 110).filter { s -> cur.none { it.pct == s } }
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Add alert threshold", "Get notified when data reaches this percentage")
            val et = styledInput("Percent (1 to 300)", "", InputType.TYPE_CLASS_NUMBER)
            val errTv = tx("", 12f, pal.bad, true)
            errTv.visibility = View.GONE
            if (suggestions.isNotEmpty()) {
                val sugScroll = HorizontalScrollView(this)
                sugScroll.isHorizontalScrollBarEnabled = false
                val sugRow = LinearLayout(this)
                sugRow.orientation = HORIZ
                for (s in suggestions) {
                    val ch = pillAction("$s%", true, pal.accent) {
                        P.saveThresholds(this, cur + Thr(s, true))
                        bgTick()
                        dlg.dismiss()
                        show(4)
                    }
                    sugRow.addView(ch, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
                }
                sugScroll.addView(sugRow)
                sheet.add(sugScroll, 12)
            }
            sheet.add(et, 12)
            sheet.add(errTv, 6)
            sheet.add(
                sheetButtons("Cancel", { dlg.dismiss() }, "Add threshold") {
                    val v = et.text.toString().toIntOrNull()
                    if (v == null || v < 1 || v > 300) {
                        errTv.text = "Enter a whole number between 1 and 300."
                        errTv.visibility = View.VISIBLE
                    } else if (cur.any { it.pct == v }) {
                        errTv.text = "A $v% alert is already added."
                        errTv.visibility = View.VISIBLE
                    } else {
                        P.saveThresholds(this, cur + Thr(v, true))
                        bgTick()
                        dlg.dismiss()
                        show(4)
                    }
                },
                14
            )
        }
    }

    private fun setNotif(on: Boolean) {
        if (on && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 21)
            return
        }
        P.sp(this).edit().putBoolean("notif", on).apply()
        bgTick()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 21) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            P.sp(this).edit().putBoolean("notif", ok).apply()
            if (!ok) toast("Notifications are not allowed, so alerts cannot be shown.")
            bgTick()
            if (onboarding) {
                obNotif = ok
                showOnboarding()
            } else {
                show(tab)
            }
        } else if (requestCode == 22) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) testAlert()
            else toast("Notification permission was not granted.")
        } else if (requestCode == 23) {
            simSelectDialog()
        } else if (requestCode == 24) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            P.sp(this).edit().putBoolean("ongoing", ok).apply()
            LiveMonitorService.sync(this)
            bgTick()
            if (!onboarding) show(tab)
        } else if (requestCode == 25) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            P.sp(this).edit().putBoolean("smart_detect_on", ok).apply()
            if (!ok) toast("Notifications are needed to alert you on high data spikes.")
            SmartMonitorController.sync(this)
            Eng.schedule(this)
            if (!onboarding) show(tab)
        } else if (requestCode == 26) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            P.sp(this).edit().putBoolean("auto_ongoing_on", ok).apply()
            bgTick()
            if (!onboarding) show(tab)
        }
    }

    private fun testAlert() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 22)
            return
        }
        toast(
            if (Eng.sendTest(this)) "Test alert sent."
            else "Android is blocking DataFlow notifications. Allow them in the notification permission row."
        )
    }

    private fun openUsage() {
        try {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (e2: Exception) {
                toast("Open Settings, Apps, Special access, Usage access.")
            }
        }
    }

    private fun compareSources() {
        Thread {
            val now = System.currentTimeMillis()
            val w = Cycle.containing(this, now)
            if (w == null) {
                runOnUiThread {
                    confirmSheet(
                        "Compare sources",
                        "There's no active counting window right now, so there is nothing to compare yet.",
                        "Close"
                    ) {}
                }
                return@Thread
            }
            Eng.trafficSample(this)
            val sp = P.sp(this)
            val snap = if (sp.getLong("ts_s", 0L) == w.s) sp.getLong("ts_rx", 0L) + sp.getLong("ts_tx", 0L) else -1L
            val net = if (Eng.netMode(this)) Eng.netQuery(this, w.s, now) else null
            val a = if (net != null) fmt(this, net.rx + net.tx) else "Unavailable (needs Usage access)"
            val b = if (snap >= 0) fmt(this, snap) else "Unavailable"
            val diff = if (net != null && snap >= 0) fmt(this, kotlin.math.abs(net.rx + net.tx - snap)) else null
            val baseMb = P.base(this)
            val winTxt = "${dts(w.s)} – now"
            runOnUiThread {
                showSheet { dlg, sheet ->
                    sheetHead(dlg, sheet, "Compare sources", winTxt)
                    val box = LinearLayout(this)
                    box.orientation = VERT
                    box.background = round(pal.tint, 14)
                    box.setPadding(dp(14), dp(10), dp(14), dp(10))
                    box.add(kv("System statistics", a))
                    box.add(kv("Counter snapshots", b))
                    if (diff != null) box.add(kv("Difference", diff, pal.accent))
                    sheet.add(box, 12)
                    sheet.add(
                        tx(
                            "1 GB = $baseMb MB here. If phone settings differ by 2–7%, try toggling 1000 vs 1024 in Settings.",
                            12.5f, pal.sub
                        ),
                        10
                    )
                    sheet.add(btn("Done", true) { dlg.dismiss() }, 14)
                }
            }
        }.start()
    }

    // ---------------------------------------------------------------- export / backup / restore

    private fun createDoc(code: Int, mime: String, name: String) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = mime
        i.putExtra(Intent.EXTRA_TITLE, name)
        startActivityForResult(i, code)
    }

    private fun csv(): String {
        val sb = StringBuilder("date,window_start,window_end,downloaded_bytes,uploaded_bytes,total_bytes,limit_bytes,percent_used,source,quality,corrected\n")
        val z = ZoneId.systemDefault()
        val f = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        for (d in Db.get(this).all().sortedBy { it.s }) {
            val q = if (d.cor == 1) "corrected" else if (hasGap(d.fl, d.unc)) "gap" else if (d.fl != 0) "partial" else "complete"
            sb.append(dateOf(d.s)).append(',')
                .append(Instant.ofEpochMilli(d.s).atZone(z).format(f)).append(',')
                .append(Instant.ofEpochMilli(d.e).atZone(z).format(f)).append(',')
                .append(d.rx).append(',').append(d.tx).append(',').append(d.total).append(',').append(d.lim).append(',')
                .append(d.total * 100 / d.lim).append(',')
                .append(if (d.src == 0) "system_stats" else "snapshots").append(',')
                .append(q).append(',').append(d.cor).append('\n')
        }
        return sb.toString()
    }

    private fun backupJson(): String {
        val sp = P.sp(this)
        val o = JSONObject()
        o.put("v", 1)
        val s = JSONObject()
        s.put("lim_v", sp.getFloat("lim_v", 2f).toDouble())
        s.put("lim_u", sp.getString("lim_u", "GB") ?: "GB")
        s.put("sm", P.startMin(this))
        s.put("em", P.endMin(this))
        s.put("mode", P.mode(this))
        s.put("cday", P.cycleDay(this))
        s.put("mday", P.monthStartDay(this))
        s.put("wknd_on", P.weekendLimitOn(this))
        s.put("wknd_v", sp.getFloat("wknd_v", 3f).toDouble())
        s.put("wknd_u", sp.getString("wknd_u", "GB") ?: "GB")
        s.put("rollover", P.rolloverOn(this))
        s.put("w2_on", P.secondWinOn(this))
        s.put("w2_sm", P.startMin2(this))
        s.put("w2_em", P.endMin2(this))
        s.put("ongoing", P.ongoingNotif(this))
        s.put("auto_ongoing_on", P.autoOngoingOn(this))
        s.put("auto_ongoing_pct", P.autoOngoingPct(this))
        s.put("smart_detect_on", P.smartDetectOn(this))
        s.put("smart_detect_sens", P.smartDetectSensitivity(this))
        s.put("sim_slot", P.simSlot(this))
        s.put("app_period", P.appPeriod(this))
        s.put("app_sort", P.appSort(this))
        s.put("min_kb", P.appMinKb(this))
        s.put("theme", sp.getInt("theme", 1))
        s.put("base", P.base(this))
        s.put("notif", P.notif(this))
        s.put("thr", P.thresholds(this).joinToString(",") { "${it.pct}:${if (it.on) 1 else 0}" })
        o.put("settings", s)
        val ovRaw = sp.getString("app_ov", null)
        if (!ovRaw.isNullOrEmpty()) o.put("app_ov", JSONObject(ovRaw))
        val arr = JSONArray()
        for (d in Db.get(this).all()) {
            val j = JSONObject()
            j.put("s", d.s); j.put("e", d.e); j.put("rx", d.rx); j.put("tx", d.tx); j.put("lim", d.lim)
            j.put("src", d.src); j.put("fl", d.fl); j.put("unc", d.unc); j.put("cor", d.cor)
            arr.put(j)
        }
        o.put("days", arr)
        return o.toString()
    }

    private fun restore(text: String) {
        try {
            val o = JSONObject(text)
            require(o.getInt("v") == 1)
            val s = o.getJSONObject("settings")
            val limV = s.getDouble("lim_v")
            val limU = s.getString("lim_u")
            require(!limV.isNaN() && !limV.isInfinite() && limV > 0 && limV <= 100000 && (limU == "GB" || limU == "MB"))
            val wkndV = s.optDouble("wknd_v", 3.0)
            val wkndU = s.optString("wknd_u", "GB")
            require(!wkndV.isNaN() && !wkndV.isInfinite() && wkndV > 0 && wkndV <= 100000 && (wkndU == "GB" || wkndU == "MB"))
            val sm = s.getInt("sm")
            val em = s.getInt("em")
            require(sm in 0..1439 && em in 0..1439)
            val mode = s.getInt("mode")
            require(mode in 0..1)
            val cd = s.getInt("cday")
            require(cd in 1..28)
            val md = if (s.has("mday")) s.getInt("mday") else 1
            require(md in 1..28)
            val th = s.getInt("theme")
            require(th in 0..2)
            val base = s.getInt("base")
            require(base == 1000 || base == 1024)
            val notif = s.getBoolean("notif")
            val thrRaw = s.getString("thr")
            require(thrRaw.length < 200)
            val thr = P.parseThr(thrRaw)
            val arr = o.getJSONArray("days")
            require(arr.length() <= 5000)
            val list = ArrayList<Day>()
            val maxB = 10_000_000_000_000L
            for (i in 0 until arr.length()) {
                val j = arr.getJSONObject(i)
                val d = Day(j.getLong("s"), j.getLong("e"), j.getLong("rx"), j.getLong("tx"), j.getLong("lim"),
                    j.getInt("src"), j.getInt("fl"), j.getLong("unc"), j.getInt("cor"))
                require(d.s > 0 && d.e > d.s && d.rx in 0..maxB && d.tx in 0..maxB && d.lim > 0 && d.lim <= maxB &&
                    d.src in 0..1 && d.fl in 0..63 && d.unc in 0..maxB && d.cor in 0..1)
                list.add(d)
            }
            val cleanOv = HashMap<Int, AppOv>()
            val ovObj = o.optJSONObject("app_ov")
            if (ovObj != null) {
                require(ovObj.length() <= 1000)
                val keys = ovObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val uid = k.toIntOrNull()
                    require(uid != null && uid >= 0)
                    val j = ovObj.getJSONObject(k)
                    val rawName = if (j.has("name")) j.optString("name", "") else ""
                    val safeName = rawName.replace(Regex("[\\p{Cntrl}]"), "").trim().take(80).takeIf { it.isNotEmpty() }
                    val hid = j.optBoolean("hidden", false)
                    val rx = if (j.has("rx")) j.getLong("rx").also { require(it in 0..maxB) } else null
                    val tx = if (j.has("tx")) j.getLong("tx").also { require(it in 0..maxB) } else null
                    val ov = AppOv(safeName, hid, rx, tx)
                    if (!ov.isEmpty) cleanOv[uid] = ov
                }
            }
            val ed = P.sp(this).edit().putFloat("lim_v", limV.toFloat()).putString("lim_u", limU).putInt("sm", sm).putInt("em", em)
                .putInt("mode", mode).putInt("cday", cd).putInt("mday", md).putInt("theme", th).putInt("base", base).putBoolean("notif", notif)
                .putBoolean("wknd_on", s.optBoolean("wknd_on", false))
                .putFloat("wknd_v", wkndV.toFloat())
                .putString("wknd_u", wkndU)
                .putBoolean("rollover", s.optBoolean("rollover", false))
                .putBoolean("w2_on", s.optBoolean("w2_on", false))
                .putInt("w2_sm", s.optInt("w2_sm", 0).coerceIn(0, 1439))
                .putInt("w2_em", s.optInt("w2_em", 360).coerceIn(0, 1439))
                .putBoolean("ongoing", s.optBoolean("ongoing", false))
                .putBoolean("auto_ongoing_on", s.optBoolean("auto_ongoing_on", false))
                .putInt("auto_ongoing_pct", s.optInt("auto_ongoing_pct", 100).coerceIn(10, 1000))
                .putBoolean("smart_detect_on", s.optBoolean("smart_detect_on", false))
                .putInt("smart_detect_sens", s.optInt("smart_detect_sens", 1).coerceIn(0, 2))
                .putInt("sim_slot", s.optInt("sim_slot", 0).coerceIn(0, 2))
                .putInt("app_period", s.optInt("app_period", 0).coerceIn(0, 4))
                .putInt("app_sort", s.optInt("app_sort", 0).coerceIn(0, 3))
                .putInt("min_kb", s.optInt("min_kb", 100).coerceIn(0, 1_048_576))
            ed.remove("app_ov")
            ed.apply()
            P.saveAppOverrides(this, cleanOv)
            P.saveThresholds(this, thr)
            P.clearUsageSnapshot(this)
            Db.get(this).replaceAll(list)
            Eng.schedule(this)
            LiveMonitorService.sync(this)
            SmartMonitorController.sync(this)
            DataFlowWidgetHub.refreshAllWidgets(this)
            runOnUiThread {
                toast("Backup restored.")
                recreate()
            }
        } catch (_: Exception) {
            runOnUiThread { toast("This backup file is not valid. Nothing was changed.") }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        if (requestCode == 11 || requestCode == 12) {
            val text = pendingText ?: when {
                requestCode == 11 || pendingExportKind == "csv" -> csv()
                else -> backupJson()
            }
            pendingText = null
            pendingExportKind = null
            Thread {
                try {
                    contentResolver.openOutputStream(uri, "w")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    runOnUiThread { toast("Saved.") }
                } catch (_: Exception) {
                    runOnUiThread { toast("Could not write to that file.") }
                }
            }.start()
        } else if (requestCode == 13) {
            Thread {
                try {
                    val ins = contentResolver.openInputStream(uri) ?: return@Thread
                    val bos = ByteArrayOutputStream()
                    ins.use {
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = it.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= 2_000_000)
                            bos.write(buf, 0, n)
                        }
                    }
                    restore(bos.toString("UTF-8"))
                } catch (_: Exception) {
                    runOnUiThread { toast("Could not read that file.") }
                }
            }.start()
        }
    }

    // ---------------------------------------------------------------- ONBOARDING

    private fun initOnboardingState(fromPrefs: Boolean) {
        obPage = 0
        if (fromPrefs) {
            val sp = P.sp(this)
            obMode = P.mode(this)
            obLimV = sp.getFloat("lim_v", if (obMode == 0) 2f else 30f)
            obLimU = sp.getString("lim_u", "GB") ?: "GB"
            obSm = P.startMin(this)
            obEm = P.endMin(this)
            obCday = P.cycleDay(this)
            obNotif = P.notif(this)
        } else {
            obMode = 0
            obLimV = 2f
            obLimU = "GB"
            obSm = 0
            obEm = 0
            obCday = 1
            obNotif = true
        }
    }

    private fun showOnboarding() {
        onboarding = true
        nav.visibility = View.GONE
        applyBottomInset()
        body.removeAllViews()
        body.addView(onboardView(), FrameLayout.LayoutParams(MATCH, MATCH))
        syncBack()
    }

    private fun finishOnboarding() {
        val sp = P.sp(this)
        sp.edit()
            .putBoolean("onboarded", true)
            .putInt("mode", obMode)
            .putFloat("lim_v", obLimV)
            .putString("lim_u", obLimU)
            .putInt("sm", obSm)
            .putInt("em", obEm)
            .putInt("cday", obCday.coerceIn(1, 28))
            .putBoolean("notif", obNotif)
            .apply()
        onboarding = false
        nav.visibility = View.VISIBLE
        applyBottomInset()
        Thread {
            try {
                if (sp.getLong("ts_s", 0L) != 0L) Eng.cutSession(this)
                Eng.schedule(this)
                DataFlowWidgetHub.refreshAllWidgets(this)
            } catch (_: Throwable) {
            }
            runOnUiThread { if (!isFinishing && !isDestroyed) go(0) }
        }.start()
    }

    private fun obOptionCard(
        title: String,
        sub: String,
        selected: Boolean,
        badgeText: String? = null,
        onClick: () -> Unit
    ): View {
        val c = LinearLayout(this)
        c.orientation = HORIZ
        c.gravity = Gravity.CENTER_VERTICAL
        c.setPadding(dp(16), dp(14), dp(16), dp(14))
        c.background = rippledStroke(
            if (selected) pal.tint else pal.card,
            if (selected) pal.accent else pal.line,
            16,
            pal.line
        )
        c.isClickable = true
        val txt = LinearLayout(this)
        txt.orientation = VERT
        val head = LinearLayout(this)
        head.orientation = HORIZ
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(tx(title, 15.5f, if (selected) pal.accent else pal.text, true))
        if (badgeText != null) {
            val tag = tx(badgeText, 10.5f, if (selected) 0xFFFFFFFF.toInt() else pal.accent, true)
            tag.setPadding(dp(7), dp(2), dp(7), dp(2))
            tag.background = round(if (selected) pal.accent else pal.tint, 8)
            head.addView(tag, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
        }
        txt.addView(head)
        txt.addView(tx(sub, 12.5f, pal.sub), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(3) })
        c.addView(txt, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(10) })

        val dot = ct(if (selected) "✓" else "", 14f, 0xFFFFFFFF.toInt(), true)
        dot.background = if (selected) round(pal.accent, 13) else roundStroke(pal.bg, pal.line, 13, 1.5f)
        c.addView(dot, LinearLayout.LayoutParams(dp(26), dp(26)))
        c.setOnClickListener { onClick() }
        return c
    }

    private fun obPresetTile(
        label: String,
        badge: String?,
        selected: Boolean,
        onClick: () -> Unit
    ): View {
        val c = LinearLayout(this)
        c.orientation = VERT
        c.gravity = Gravity.CENTER
        c.minimumHeight = dp(68)
        c.setPadding(dp(10), dp(10), dp(10), dp(10))
        c.background = rippledStroke(
            if (selected) pal.tint else pal.card,
            if (selected) pal.accent else pal.line,
            15,
            pal.line
        )
        c.isClickable = true
        c.addView(ct(label, 16f, if (selected) pal.accent else pal.text, true))
        if (badge != null) {
            val tag = ct(badge, 10f, if (selected) 0xFFFFFFFF.toInt() else pal.accent, true)
            tag.setPadding(dp(7), dp(2), dp(7), dp(2))
            tag.background = round(if (selected) pal.accent else pal.tint, 7)
            c.addView(tag, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(4) })
        }
        c.setOnClickListener { onClick() }
        return c
    }

    private fun obCustomLimitDialog() {
        customLimitSheet(
            if (obMode == 0) "Custom daily limit" else "Custom monthly limit",
            "Enter your limit and choose MB or GB",
            obLimV,
            obLimU
        ) { v, u ->
            obLimV = v
            obLimU = u
            showOnboarding()
        }
    }

    private fun obCustomHoursDialog() {
        showSheet { dlg, sheet ->
            sheetHead(dlg, sheet, "Custom counting hours", "Overnight schedules work automatically")

            var tmpSm = obSm
            var tmpEm = obEm
            val durTv = tx("", 12.5f, pal.accent, true)
            durTv.setPadding(dp(12), dp(8), dp(12), dp(8))
            durTv.background = round(pal.tint, 10)

            lateinit var startBtn: TextView
            lateinit var endBtn: TextView

            fun syncLabels() {
                startBtn.text = tm(tmpSm)
                endBtn.text = tm(tmpEm)
                val span = DataMath.spanMin(tmpSm, tmpEm)
                durTv.text = "Active ${DataMath.formatDurationMin(span)} each day"
            }

            val sRow = LinearLayout(this)
            sRow.orientation = HORIZ
            sRow.gravity = Gravity.CENTER_VERTICAL
            sRow.addView(tx("Starts at", 14.5f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
            startBtn = pillAction(tm(tmpSm)) {
                pickTime(tmpSm) { v -> tmpSm = v; syncLabels() }
            }
            sRow.addView(startBtn)
            sheet.add(sRow, 14)

            val eRow = LinearLayout(this)
            eRow.orientation = HORIZ
            eRow.gravity = Gravity.CENTER_VERTICAL
            eRow.addView(tx("Ends at", 14.5f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
            endBtn = pillAction(tm(tmpEm)) {
                pickTime(tmpEm) { v -> tmpEm = v; syncLabels() }
            }
            eRow.addView(endBtn)
            sheet.add(eRow, 10)

            syncLabels()
            sheet.add(durTv, 12)

            sheet.add(
                sheetButtons("Cancel", { dlg.dismiss() }, "Apply") {
                    obSm = tmpSm
                    obEm = tmpEm
                    dlg.dismiss()
                    showOnboarding()
                },
                16
            )
        }
    }

    private fun obCustomCycleDayDialog() {
        dayGridSheet("Cycle reset day", "Pick the day each month when your plan renews", obCday) { day ->
            obCday = day
            showOnboarding()
        }
    }

    private fun onboardView(): View = screen { col ->
        // Top header bar with brand + step counter + Skip
        val topBar = LinearLayout(this)
        topBar.orientation = HORIZ
        topBar.gravity = Gravity.CENTER_VERTICAL
        val logo = ImageView(this)
        logo.setImageResource(R.drawable.ic_logo)
        logo.contentDescription = "DataFlow logo"
        topBar.addView(logo, LinearLayout.LayoutParams(dp(36), dp(36)))
        val titleCol = LinearLayout(this)
        titleCol.orientation = VERT
        titleCol.setPadding(dp(10), 0, 0, 0)
        titleCol.addView(tx("DataFlow", 15f, pal.text, true))
        titleCol.addView(tx("Step ${obPage + 1} of 4", 11.5f, pal.sub))
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f))
        val skipTv = pillAction("Skip", false, pal.sub) { finishOnboarding() }
        topBar.addView(skipTv)
        col.add(topBar, 4)

        // Step progress pills
        val dots = LinearLayout(this)
        dots.orientation = HORIZ
        for (i in 0..3) {
            val bar = View(this)
            bar.background = round(if (i <= obPage) pal.accent else pal.line, 3)
            dots.addView(
                bar,
                LinearLayout.LayoutParams(0, dp(5), 1f).apply {
                    if (i < 3) rightMargin = dp(6)
                }
            )
        }
        col.add(dots, 12)

        when (obPage) {
            0 -> {
                col.add(tx("How would you like to track?", 22f, pal.text, true), 18)
                col.add(tx("Pick the option that matches your SIM plan.", 13.5f, pal.sub), 6)

                col.add(
                    obOptionCard(
                        "Daily data packs",
                        "Tracks each day against a daily limit like 1.5 GB or 2 GB/day.",
                        obMode == 0,
                        "Popular"
                    ) {
                        if (obMode != 0) {
                            obMode = 0
                            if (obLimV >= 10f && obLimU == "GB") { obLimV = 2f; obLimU = "GB" }
                        }
                        showOnboarding()
                    },
                    16
                )
                col.add(
                    obOptionCard(
                        "Monthly plans",
                        "Tracks one shared quota for your full monthly cycle (like 25 GB or 30 GB).",
                        obMode == 1,
                        null
                    ) {
                        if (obMode != 1) {
                            obMode = 1
                            if (obLimV < 10f || obLimU == "MB") { obLimV = 30f; obLimU = "GB" }
                        }
                        showOnboarding()
                    },
                    10
                )
                val note = card(14)
                note.add(tx("Your usage stays on your phone", 13.5f, pal.accent, true))
                note.add(tx("Usage data never leaves your device — no accounts, no tracking, and zero ads.", 12.5f, pal.sub), 3)
                col.add(note, 14)
            }

            1 -> {
                val isDaily = obMode == 0
                col.add(tx(if (isDaily) "Set your daily limit" else "Set your monthly limit", 22f, pal.text, true), 18)
                col.add(tx(
                    if (isDaily) "Pick your daily data cap or enter a custom amount."
                    else "Pick your monthly data cap or enter a custom amount.",
                    13.5f, pal.sub
                ), 6)

                val presets = if (isDaily) listOf(
                    Triple(500f, "MB", null),
                    Triple(1f, "GB", null),
                    Triple(1.5f, "GB", null),
                    Triple(2f, "GB", "Preferred"),
                    Triple(2.5f, "GB", null),
                    Triple(3f, "GB", null),
                    Triple(5f, "GB", null)
                ) else listOf(
                    Triple(10f, "GB", null),
                    Triple(15f, "GB", null),
                    Triple(25f, "GB", "Popular"),
                    Triple(30f, "GB", "Preferred"),
                    Triple(50f, "GB", null),
                    Triple(75f, "GB", null),
                    Triple(100f, "GB", null)
                )

                val matchedPreset = presets.any { it.first == obLimV && it.second == obLimU }
                val allTiles = presets.map { (v, u, badge) ->
                    Triple(DataMath.formatAmountLabel(v, u), badge, Pair(obLimV == v && obLimU == u) {
                        obLimV = v; obLimU = u; showOnboarding()
                    })
                } + listOf(
                    Triple(
                        if (!matchedPreset) DataMath.formatAmountLabel(obLimV, obLimU) else "Custom",
                        if (!matchedPreset) "Custom" else "Any MB / GB",
                        Pair(!matchedPreset) { obCustomLimitDialog() }
                    )
                )

                var idx = 0
                while (idx < allTiles.size) {
                    val row = LinearLayout(this)
                    row.orientation = HORIZ
                    val left = allTiles[idx]
                    row.addView(
                        obPresetTile(left.first, left.second, left.third.first, left.third.second),
                        LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(5) }
                    )
                    if (idx + 1 < allTiles.size) {
                        val right = allTiles[idx + 1]
                        row.addView(
                            obPresetTile(right.first, right.second, right.third.first, right.third.second),
                            LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(5) }
                        )
                    } else {
                        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                    }
                    col.add(row, if (idx == 0) 16 else 10)
                    idx += 2
                }

                val selCard = card(14)
                selCard.add(kv("Selected limit", DataMath.formatAmountLabel(obLimV, obLimU), pal.accent))
                col.add(selCard, 12)
            }

            2 -> {
                if (obMode == 0) {
                    col.add(tx("Pick counting hours", 22f, pal.text, true), 18)
                    col.add(tx("Choose when your daily quota resets and counts.", 13.5f, pal.sub), 6)

                    val isNormal = obSm == 0 && obEm == 0
                    val isDaytime = obSm == 720 && obEm == 0
                    val isMorning = obSm == 360 && obEm == 0
                    val isCustom = !isNormal && !isDaytime && !isMorning

                    col.add(
                        obOptionCard(
                            "Normal day (12:00 AM – 12:00 AM)",
                            "Counts all 24 hours from midnight to midnight.",
                            isNormal,
                            "Recommended"
                        ) { obSm = 0; obEm = 0; showOnboarding() },
                        14
                    )
                    col.add(
                        obOptionCard(
                            "Daytime only (12:00 PM – 12:00 AM)",
                            "Skips midnight to noon — great for free night data plans.",
                            isDaytime
                        ) { obSm = 720; obEm = 0; showOnboarding() },
                        10
                    )
                    col.add(
                        obOptionCard(
                            "Morning to Night (6:00 AM – 12:00 AM)",
                            "Counts 6 AM to midnight; leaves overnight traffic out.",
                            isMorning
                        ) { obSm = 360; obEm = 0; showOnboarding() },
                        10
                    )
                    val customSub = if (isCustom) {
                        "Selected: ${tm(obSm)} – ${tm(obEm)} (${DataMath.formatDurationMin(DataMath.spanMin(obSm, obEm))})"
                    } else {
                        "Set your own start and end times."
                    }
                    col.add(
                        obOptionCard(
                            "Custom schedule",
                            customSub,
                            isCustom,
                            if (isCustom) "Active" else "Set hours"
                        ) { obCustomHoursDialog() },
                        10
                    )
                } else {
                    col.add(tx("Cycle renewal day", 22f, pal.text, true), 18)
                    col.add(tx("Pick the day of the month when your monthly data renews.", 13.5f, pal.sub), 6)

                    val dayPresets = listOf(1, 5, 10, 15, 20)
                    val isCustomDay = obCday !in dayPresets
                    val tiles = dayPresets.map { d ->
                        Triple("Day $d", if (d == 1) "Default" else null, Pair(obCday == d) {
                            obCday = d; showOnboarding()
                        })
                    } + listOf(
                        Triple(
                            if (isCustomDay) "Day $obCday" else "Pick day",
                            if (isCustomDay) "Custom" else "1–28 grid",
                            Pair(isCustomDay) { obCustomCycleDayDialog() }
                        )
                    )
                    var idx = 0
                    while (idx < tiles.size) {
                        val row = LinearLayout(this)
                        row.orientation = HORIZ
                        val left = tiles[idx]
                        row.addView(
                            obPresetTile(left.first, left.second, left.third.first, left.third.second),
                            LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(5) }
                        )
                        val right = tiles[idx + 1]
                        row.addView(
                            obPresetTile(right.first, right.second, right.third.first, right.third.second),
                            LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(5) }
                        )
                        col.add(row, if (idx == 0) 16 else 10)
                        idx += 2
                    }
                }
            }

            else -> {
                col.add(tx("Almost ready", 22f, pal.text, true), 18)
                col.add(tx("Allow Usage access for per-app details, then start tracking.", 13.5f, pal.sub), 6)

                val summaryCard = card(15)
                summaryCard.add(tx("Summary", 14.5f, pal.text, true))
                summaryCard.add(kv("Tracking mode", if (obMode == 0) "Daily" else "Monthly"), 6)
                summaryCard.add(kv("Data limit", DataMath.formatAmountLabel(obLimV, obLimU), pal.accent))
                summaryCard.add(
                    kv(
                        if (obMode == 0) "Counting hours" else "Cycle reset day",
                        if (obMode == 0) "${tm(obSm)} – ${tm(obEm)}" else "Day $obCday of each month"
                    )
                )
                col.add(summaryCard, 14)

                val uaOk = Eng.hasUsageAccess(this)
                val uaCard = card(15)
                val uaTop = LinearLayout(this)
                uaTop.orientation = HORIZ
                uaTop.gravity = Gravity.CENTER_VERTICAL
                uaTop.addView(tx("Usage access", 14.5f, pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
                val uaBadge = tx(if (uaOk) "Allowed ✓" else "Recommended", 11.5f, if (uaOk) pal.good else pal.warn, true)
                uaBadge.setPadding(dp(8), dp(3), dp(8), dp(3))
                uaBadge.background = round(if (uaOk) 0x220E8F63 else 0x22A86400, 8)
                uaTop.addView(uaBadge)
                uaCard.add(uaTop)
                uaCard.add(tx(
                    if (uaOk) "Per-app and hourly usage details are ready."
                    else "Lets DataFlow read system byte counters locally for per-app usage and widgets.",
                    12.5f, pal.sub
                ), 6)
                if (!uaOk) {
                    uaCard.add(btn("Open Usage access settings", true) { openUsage() }, 10)
                }
                col.add(uaCard, 12)

                val notifCard = card(4)
                notifCard.add(switchRow("Data alerts", "Warn at 50%, 75%, 90% and 100% used", obNotif) { on ->
                    if (on && Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 21)
                    } else {
                        obNotif = on
                    }
                })
                col.add(notifCard, 12)
            }
        }

        // Navigation buttons
        val navRow = LinearLayout(this)
        navRow.orientation = HORIZ
        if (obPage > 0) {
            navRow.addView(btn("Back") { obPage--; showOnboarding() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
        }
        navRow.addView(btn(if (obPage == 3) "Get started" else "Continue", true) {
            if (obPage == 3) finishOnboarding() else { obPage++; showOnboarding() }
        }, LinearLayout.LayoutParams(0, WRAP, 2f).apply { if (obPage > 0) leftMargin = dp(6) })
        col.add(navRow, 20)
    }

}


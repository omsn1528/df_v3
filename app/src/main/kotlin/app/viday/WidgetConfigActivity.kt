package app.viday

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Per-instance widget customization screen.
 * Supports Theme (Dark/Light/Transparent/Auto), Accent Color (+ Material You),
 * Layout Density (Auto/Compact/Expanded), Privacy Number Hiding, SIM Filter, and Cycle Scope.
 */
@Suppress("DEPRECATION")
class WidgetConfigActivity : Activity() {

    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var kind = WidgetKind.DASHBOARD
    private var cfg = WidgetConfig(AppWidgetManager.INVALID_APPWIDGET_ID)
    private lateinit var pal: Pal
    private lateinit var previewWrap: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        val sp = P.sp(this)
        val th = sp.getInt("theme", 1)
        val dark = th == 2 || (th == 0 &&
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
        setTheme(if (dark) R.style.Theme_DataFlow_Dark else R.style.Theme_DataFlow_Light)
        super.onCreate(savedInstanceState)

        setResult(RESULT_CANCELED)
        widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)
        val clsName = info?.provider?.className ?: ""
        kind = when {
            clsName.endsWith("CompactWidgetProvider") -> WidgetKind.COMPACT
            clsName.endsWith("DailyStatsWidgetProvider") -> WidgetKind.DAILY_STATS
            else -> WidgetKind.DASHBOARD
        }
        cfg = WidgetPrefs.load(this, widgetId, kind).copy(kind = kind)
        pal = Pal(dark)

        window.setBackgroundDrawable(ColorDrawable(pal.bg))
        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.card

        buildUi()
    }

    private fun tx(s: String, sp: Float, col: Int = pal.text, bold: Boolean = false): TextView {
        return TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(col)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    }

    private fun seg(labels: List<String>, selected: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundStroke(pal.bg, pal.line, 12, 1f)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        for ((idx, label) in labels.withIndex()) {
            val active = idx == selected
            val b = tx(label, 11.5f, if (active) pal.card else pal.sub, active).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = if (active) round(pal.accent, 9) else round(0, 9)
                isClickable = true
                setOnClickListener { onPick(idx) }
            }
            if (active) b.setTextColor(0xFFFFFFFF.toInt())
            row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return row
    }

    private fun refreshPreview() {
        previewWrap.removeAllViews()
        val wPal = WidgetThemeResolver.resolve(this, cfg)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(wPal.bgDrawableRes)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val hide = cfg.hideNumbers
        val usedTxt = fmt(this, 1_546_000_000L, hide)
        val limTxt = fmt(this, 2_147_483_648L, hide)
        val remTxt = fmt(this, 601_000_000L, hide)

        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(tx("DATAFLOW · ${kind.title.uppercase()}", 10f, wPal.textSecondary, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(tx("72%", 10f, wPal.accentColor, true))
        card.addView(head)

        card.addView(tx("$usedTxt of $limTxt", 17f, wPal.textPrimary, true),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        card.addView(tx("$remTxt remaining", 12f, wPal.goodColor, true),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })

        val barImg = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(WidgetBitmapRenderer.horizontalBar(this@WidgetConfigActivity, 0.72f, wPal, wPal.accentColor))
        }
        card.addView(barImg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(7)).apply { topMargin = dp(8) })
        previewWrap.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(24))
        }

        col.addView(tx("Configure Widget", 22f, pal.text, true))
        col.addView(tx(kind.title, 13f, pal.sub),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })

        previewWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(previewWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        refreshPreview()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundStroke(pal.card, pal.line, 18, 1f)
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }

        fun section(title: String, control: View) {
            card.addView(tx(title, 13f, pal.text, true),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12); bottomMargin = dp(6) })
            card.addView(control, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val themeIdx = cfg.theme
        card.addView(tx("Appearance", 13f, pal.text, true),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        lateinit var renderForm: () -> Unit
        renderForm = {
            card.removeAllViews()
            card.addView(tx("Appearance", 13f, pal.text, true),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
            card.addView(seg(listOf("Auto", "Dark", "Light", "Glass D", "Glass L"), cfg.theme) { idx ->
                cfg = cfg.copy(theme = idx); refreshPreview(); renderForm()
            })

            val accentLabels = if (Build.VERSION.SDK_INT >= 31) listOf("Blue", "Green", "Amber", "Red", "You") else listOf("Blue", "Green", "Amber", "Red")
            section("Accent color", seg(accentLabels, cfg.accent.coerceIn(0, accentLabels.lastIndex)) { idx ->
                cfg = cfg.copy(accent = idx); refreshPreview(); renderForm()
            })

            section("Layout density", seg(listOf("Auto", "Compact", "Expanded"), cfg.density) { idx ->
                cfg = cfg.copy(density = idx); refreshPreview(); renderForm()
            })

            section("SIM filter", seg(listOf("App", "All", "SIM 1", "SIM 2"), cfg.simFilter + 1) { idx ->
                cfg = cfg.copy(simFilter = idx - 1); refreshPreview(); renderForm()
            })

            section("Billing cycle", seg(listOf("App", "Daily", "Monthly"), cfg.cycleOverride + 1) { idx ->
                cfg = cfg.copy(cycleOverride = idx - 1); refreshPreview(); renderForm()
            })

            val privRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(14), 0, dp(2))
            }
            val privTxt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            privTxt.addView(tx("Hide usage numbers", 14f, pal.text, true))
            privTxt.addView(tx("Show % and progress bar while masking GB/MB", 11.5f, pal.sub))
            privRow.addView(privTxt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val sw = Switch(this).apply {
                isChecked = cfg.hideNumbers
                setOnCheckedChangeListener { _, b ->
                    cfg = cfg.copy(hideNumbers = b)
                    refreshPreview()
                }
            }
            privRow.addView(sw)
            card.addView(privRow)
        }
        renderForm()

        col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })

        val saveBtn = tx("Apply widget", 15f, 0xFFFFFFFF.toInt(), true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = rippled(pal.accent, 14, pal.line)
            isClickable = true
            setOnClickListener { saveAndFinish() }
        }
        col.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })

        val sv = ScrollView(this)
        sv.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
    }

    private fun saveAndFinish() {
        WidgetPrefs.save(this, cfg)
        Thread {
            DataFlowWidgetHub.refreshSingleWidget(this, widgetId, kind)
            DataFlowWidgetHub.syncBackgroundJob(this)
            runOnUiThread {
                val res = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                setResult(RESULT_OK, res)
                finish()
            }
        }.start()
    }
}

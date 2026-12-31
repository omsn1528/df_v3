package app.viday

import android.app.job.JobParameters
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.Executors

/**
 * Shared single-executor AppWidgetProvider base class for all DataFlow widgets.
 * Ensures zero duplicate background work, clean config cleanup on deletion,
 * adaptive resizing via onAppWidgetOptionsChanged, and immediate manual refresh.
 */
abstract class BaseDataFlowWidgetProvider(private val kind: WidgetKind) : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        executor.execute {
            DataFlowWidgetHub.syncBackgroundJob(context)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        executor.execute {
            try {
                for (id in appWidgetIds) {
                    val cfg = WidgetPrefs.load(context, id, kind)
                    if (cfg.kind != kind) WidgetPrefs.save(context, cfg.copy(kind = kind))
                    val snap = WidgetDataLoader.load(context, cfg)
                    val opts = appWidgetManager.getAppWidgetOptions(id)
                    appWidgetManager.updateAppWidget(id, WidgetRenderer.buildRemoteViews(context, cfg, snap, opts))
                }
                DataFlowWidgetHub.syncBackgroundJob(context)
            } catch (_: Throwable) {
            } finally {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val pending = goAsync()
        executor.execute {
            try {
                val cfg = WidgetPrefs.load(context, appWidgetId, kind)
                val snap = WidgetDataLoader.load(context, cfg)
                appWidgetManager.updateAppWidget(
                    appWidgetId,
                    WidgetRenderer.buildRemoteViews(context, cfg, snap, newOptions)
                )
            } catch (_: Throwable) {
            } finally {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        for (id in appWidgetIds) WidgetPrefs.delete(context, id)
        executor.execute {
            try { DataFlowWidgetHub.syncBackgroundJob(context) } catch (_: Throwable) {}
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        executor.execute {
            try { DataFlowWidgetHub.syncBackgroundJob(context) } catch (_: Throwable) {}
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == DataFlowWidgetHub.ACTION_REFRESH_WIDGET) {
            if (intent.getStringExtra("nonce") != P.internalNonce(context)) return
            val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            val pending = goAsync()
            executor.execute {
                try {
                    val u = Eng.live(context)
                    Eng.updateOngoingNotification(context, u)
                    if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        DataFlowWidgetHub.refreshSingleWidget(context, widgetId, kind)
                    } else {
                        DataFlowWidgetHub.refreshAllWidgets(context, u)
                    }
                } catch (_: Throwable) {
                } finally {
                    try { pending.finish() } catch (_: Throwable) {}
                }
            }
        }
    }

    companion object {
        private val executor = Executors.newSingleThreadExecutor()
    }
}

class DashboardWidgetProvider : BaseDataFlowWidgetProvider(WidgetKind.DASHBOARD)

class CompactWidgetProvider : BaseDataFlowWidgetProvider(WidgetKind.COMPACT)

class DailyStatsWidgetProvider : BaseDataFlowWidgetProvider(WidgetKind.DAILY_STATS)

/** Battery-efficient JobScheduler service enforcing Android background execution limits. */
class WidgetRefreshJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            try {
                Eng.tick(applicationContext)
            } catch (_: Throwable) {
            } finally {
                try { jobFinished(params, false) } catch (_: Throwable) {}
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}

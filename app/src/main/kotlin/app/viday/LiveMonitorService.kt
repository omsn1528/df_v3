package app.viday

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Lightweight ForegroundService for the Live Status Notification.
 * Uses cached display signatures and zero bitmap allocations to minimize RAM/CPU usage,
 * and pauses polling automatically while the screen is off.
 */
class LiveMonitorService : Service() {

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var screenReceiverRegistered = false

    @Volatile
    private var baselineUsage: Usage? = null

    private var baselineRxCounter: Long = -1L
    private var baselineTxCounter: Long = -1L
    private var lastFullSyncElapsedMs: Long = 0L
    private var lastWidgetSyncElapsedMs: Long = 0L
    private var lastNotifSig: String = ""

    private val tickRunnable = Runnable { runTick(forceBaseline = false) }
    private val forceTickRunnable = Runnable { runTick(forceBaseline = true) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    scheduleTick(delayMs = 0L, forceBaseline = true)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    workerHandler?.removeCallbacks(tickRunnable)
                    workerHandler?.removeCallbacks(forceTickRunnable)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        val thread = HandlerThread("DataFlowLiveNotif").apply { start() }
        workerThread = thread
        workerHandler = Handler(thread.looper)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        } catch (_: Exception) {
            screenReceiverRegistered = false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val startedFg = startAsForegroundNow()
        if (!startedFg || !P.isOngoingActive(this) || !Eng.canNotify(this)) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Throwable) {
            }
            stopSelf()
            return START_NOT_STICKY
        }
        scheduleTick(delayMs = 0L, forceBaseline = true)
        return START_STICKY
    }

    private fun startAsForegroundNow(): Boolean {
        return try {
            val notif = try {
                val now = System.currentTimeMillis()
                val initialUsage = baselineUsage ?: Usage(
                    Cycle.containing(this, now), 0L, 0L, 0, 0, 0L, emptyList(), true, now
                )
                lastNotifSig = Eng.ongoingDisplaySignature(this, initialUsage)
                Eng.buildOngoingNotification(this, initialUsage)
            } catch (_: Throwable) {
                Eng.ensureChannel(this)
                androidx.core.app.NotificationCompat.Builder(this, "ongoing")
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("DataFlow")
                    .setOngoing(true)
                    .build()
            }
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(Eng.ONGOING_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(Eng.ONGOING_ID, notif)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun scheduleTick(delayMs: Long, forceBaseline: Boolean) {
        val h = workerHandler ?: return
        h.removeCallbacks(tickRunnable)
        h.removeCallbacks(forceTickRunnable)
        val r = if (forceBaseline) forceTickRunnable else tickRunnable
        if (delayMs <= 0L) h.post(r) else h.postDelayed(r, delayMs)
    }

    private fun isScreenInteractive(): Boolean {
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isInteractive ?: true
        } catch (_: Exception) {
            true
        }
    }

    private fun runTick(forceBaseline: Boolean) {
        try {
            val nowWall = System.currentTimeMillis()
            if (!P.isOngoingActive(this, nowWall) || !Eng.canNotify(this)) {
                stopSelf()
                return
            }

            val nowElapsed = SystemClock.elapsedRealtime()
            val curBase = baselineUsage
            val curWin = curBase?.win
            val currentWin = Cycle.containing(this, nowWall)
            val windowChanged = (curWin?.s != currentWin?.s) ||
                (curWin != null && nowWall >= curWin.e)

            // If a cycle reset cleared auto-ongoing status, shut down cleanly
            if (windowChanged && curWin != null) {
                P.evaluateAutoOngoing(this, currentWin, 0)
                if (!P.isOngoingActive(this, nowWall)) {
                    stopSelf()
                    return
                }
            }

            val needBaseline = forceBaseline ||
                curBase == null ||
                windowChanged ||
                (nowElapsed - lastFullSyncElapsedMs >= BASELINE_SYNC_INTERVAL_MS)

            if (needBaseline) {
                val preRx = TrafficStats.getMobileRxBytes()
                val preTx = TrafficStats.getMobileTxBytes()
                val fresh = Eng.live(this)
                Eng.checkAlerts(this, fresh)
                if (!P.isOngoingActive(this, nowWall)) {
                    stopSelf()
                    return
                }
                baselineUsage = fresh
                baselineRxCounter = preRx
                baselineTxCounter = preTx
                lastFullSyncElapsedMs = nowElapsed

                if (forceBaseline || nowElapsed - lastWidgetSyncElapsedMs >= BASELINE_SYNC_INTERVAL_MS) {
                    DataFlowWidgetHub.refreshAllWidgets(this, fresh)
                    lastWidgetSyncElapsedMs = nowElapsed
                }
            }

            val curRx = TrafficStats.getMobileRxBytes()
            val curTx = TrafficStats.getMobileTxBytes()

            val base = baselineUsage
            val displayUsage = if (base != null && base.win != null &&
                nowWall in base.win.s until base.win.e &&
                baselineRxCounter >= 0L && baselineTxCounter >= 0L &&
                curRx >= baselineRxCounter && curTx >= baselineTxCounter
            ) {
                Usage(
                    base.win,
                    base.rx + (curRx - baselineRxCounter),
                    base.tx + (curTx - baselineTxCounter),
                    base.src,
                    base.flags,
                    base.unc,
                    base.apps,
                    base.ok,
                    nowWall
                )
            } else {
                base
            }

            if (displayUsage != null) {
                val sig = Eng.ongoingDisplaySignature(this, displayUsage)
                if (sig != lastNotifSig) {
                    Eng.updateOngoingNotification(this, displayUsage)
                    lastNotifSig = sig
                }
            }

            if (isScreenInteractive()) {
                scheduleTick(delayMs = FAST_POLL_INTERVAL_MS, forceBaseline = false)
            }
        } catch (_: Throwable) {
            if (isScreenInteractive()) {
                scheduleTick(delayMs = FAST_POLL_INTERVAL_MS, forceBaseline = false)
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
            screenReceiverRegistered = false
        }
        if (!P.isOngoingActive(this) || !Eng.canNotify(this)) {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(Eng.ONGOING_ID)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    companion object {
        private const val FAST_POLL_INTERVAL_MS = 2_500L
        private const val BASELINE_SYNC_INTERVAL_MS = 20_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun sync(c: Context) {
            val appCtx = c.applicationContext
            val want = try {
                P.isOngoingActive(appCtx) && Eng.canNotify(appCtx)
            } catch (_: Throwable) {
                false
            }
            val intent = Intent(appCtx, LiveMonitorService::class.java)
            if (want) {
                try {
                    ContextCompat.startForegroundService(appCtx, intent)
                } catch (_: Throwable) {
                    try {
                        Eng.updateOngoingNotification(appCtx)
                    } catch (_: Throwable) {
                    }
                }
            } else {
                try {
                    appCtx.stopService(intent)
                } catch (_: Throwable) {
                }
                try {
                    val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.cancel(Eng.ONGOING_ID)
                } catch (_: Throwable) {
                }
            }
        }
    }
}

package app.viday

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Fires at window boundaries and periodic monitoring intervals. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        Thread {
            try {
                Eng.tick(context)
            } catch (_: Throwable) {
            } finally {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }.start()
    }
}

/** Restores alarms, live meter service, and cellular detection after reboot, app update or time change. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        Thread {
            try {
                Eng.tick(context)
                LiveMonitorService.sync(context)
                SmartMonitorController.sync(context)
            } catch (_: Throwable) {
            } finally {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }.start()
    }
}

/** Handles interactive "OK" learning feedback directly from Smart High Data Usage notifications. */
class SmartDetectReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Eng.ACTION_SMART_OK) return
        val expectedNonce = P.internalNonce(context)
        val incomingNonce = intent.getStringExtra("nonce")
        if (incomingNonce != expectedNonce) return

        val key = intent.getStringExtra("key") ?: return
        val rate = intent.getLongExtra("rate", 0L)
        val dur = intent.getIntExtra("dur", 4)
        val notifId = intent.getIntExtra("notif_id", -1)

        val pending = goAsync()
        Thread {
            try {
                SmartUsageStore.recordOkFeedback(context, key, rate, dur)
                SmartMonitorController.refreshBaselinesFromDisk()
                if (notifId > 0) {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.cancel(notifId)
                }
            } catch (_: Throwable) {
            } finally {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }.start()
    }
}

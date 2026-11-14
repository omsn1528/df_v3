package app.viday

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Fires at window boundaries, alert intervals, or when the user taps Refresh in the ongoing notification. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        Thread {
            try {
                Eng.tick(context)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** Restores alarms and takes a fresh snapshot after reboot, app update or clock/time-zone change. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        Thread {
            try {
                Eng.tick(context)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

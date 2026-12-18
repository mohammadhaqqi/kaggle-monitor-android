package app.kagglemonitor

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps the checks running with the screen off. A foreground service is the one way Android lets an app
 * check on an exact schedule; its notification can be hidden from the lock screen in the system settings.
 */
class MonitorService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val listener = Runnable { refresh() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Engine.init(this)
        Engine.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = Notifier.serviceNotification(this, Engine.serviceText())
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
        Engine.start()
        manageWakeLock()
        return START_STICKY
    }

    /** Update the permanent notification and the wake lock when something changed. */
    private fun refresh() {
        getSystemService(android.app.NotificationManager::class.java)
            .notify(1, Notifier.serviceNotification(this, Engine.serviceText()))
        manageWakeLock()
    }

    @Suppress("WakelockTimeout")
    private fun manageWakeLock() {
        val held = wakeLock?.isHeld == true
        if (Engine.settings.exact && !held) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KaggleMonitor:checks")
                .apply {
                    setReferenceCounted(false)
                    acquire()
                }
        } else if (!Engine.settings.exact && held) {
            wakeLock?.release()
        }
    }

    override fun onDestroy() {
        Engine.removeListener(listener)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }
}

/** After the phone restarts: start checking again (only if the user turned that on). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Engine.init(context)
        if (Engine.settings.boot) Engine.syncService(context)
    }
}

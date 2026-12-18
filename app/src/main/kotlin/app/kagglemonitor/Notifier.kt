package app.kagglemonitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build

object Notifier {
    const val CH_EVENTS = "events"
    const val CH_SERVICE = "service"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_EVENTS, "Notebook events", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "A notebook started running, was queued, finished or stopped"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "Monitoring", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while the app keeps checking your accounts"
                setShowBadge(false)
            }
        )
    }

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun tint(kind: String): Int = when (kind) {
        "start" -> Color.parseColor("#3DDC84")
        "queue" -> Color.parseColor("#FF9F43")
        "ok" -> Color.parseColor("#6AA2FF")
        else -> Color.parseColor("#FF7070")
    }

    /** One notification per event. Tapping it opens the notebook on Kaggle. */
    fun post(ctx: Context, ev: Event) {
        if (!canPost(ctx)) return
        val id = (ev.at xor ev.url.hashCode().toLong()).toInt()
        val open = PendingIntent.getActivity(
            ctx, id, Intent(Intent.ACTION_VIEW, Uri.parse(ev.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(ctx, CH_EVENTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ev.title)
            .setContentText(ev.body)
            .setColor(tint(ev.kind))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    /** The permanent notification of the background service. */
    fun serviceNotification(ctx: Context, text: String): Notification {
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(ctx, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Kaggle Monitor")
            .setContentText(text)
            .setColor(Color.parseColor("#20BEFF"))
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }
}

package com.vitharshan.jarvis.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.vitharshan.jarvis.R
import com.vitharshan.jarvis.ui.MainActivity

object Notifier {
    const val CH_SERVICE = "jarvis_service"
    const val CH_ALERTS = "jarvis_alerts"
    const val CH_REMINDERS = "jarvis_reminders"
    const val SERVICE_ID = 1001

    private var nextId = 2000

    fun createChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "Jarvis standing by", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Jarvis listens for \"Hey Jarvis\""
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Jarvis alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Weather, battery and other heads-ups"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_REMINDERS, "Jarvis reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminders you asked Jarvis to set"
                enableVibration(true)
            }
        )
    }

    fun openAppIntent(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    /** Posts an alert. These also appear on the Galaxy Watch automatically. */
    fun alert(ctx: Context, title: String, text: String, channel: String = CH_ALERTS, tap: PendingIntent? = null) {
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (channel == CH_REMINDERS) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_STATUS)
            .setColor(0xFF2FE6FF.toInt())
            .setAutoCancel(true)
            .setContentIntent(tap ?: openAppIntent(ctx))
            .build()
        post(ctx, nextId++, n)
    }

    fun post(ctx: Context, id: Int, n: Notification) {
        try {
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (e: SecurityException) {
            // Notifications permission not granted yet
        }
    }
}

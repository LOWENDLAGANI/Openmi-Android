package com.minetallest.openmi.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.minetallest.openmi.OpenmiActivity
import com.minetallest.openmi.R

/** Posts Android system notifications for incoming admin global & direct alerts. */
object OpenmiNotifications {
    private const val CHANNEL_ID = "openmi_alerts_channel"
    private const val CHANNEL_NAME = "Openmi Alerts"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Announcements and direct notifications from Openmi"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun show(context: Context, item: AppNotification) {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val tapIntent = if (item.actionUrl.startsWith("https://") || item.actionUrl.startsWith("http://")) {
            Intent(Intent.ACTION_VIEW, Uri.parse(item.actionUrl)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        } else {
            Intent(context, OpenmiActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        }

        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(context, item.id.hashCode(), tapIntent, piFlags)

        val priority = when (item.severity) {
            "critical" -> NotificationCompat.PRIORITY_MAX
            "warning" -> NotificationCompat.PRIORITY_HIGH
            else -> NotificationCompat.PRIORITY_DEFAULT
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_openmi)
            .setContentTitle(item.title)
            .setContentText(item.body.ifBlank { if (item.isGlobal) "Openmi Broadcast" else "Direct message from Openmi" })
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(item.body.ifBlank { item.title }),
            )
            .setPriority(priority)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching { nm.notify(item.id.hashCode(), notif) }
    }
}

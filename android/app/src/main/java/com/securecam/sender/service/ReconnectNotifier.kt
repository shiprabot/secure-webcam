package com.securecam.sender.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.securecam.sender.MainActivity
import com.securecam.sender.R

/**
 * Android does not let an app open the camera from the background (e.g. straight after boot), so when
 * a background start is refused we leave a one-tap notification that opens the app and reconnects.
 */
object ReconnectNotifier {
    private const val CHANNEL = "reconnect"
    private const val NOTIF_ID = 43

    /** @param pairAvailable true when a last paired PC is stored and a tap will reconnect to it. */
    fun show(ctx: Context, pairAvailable: Boolean) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Reconnect prompts", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            ctx, 2,
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_RECONNECT, pairAvailable),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (pairAvailable) "Reconnect to your PC" else "SecureCam is ready")
            .setContentText(
                if (pairAvailable) "Tap to resume streaming your camera."
                else "Tap to open SecureCam and pair with your PC.",
            )
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        nm.notify(NOTIF_ID, n)
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
    }
}

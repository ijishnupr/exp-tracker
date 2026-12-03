package io.github.ijishnupr.exptracker

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Queues incoming bank SMS while auto-add is on. The page turns them into
 *  entries as soon as the app is open; if it is not, a notification says so. */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!SmsStore.autoAdd(ctx)) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return

        var queued = 0
        var lastBody = ""
        // A long SMS arrives as several parts from the same sender.
        parts.groupBy { it.originatingAddress ?: "" }.forEach { (address, msgs) ->
            val body = msgs.joinToString("") { it.messageBody ?: "" }
            if (SmsStore.looksLikeTransaction(address, body)) {
                SmsStore.enqueue(ctx, address, body, msgs.first().timestampMillis)
                queued++
                lastBody = body
            }
        }
        if (queued == 0) return

        val activity = MainActivity.foreground
        if (activity != null) activity.bridge.emit("sms") else notify(ctx, lastBody)
    }

    @SuppressLint("MissingPermission") // checked on the first lines
    private fun notify(ctx: Context, body: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.sms_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pending = SmsStore.pending(ctx).length()
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (pending == 1) "New transaction from SMS" else "$pending transactions from SMS")
            .setContentText("Open Expenses to add ${if (pending == 1) "it" else "them"}")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, n)
    }

    companion object {
        const val CHANNEL = "sms"
        const val NOTIFICATION_ID = 1
    }
}

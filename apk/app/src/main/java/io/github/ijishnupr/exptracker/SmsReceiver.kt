package io.github.ijishnupr.exptracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/** Queues incoming bank SMS while auto-add is on, and starts the background
 *  sync that turns them into entries (SmsSyncWorker). */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!SmsStore.autoAdd(ctx)) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return

        var queued = false
        // A long SMS arrives as several parts from the same sender.
        parts.groupBy { it.originatingAddress ?: "" }.forEach { (address, msgs) ->
            val body = msgs.joinToString("") { it.messageBody ?: "" }
            if (SmsStore.looksLikeTransaction(address, body)) {
                SmsStore.enqueue(ctx, address, body, msgs.first().timestampMillis)
                queued = true
            }
        }
        if (queued) SmsSyncWorker.schedule(ctx)
    }
}

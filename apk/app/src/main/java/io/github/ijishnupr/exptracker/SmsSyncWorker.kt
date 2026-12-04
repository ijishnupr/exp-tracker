package io.github.ijishnupr.exptracker

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Turns queued bank SMS into entries, with or without the app open. Runs as
 * soon as there is a connection; offline, Android runs it when one returns.
 */
class SmsSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val queue = SmsStore.pending(ctx)
        if (queue.length() == 0) return Result.success()

        val cfg = SyncConfig.load(ctx)
        if (cfg == null) {
            notify(ctx, "Open Expenses to add your SMS transactions", "Sign in once in the app, and they will be added automatically from then on.")
            return Result.success()
        }

        val added = mutableListOf<SmsParser.Record>()
        val done = mutableSetOf<String>()
        try {
            for (i in 0 until queue.length()) {
                val item = queue.getJSONObject(i)
                val qid = item.optString("qid")
                val r = SmsParser.toRecord(
                    item.optString("address"), item.optString("body"), item.optLong("sentAt"),
                    cfg.categories, cfg.vendors,
                )
                if (r != null) {
                    FirestoreRest.create(ctx, cfg, r)
                    added += r
                }
                done += qid
            }
        } catch (e: FirestoreRest.SignedOut) {
            notify(ctx, "Open Expenses to add your SMS transactions", "Your sign-in needs refreshing.")
            return Result.success()
        } catch (e: IOException) {
            return Result.retry()
        } finally {
            SmsStore.ack(ctx, done)
            if (added.isNotEmpty()) report(ctx, cfg, added)
        }
        return Result.success()
    }

    private fun report(ctx: Context, cfg: SyncConfig, added: List<SmsParser.Record>) {
        SmsStore.addWritten(ctx, added.map { it.key })
        val page = MainActivity.foreground
        if (page != null) {
            page.bridge.emit(
                "smsAdded",
                JSONObject().put("ids", JSONArray(added.map { it.key })).put("note", added.last().note).put("count", added.size),
            )
            return
        }
        val label = { r: SmsParser.Record -> cfg.categories.firstOrNull { it.key == r.category }?.label ?: r.category }
        val line = { r: SmsParser.Record ->
            "${if (r.type == "income") "+" else "−"}${fmt(r.amount)} · ${r.note} (${label(r)})"
        }
        if (added.size == 1) {
            val r = added[0]
            notify(ctx, if (r.type == "income") "Income added from SMS" else "Expense added from SMS", line(r))
        } else {
            notify(ctx, "${added.size} transactions added from SMS", added.joinToString("\n") { line(it) })
        }
    }

    private fun fmt(n: Double) = if (n % 1.0 == 0.0) "%,.0f".format(n) else "%,.2f".format(n)

    companion object {
        private const val WORK = "sms-sync"
        const val CHANNEL = "sms"

        fun schedule(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<SmsSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }

        @SuppressLint("MissingPermission") // checked on the first lines
        fun notify(ctx: Context, title: String, text: String) {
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
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text.lineSequence().first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(ctx).notify((System.currentTimeMillis() % 100000).toInt(), n)
        }
    }
}

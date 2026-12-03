package io.github.ijishnupr.exptracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Bank SMS waiting to be turned into entries by the page, plus the auto-add
 * switch. The page does the real parsing (src/lib/smsParse.js), so it can be
 * improved with a web deploy; this side only keeps obvious non-transactions,
 * such as OTPs and personal messages, out of the queue.
 */
object SmsStore {
    private const val PREFS = "sms"
    private const val QUEUE = "queue"
    private const val AUTO_ADD = "autoAdd"
    private const val MAX_QUEUED = 300

    private val MONEY = Regex("(?i)(rs\\.?|inr|₹)\\s*[0-9]")
    private val VERB = Regex("(?i)debit|credit|spent|paid|sent|withdr|received|purchase|deducted|txn|transferred")
    private val NOISE = Regex("(?i)\\botp\\b|one.time password|verification code")

    /** Banks send from alphanumeric sender ids (VM-HDFCBK); a plain phone
     *  number is a person, never a bank alert. */
    fun looksLikeTransaction(address: String, body: String): Boolean =
        address.any { it.isLetter() } &&
            MONEY.containsMatchIn(body) &&
            VERB.containsMatchIn(body) &&
            !NOISE.containsMatchIn(body)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun autoAdd(ctx: Context) = prefs(ctx).getBoolean(AUTO_ADD, false)

    fun setAutoAdd(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(AUTO_ADD, on).apply()
    }

    @Synchronized
    fun enqueue(ctx: Context, address: String, body: String, sentAt: Long) {
        val queue = pending(ctx)
        queue.put(
            JSONObject()
                .put("qid", UUID.randomUUID().toString())
                .put("address", address)
                .put("body", body)
                .put("sentAt", sentAt),
        )
        val trimmed = JSONArray()
        val start = maxOf(0, queue.length() - MAX_QUEUED)
        for (i in start until queue.length()) trimmed.put(queue.get(i))
        prefs(ctx).edit().putString(QUEUE, trimmed.toString()).commit()
    }

    @Synchronized
    fun pending(ctx: Context): JSONArray =
        try {
            JSONArray(prefs(ctx).getString(QUEUE, "[]"))
        } catch (e: Exception) {
            JSONArray()
        }

    @Synchronized
    fun ack(ctx: Context, qids: Set<String>) {
        val queue = pending(ctx)
        val left = JSONArray()
        for (i in 0 until queue.length()) {
            val item = queue.getJSONObject(i)
            if (item.optString("qid") !in qids) left.put(item)
        }
        prefs(ctx).edit().putString(QUEUE, left.toString()).commit()
    }
}

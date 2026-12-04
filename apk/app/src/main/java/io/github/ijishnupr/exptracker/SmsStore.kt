package io.github.ijishnupr.exptracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Bank SMS waiting for SmsSyncWorker to turn them into entries, the auto-add
 * switch, and the ids of entries written in the background (so the page can
 * tell its inbox scan not to offer them again).
 */
object SmsStore {
    private const val PREFS = "sms"
    private const val QUEUE = "queue"
    private const val AUTO_ADD = "autoAdd"
    private const val MAX_QUEUED = 300

    private const val WRITTEN = "written"

    /** Banks send from alphanumeric sender ids (VM-HDFCBK); a plain phone
     *  number is a person, never a bank alert. */
    fun looksLikeTransaction(address: String, body: String): Boolean =
        address.any { it.isLetter() } && SmsParser.parse(body) != null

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

    @Synchronized
    fun addWritten(ctx: Context, keys: List<String>) {
        val all = JSONArray(prefs(ctx).getString(WRITTEN, "[]"))
        keys.forEach { all.put(it) }
        prefs(ctx).edit().putString(WRITTEN, all.toString()).commit()
    }

    /** Ids written in the background since the page last asked. */
    @Synchronized
    fun takeWritten(ctx: Context): JSONArray {
        val all = JSONArray(prefs(ctx).getString(WRITTEN, "[]"))
        prefs(ctx).edit().remove(WRITTEN).commit()
        return all
    }
}

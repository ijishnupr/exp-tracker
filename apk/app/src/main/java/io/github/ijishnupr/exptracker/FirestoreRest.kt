package io.github.ijishnupr.exptracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/**
 * Writes SMS entries straight to Firestore over its REST API, signed in as the
 * user, so they land with the app closed. The same security rules apply as for
 * the web app.
 */
object FirestoreRest {

    /** The saved session no longer works: the user must open the app. */
    class SignedOut(message: String) : Exception(message)

    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedUntil = 0L

    private fun idToken(ctx: Context, cfg: SyncConfig): String {
        cachedToken?.let { if (System.currentTimeMillis() < cachedUntil) return it }
        val body = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(cfg.refreshToken, "UTF-8")
        val (code, text) = request(
            "https://securetoken.googleapis.com/v1/token?key=${cfg.apiKey}",
            "POST", "application/x-www-form-urlencoded", body, null,
        )
        if (code == 400 || code == 401 || code == 403) throw SignedOut("Session expired ($code)")
        if (code !in 200..299) throw IOException("Token refresh failed: $code")
        val json = JSONObject(text)
        json.optString("refresh_token").takeIf { it.isNotEmpty() && it != cfg.refreshToken }
            ?.let { SyncConfig.updateRefreshToken(ctx, it) }
        val token = json.getString("id_token")
        cachedToken = token
        cachedUntil = System.currentTimeMillis() + (json.optLong("expires_in", 3600) - 300) * 1000
        return token
    }

    /**
     * Creates the entry if it does not exist yet. An entry with this id that
     * is already there (added before, or by the page) is left as it is, so a
     * category the user changed is never overwritten.
     */
    fun create(ctx: Context, cfg: SyncConfig, r: SmsParser.Record) {
        val db = "projects/${cfg.projectId}/databases/(default)"
        val fields = JSONObject()
            .put("amount", JSONObject().put("doubleValue", r.amount))
            .put("type", JSONObject().put("stringValue", r.type))
            .put("category", JSONObject().put("stringValue", r.category))
            .put("note", JSONObject().put("stringValue", r.note))
            .put("merchant", JSONObject().put("stringValue", r.merchant))
            .put("source", JSONObject().put("stringValue", "sms"))
            .put("date", JSONObject().put("timestampValue", Instant.ofEpochMilli(r.sentAt).toString()))
        val write = JSONObject()
            .put("update", JSONObject().put("name", "$db/documents/users/${cfg.uid}/expenses/${r.key}").put("fields", fields))
            .put("updateTransforms", JSONArray().put(JSONObject().put("fieldPath", "createdAt").put("setToServerValue", "REQUEST_TIME")))
            .put("currentDocument", JSONObject().put("exists", false))
        val payload = JSONObject().put("writes", JSONArray().put(write)).toString()

        val (code, text) = request(
            "https://firestore.googleapis.com/v1/$db/documents:commit",
            "POST", "application/json", payload, idToken(ctx, cfg),
        )
        when {
            code in 200..299 -> Unit
            // Already there: precondition "exists: false" failed.
            code == 409 || text.contains("FAILED_PRECONDITION") || text.contains("ALREADY_EXISTS") -> Unit
            code == 401 || code == 403 -> {
                cachedToken = null
                throw SignedOut("Firestore refused the write ($code)")
            }
            else -> throw IOException("Firestore write failed: $code $text")
        }
    }

    private fun request(url: String, method: String, type: String, body: String, bearer: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.doOutput = true
            c.setRequestProperty("Content-Type", type)
            bearer?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally {
            c.disconnect()
        }
    }
}

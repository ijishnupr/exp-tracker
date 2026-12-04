package io.github.ijishnupr.exptracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the background SMS sync needs to write entries with the app closed:
 * the signed-in user's Firebase session, their categories, and the category
 * each vendor was last filed under. The page sends a fresh copy whenever it
 * is open (src/components/SmsAutoAdd.jsx); signing out clears it.
 *
 * Stored in the app's private storage, which no other app can read.
 */
data class SyncConfig(
    val apiKey: String,
    val projectId: String,
    val uid: String,
    val refreshToken: String,
    val categories: List<SmsParser.Category>,
    val vendors: Map<String, String>,
) {
    companion object {
        private const val PREFS = "sync"
        private const val KEY = "config"

        fun fromJson(o: JSONObject): SyncConfig? {
            val cats = o.optJSONArray("categories") ?: JSONArray()
            val vend = o.optJSONObject("vendors") ?: JSONObject()
            val c = SyncConfig(
                apiKey = o.optString("apiKey"),
                projectId = o.optString("projectId"),
                uid = o.optString("uid"),
                refreshToken = o.optString("refreshToken"),
                categories = (0 until cats.length()).map {
                    val c = cats.getJSONObject(it)
                    SmsParser.Category(c.optString("key"), c.optString("type"), c.optString("label"))
                },
                vendors = vend.keys().asSequence().associateWith { vend.optString(it) },
            )
            return c.takeIf { it.apiKey.isNotEmpty() && it.projectId.isNotEmpty() && it.uid.isNotEmpty() && it.refreshToken.isNotEmpty() }
        }

        fun load(ctx: Context): SyncConfig? = try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
                ?.let { fromJson(JSONObject(it)) }
        } catch (e: Exception) {
            null
        }

        fun save(ctx: Context, json: JSONObject) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.toString()).commit()
        }

        /** Firebase may hand out a new refresh token; keep the latest. */
        fun updateRefreshToken(ctx: Context, token: String) {
            val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return
            save(ctx, JSONObject(raw).put("refreshToken", token))
        }

        fun clear(ctx: Context) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}

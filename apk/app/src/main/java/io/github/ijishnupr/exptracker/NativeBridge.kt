package io.github.ijishnupr.exptracker

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.util.Base64
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The page's `window.ExpAndroid` (src/lib/native.js). Requests arrive as JSON
 * with an `id` and are answered with `{ id, ok, result | error, code }`;
 * events go out as `{ event }`.
 */
class NativeBridge(private val activity: MainActivity) : WebViewCompat.WebMessageListener {

    private companion object {
        // The only file the page saves is the Excel export.
        const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    }

    private var reply: JavaScriptReplyProxy? = null
    private val credentials = CredentialManager.create(activity)

    // Results that come back through activity-result callbacks.
    private var permissionReply: String? = null
    private var saveReply: String? = null
    private var saveBytes: ByteArray? = null

    private val requestPermissions =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val id = permissionReply ?: return@registerForActivityResult
            permissionReply = null
            ok(id, JSONObject().put("granted", hasSmsPermission()))
        }

    private val createDocument =
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument(XLSX)) { uri ->
            val id = saveReply ?: return@registerForActivityResult
            val bytes = saveBytes
            saveReply = null
            saveBytes = null
            if (uri == null || bytes == null) {
                ok(id, JSONObject().put("saved", false))
                return@registerForActivityResult
            }
            activity.lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) { write(uri, bytes) }
                    ok(id, JSONObject().put("saved", true))
                } catch (e: Exception) {
                    fail(id, "Could not save the file: ${e.message}")
                }
            }
        }

    override fun onPostMessage(
        view: WebView,
        message: WebMessageCompat,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy,
    ) {
        if (!isMainFrame) return
        reply = replyProxy
        val msg = try {
            JSONObject(message.data ?: return)
        } catch (e: Exception) {
            return
        }
        val id = msg.optString("id")
        when (msg.optString("type")) {
            "signIn" -> signIn(id)
            "signOut" -> activity.lifecycleScope.launch {
                try {
                    credentials.clearCredentialState(ClearCredentialStateRequest())
                } catch (e: Exception) {
                    // Nothing cached to clear.
                }
            }
            "systemBars" -> try {
                activity.setSystemBars(Color.parseColor(msg.optString("color", "#000000")), msg.optBoolean("light"))
            } catch (e: IllegalArgumentException) {
                // Bad colour string: leave the bars as they are.
            }
            "smsState" -> ok(id, smsState())
            "smsRequestPermission" -> requestSmsPermission(id)
            "smsSetAutoAdd" -> {
                SmsStore.setAutoAdd(activity, msg.optBoolean("on") && hasSmsPermission())
                ok(id, smsState())
            }
            "smsPending" -> ok(id, JSONObject().put("items", SmsStore.pending(activity)))
            "smsAck" -> {
                val ids = msg.optJSONArray("ids") ?: JSONArray()
                SmsStore.ack(activity, (0 until ids.length()).map { ids.getString(it) }.toSet())
                ok(id, JSONObject())
            }
            "smsScanInbox" -> scanInbox(id, msg.optLong("since"))
            "saveFile" -> saveFile(id, msg)
            else -> if (id.isNotEmpty()) fail(id, "Unknown request")
        }
    }

    /** Tells the page something happened ('sms', 'resume'). Only works once
     *  the page has sent its first message; until then it pulls on load. */
    fun emit(event: String) {
        send(JSONObject().put("event", event))
    }

    // --- Google sign-in -----------------------------------------------------

    private fun signIn(id: String) {
        val clientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
        if (clientId.isBlank()) {
            fail(id, "This build has no Google client id. Set GOOGLE_WEB_CLIENT_ID and rebuild (see apk/README.md).")
            return
        }
        activity.lifecycleScope.launch {
            try {
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(GetSignInWithGoogleOption.Builder(clientId).build())
                    .build()
                val credential = credentials.getCredential(activity, request).credential
                if (credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
                    ok(id, JSONObject().put("idToken", token))
                } else {
                    fail(id, "Google returned an unexpected credential.")
                }
            } catch (e: GetCredentialCancellationException) {
                // Also thrown, after an account is picked, when Google rejects
                // this build ("[16] Account reauth failed"): pass the text on.
                fail(id, e.message ?: "Cancelled", "cancelled")
            } catch (e: GetCredentialException) {
                fail(id, e.message ?: "Google sign-in failed.")
            }
        }
    }

    // --- SMS ----------------------------------------------------------------

    private fun hasSmsPermission() =
        listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS).all {
            ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun smsState() = JSONObject()
        .put("permission", hasSmsPermission())
        .put("autoAdd", SmsStore.autoAdd(activity) && hasSmsPermission())

    private fun requestSmsPermission(id: String) {
        if (hasSmsPermission()) {
            ok(id, JSONObject().put("granted", true))
            return
        }
        permissionReply = id
        val perms = mutableListOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions.launch(perms.toTypedArray())
    }

    private fun scanInbox(id: String, since: Long) {
        if (!hasSmsPermission()) {
            fail(id, "SMS permission is off.")
            return
        }
        activity.lifecycleScope.launch {
            try {
                val items = withContext(Dispatchers.IO) { readInbox(since) }
                ok(id, JSONObject().put("items", items))
            } catch (e: Exception) {
                fail(id, "Could not read SMS: ${e.message}")
            }
        }
    }

    private fun readInbox(since: Long): JSONArray {
        val out = JSONArray()
        val cols = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.DATE_SENT)
        activity.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, cols,
            "${Telephony.Sms.DATE} >= ?", arrayOf(since.toString()),
            "${Telephony.Sms.DATE} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.length() < 5000) {
                val address = c.getString(0) ?: continue
                val body = c.getString(1) ?: continue
                if (!SmsStore.looksLikeTransaction(address, body)) continue
                val sent = c.getLong(3).takeIf { it > 0 } ?: c.getLong(2)
                out.put(JSONObject().put("address", address).put("body", body).put("sentAt", sent))
            }
        }
        return out
    }

    // --- Files --------------------------------------------------------------

    private fun saveFile(id: String, msg: JSONObject) {
        try {
            saveBytes = Base64.decode(msg.getString("base64"), Base64.DEFAULT)
        } catch (e: Exception) {
            fail(id, "Bad file data.")
            return
        }
        saveReply = id
        createDocument.launch(msg.optString("name", "export.xlsx"))
    }

    private fun write(uri: Uri, bytes: ByteArray) {
        activity.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
            ?: error("no output stream")
    }

    // --- Replies ------------------------------------------------------------

    private fun ok(id: String, result: JSONObject) {
        if (id.isNotEmpty()) send(JSONObject().put("id", id).put("ok", true).put("result", result))
    }

    private fun fail(id: String, error: String, code: String = "error") {
        if (id.isNotEmpty()) send(JSONObject().put("id", id).put("ok", false).put("error", error).put("code", code))
    }

    private fun send(json: JSONObject) {
        val proxy = reply ?: return
        activity.runOnUiThread { proxy.postMessage(json.toString()) }
    }
}

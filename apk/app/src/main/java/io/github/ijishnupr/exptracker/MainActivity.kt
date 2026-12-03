package io.github.ijishnupr.exptracker

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * The whole app: a WebView on the deployed site (BuildConfig.APP_URL), so web
 * deploys reach the app without a new APK. Offline launches work through the
 * site's own service worker and Firestore cache, exactly as in Chrome.
 * Native-only features (Google sign-in, SMS, saving files, bar colours) are
 * reached through [NativeBridge].
 */
class MainActivity : ComponentActivity() {

    lateinit var webView: WebView
        private set
    lateinit var bridge: NativeBridge
        private set

    private var painted = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val pickFile =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
            fileCallback = null
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        // The system splash (icon on black) stands in for the page's own launch
        // logo, so hold it until the page has painted; index.html skips its
        // logo in the app. Never longer than 4 s, in case the page stalls.
        splash.setKeepOnScreenCondition { !painted }
        Handler(Looper.getMainLooper()).postDelayed({ painted = true }, 4000)

        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        webView = WebView(this)
        webView.setBackgroundColor(Color.BLACK)
        setContentView(webView)

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            // The page checks for this to recognise the app (index.html).
            userAgentString = "$userAgentString ExpTrackerAndroid/${BuildConfig.VERSION_NAME}"
        }
        // The site has its own dark theme; never let WebView invert it.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
        }

        bridge = NativeBridge(this)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            // Only pages from our own site get the bridge.
            WebViewCompat.addWebMessageListener(webView, "ExpAndroid", setOf(BuildConfig.APP_ORIGIN), bridge)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (inScope(url)) return false
                openExternally(url)
                return true
            }

            override fun onPageCommitVisible(view: WebView, url: String?) {
                painted = true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                painted = true
                view.loadDataWithBaseURL(null, offlinePage(), "text/html", "utf-8", null)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            // CSV import's <input type="file">.
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams,
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    pickFile.launch(params.createIntent())
                    true
                } catch (e: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Back walks the app's own history; at the start it leaves the
                // app running, so reopening is instant.
                if (webView.canGoBack()) webView.goBack() else moveTaskToBack(true)
            }
        })

        if (savedInstanceState == null) webView.loadUrl(BuildConfig.APP_URL)
        else webView.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        foreground = this
        webView.onResume()
        bridge.emit("resume")
    }

    override fun onPause() {
        if (foreground === this) foreground = null
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (foreground === this) foreground = null
        webView.destroy()
        super.onDestroy()
    }

    /** Pages of this app stay in the WebView; anything else opens in the
     *  browser or its own app. */
    private fun inScope(url: Uri): Boolean {
        val base = Uri.parse(BuildConfig.APP_URL)
        return url.scheme == base.scheme &&
            url.host == base.host &&
            url.port == base.port &&
            (url.path ?: "/").startsWith(base.path ?: "/")
    }

    private fun openExternally(url: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url))
        } catch (e: ActivityNotFoundException) {
            // Nothing can open it; stay put.
        }
    }

    fun setSystemBars(color: Int, light: Boolean) {
        @Suppress("DEPRECATION")
        window.statusBarColor = color
        @Suppress("DEPRECATION")
        window.navigationBarColor = color
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun offlinePage() = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>body{background:#000;color:#ddd;font:16px system-ui,sans-serif;display:flex;
        flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;
        text-align:center;padding:24px;box-sizing:border-box}a{margin-top:20px;color:#fff;
        background:#2a78d6;padding:12px 28px;border-radius:10px;text-decoration:none}</style></head>
        <body><p>Can't reach Expenses.<br>The first launch needs a connection; after that it works offline.</p>
        <a href="${BuildConfig.APP_URL}">Try again</a></body></html>
    """.trimIndent()

    companion object {
        /** The resumed activity, if any, so the SMS receiver can tell the page
         *  straight away instead of posting a notification. */
        @Volatile
        var foreground: MainActivity? = null
    }
}

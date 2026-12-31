// SPDX-License-Identifier: MIT
// Copyright (c) 2026 lyra XE1POC (dm32-web-cps-flasher, android/ MainActivity.kt)
// Copyright (c) 2026 The sm00Z Authors: the app's own pages, Back held during a transfer, transfers in the background, no network
// sm00Z for Android: the sm00Z editor's pages (in the APK's assets) in a WebView, with the phone's USB host standing in
// for Web Serial (SerialBridge) and the app saving what a page downloads (AppBridge).
package app.sm00z.cps

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Insets
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.IOException

private const val HOST = "appassets.androidplatform.net"
private const val START = "/phone/index.html"	// after the language's folder; English has none
private const val PICK_FILE = 1
private const val NOTIFY = 2

class MainActivity : Activity() {
    private lateinit var frame: FrameLayout
    private lateinit var web: PageView
    private lateinit var serial: SerialBridge
    private lateinit var app: AppBridge
    private val updates by lazy { Updates(this) { js("dispatchEvent(new Event('appupdate'))") } }
    private val home get() = "https://$HOST" + Language.now(this).let { if (it == "en") "" else "/$it" } + START
    private var pagesLost = 0
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    // What a page is doing with the radio now, null when it does nothing. Main thread only
    var busy: String? = null
        set(value) {
            field = value
            web.awake = value != null
            if (value != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            transfer()
        }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }
    fun restoreAnswer(yes: Boolean) = js("window.__restoreAnswer?.($yes)")
    fun orbitsAnswer(status: Int, text: String) = js("window.__orbitsAnswer?.($status, ${JSONObject.quote(text)})")

    // Light or dark: what the phone is set to, and the bars around the page in the page's own (its theme.js)
    fun night() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    fun bars(light: Boolean) = runOnUiThread {
        val color = getColor(if (light) R.color.chrome_light else R.color.chrome_dark)
        frame.setBackgroundColor(color)
        web.setBackgroundColor(color)
        if (Build.VERSION.SDK_INT >= 30) {
            val both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) both else 0, both)
        } else {
            @Suppress("DEPRECATION")
            run {
                val both = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                val now = window.decorView.systemUiVisibility
                window.decorView.systemUiVisibility = if (light) now or both else now and both.inv()
                window.statusBarColor = color
                window.navigationBarColor = color
            }
        }
    }
    // the page stays as it is (a transfer may be running): it is only told
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        js("window.__themeChanged?.()")
    }

    fun transferChanged() = runOnUiThread { transfer() }

    private fun transfer() {
        val what = busy
        if (what != null && serial.anyOpen) TransferService.start(this, what) else TransferService.stop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // debug builds: the page can be inspected from a computer (chrome://inspect over adb)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        frame = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.chrome)) }
        // edge to edge (targetSdk 35+): the frame keeps the page clear of the status and navigation bars and the keyboard
        // (a WebView ignores its own padding)
        if (Build.VERSION.SDK_INT >= 30) {
            @Suppress("DEPRECATION")	// the default from Android 15 on, needed before it
            window.setDecorFitsSystemWindows(false)
            frame.setOnApplyWindowInsetsListener { v, insets ->
                val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
                val b = insets.getInsets(types)
                v.setPadding(b.left, b.top, b.right, b.bottom)
                // The frame already reserves this space; WebView must not apply it a second time.
                WindowInsets.Builder(insets).setInsets(types, Insets.NONE).build()
            }
        }
        setContentView(frame)
        makePage()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && savedInstanceState == null)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFY)
        }
    }

    private fun makePage() {
        web = PageView(this)
        frame.addView(web)
        web.settings.apply {
            @Suppress("SetJavaScriptEnabled")
            javaScriptEnabled = true	// only the app's own pages are ever loaded (shouldOverrideUrlLoading)
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true	// the app may reach sm00Z's website for its updates (Updates.kt); the pages reach nothing
            mediaPlaybackRequiresUserGesture = false	// a recording plays once it has come from the radio, some time after the tap
        }
        // the page's process keeps its rank while the app is out of sight, or Android may end it in the middle of a backup
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        serial = SerialBridge(this, web)
        app = AppBridge(this, serial)
        web.addJavascriptInterface(serial, "AndroidSerial")
        web.addJavascriptInterface(app, "AndroidApp")
        web.addJavascriptInterface(updates, "AndroidUpdate")
        val site = SiteHandler(this)
        val loader = WebViewAssetLoader.Builder().setDomain(HOST)
            .addPathHandler("/saved/") { name -> app.openSaved(name)?.let { WebResourceResponse("application/octet-stream", null, it) } ?: notFound() }
            .addPathHandler("/", site).build()
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                loader.shouldInterceptRequest(request.url) ?: notFound()	// nothing comes from a network

            // the app's own pages stay here; any other link opens in the browser
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == HOST) {
                    if (site.has(request.url.path ?: "/")) return false
                    Toast.makeText(this@MainActivity, say(R.string.not_here), Toast.LENGTH_LONG).show()
                    return true
                }
                if (request.isForMainFrame) runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                // the page before it is gone, and with it whatever it was doing
                busy = null
                serial.closePorts()
                app.dropUnfinished()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                busy = null
                serial.closeAll()
                app.dropUnfinished()
                frame.removeView(web)
                web.destroy()
                if (++pagesLost > 3) {	// it won't run on this phone: end instead of trying for ever
                    finish()
                    return true
                }
                Toast.makeText(this@MainActivity, say(R.string.webview_gone), Toast.LENGTH_LONG).show()
                makePage()
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                // the pages' accept lists are file endings (.bin, .zip, .csv): any file, the page checks it
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(pick, PICK_FILE)
                    true
                } catch (_: Exception) {
                    fileCallback = null
                    false
                }
            }
        }
        web.loadUrl(home)
    }

    // Held while the radio is being used. A page goes back a step itself where it has one (sm00z/cps phoneui.js), then to
    // the start page; from there it leaves the app, which keeps its place
    private fun back() {
        when {
            busy != null -> Toast.makeText(this, say(R.string.busy_back), Toast.LENGTH_LONG).show()
            web.url?.let { Uri.parse(it).path?.endsWith(START) } != false -> moveTaskToBack(true)
            else -> web.evaluateJavascript("!!(window.__appBack && window.__appBack())") { if (it != "true" && busy == null) web.loadUrl(home) }
        }
    }

    // before Android 13; later ones call the callback registered in onCreate
    @Suppress("GestureBackNavigation")
    @Deprecated("API < 33")
    override fun onBackPressed() = back()

    @Deprecated("startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != PICK_FILE) return
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
        fileCallback = null
    }

    override fun onDestroy() {
        TransferService.stop()
        updates.close()
        serial.closeAll()
        app.dropUnfinished()
        if (web.parent != null) web.destroy()
        super.onDestroy()
    }
}

// A WebView slows a page's timers down once it is out of sight; not while the radio is being used
class PageView(context: Context) : WebView(context) {
    var awake = false
    init {
        setBackgroundColor(context.getColor(R.color.chrome))
    }
    override fun onWindowVisibilityChanged(visibility: Int) = super.onWindowVisibilityChanged(if (awake) View.VISIBLE else visibility)
}

private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), null)

// The pages from the APK's assets (assets/site/...): a folder path gets its index.html
private class SiteHandler(context: Context) : WebViewAssetLoader.PathHandler {
    private val assets = context.assets

    private fun tries(path: String): List<String> {
        val clean = path.trimStart('/')
        return if (clean.isEmpty() || clean.endsWith("/")) listOf(clean + "index.html") else listOf(clean, "$clean/index.html")
    }

    fun has(path: String) = tries(path).any { p -> try { assets.open("site/$p").close(); true } catch (_: IOException) { false } }

    override fun handle(path: String): WebResourceResponse {
        for (p in tries(path)) {
            try {
                val stream = assets.open("site/$p")
                val type = mime(p)
                return WebResourceResponse(type, if (type.startsWith("text/") || type.endsWith("json")) "utf-8" else null, stream)
            } catch (_: IOException) {
            }
        }
        return notFound()
    }

    private fun mime(p: String) = when (p.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html"
        "js" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "txt", "md" -> "text/plain"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }
}

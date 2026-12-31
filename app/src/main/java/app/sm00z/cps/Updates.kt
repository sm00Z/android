// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// Updates of this app, as window.AndroidUpdate (sm00z/cps static/js/phone/updates.js): looking for a newer version on
// sm00Z's website (when asked, and once a day when the start page opens, if that was allowed), downloading it and handing
// it to Android, which asks before it installs. Nothing is sent about the phone, the radio or its codeplug, and there is
// no sign-in. BuildConfig.UPDATES is the address; without one, nothing is asked anywhere.
// The page reads state() whenever an "appupdate" event comes.
package app.sm00z.cps

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.Executors

private const val DAY = 24 * 3600 * 1000L
private const val BIGGEST = 300_000_000L

// One request to a website, not sent on to another address by itself
internal fun send(url: String): Reply {
    val c = URL(url).openConnection() as HttpURLConnection
    c.instanceFollowRedirects = false
    c.useCaches = false
    c.connectTimeout = 15000
    c.readTimeout = 30000
    c.setRequestProperty("User-Agent", "sm00Z")
    val status = c.responseCode
    return Reply(status, c.getHeaderField("Location"), (if (status < 400) c.inputStream else c.errorStream) ?: ByteArray(0).inputStream())
}

class Updates(private val activity: MainActivity, private val changed: () -> Unit) {
    private val io = Executors.newSingleThreadExecutor()
    private val site = UpdateFile(BuildConfig.UPDATES) { send(it) }
    private val kept = activity.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val file = File(activity.cacheDir, "update.apk")
    private val action = activity.packageName + ".INSTALLED"

    private val lock = Any()
    private var step = ""			// "" idle, checking, downloading, installing
    private var percent = 0
    private var error = ""
    private var latest: Release? = null
    @Volatile private var canceled = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                // Android's own question whether to install
                PackageInstaller.STATUS_PENDING_USER_ACTION -> confirmation(intent)?.let { runCatching { activity.startActivity(it) } }
                PackageInstaller.STATUS_SUCCESS -> set("")
                PackageInstaller.STATUS_FAILURE_ABORTED -> set("")
                else -> {
                    Log.w("sm00Z", "install: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    set("", "install")
                }
            }
        }
    }

    init {
        dropSignIn()
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") activity.registerReceiver(receiver, IntentFilter(action))
    }

    private fun set(step: String, error: String = "") {
        synchronized(lock) { this.step = step; this.error = error }
        changed()
    }

    @JavascriptInterface
    fun state(): String = synchronized(lock) {
        val found = latest?.version ?: kept.getString("found", "") ?: ""
        JSONObject().put("ready", BuildConfig.UPDATES.isNotEmpty()).put("version", BuildConfig.VERSION_NAME)
            .put("ask", !kept.contains("on")).put("on", kept.getBoolean("on", false)).put("step", step)
            .put("percent", percent).put("error", error).put("checked", kept.getLong("checked", 0))
            .put("newer", if (found.isNotEmpty() && isNewer(found, BuildConfig.NUMBER, BuildConfig.TEST)) found else "")
            .put("withdrawn", (kept.getStringSet("withdrawn", null) ?: emptySet<String>()).any { it.matches(Regex("""[0-9.]+""")) && compareVersions(it, BuildConfig.NUMBER) == 0 })
            .put("notes", latest?.notes ?: "").put("size", latest?.size ?: 0).toString()
    }

    // One job at a time, off the page's thread
    private fun work(first: String, fn: () -> Unit) {
        synchronized(lock) {
            if (step.isNotEmpty() || io.isShutdown || BuildConfig.UPDATES.isEmpty()) return
            step = first
            error = ""
            canceled = false
        }
        changed()
        io.execute {
            try {
                fn()
                synchronized(lock) { if (step != "installing") step = "" }
                changed()
            } catch (e: UpdateError) {
                Log.w("sm00Z", "updates: ${e.message}")
                set("", e.why)
            } catch (e: IOException) {
                Log.w("sm00Z", "updates: ${e.javaClass.simpleName}")
                set("", if (canceled) "" else "network")
            } catch (e: Exception) {
                Log.w("sm00Z", "updates: ${e.javaClass.simpleName}")
                set("", "answer")
            }
        }
    }

    @JavascriptInterface
    fun cancel() { canceled = true }

    // The answer to the start page's question, and the More page's button
    @JavascriptInterface
    fun allow(yes: Boolean) {
        kept.edit().putBoolean("on", yes).apply()
        changed()
        if (yes) check()
    }

    @JavascriptInterface
    fun check() = work("checking") { look() }

    // From the start page: at most once a day, and only when that was allowed. What goes wrong is not worth a message there
    @JavascriptInterface
    fun daily() {
        val since = System.currentTimeMillis() - kept.getLong("checked", 0)
        if (kept.getBoolean("on", false) && since !in -DAY until DAY) work("checking") { runCatching { look() } }
    }

    private fun look() {
        val r = site.newest()
        synchronized(lock) { latest = r }
        kept.edit().putLong("checked", System.currentTimeMillis()).putString("found", r.version).putStringSet("withdrawn", r.withdrawn.toSet()).apply()
    }

    @JavascriptInterface
    fun install() {
        activity.runOnUiThread {
            when {
                activity.busy != null -> set("", "busy")
                // Android asks once whether this app may bring updates
                !activity.packageManager.canRequestPackageInstalls() -> {
                    set("", "allow")
                    runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))) }
                }
                else -> work("downloading") { fetch() }
            }
        }
    }

    private fun fetch() {
        synchronized(lock) { percent = 0 }
        look()
        val r = latest
        if (r == null || !isNewer(r.version, BuildConfig.NUMBER, BuildConfig.TEST)) return
        if (r.size !in 1..BIGGEST) throw UpdateError("file", "a file of ${r.size} bytes")
        val hash = MessageDigest.getInstance("SHA-256")
        var n = 0L
        site.open(r).use { from ->
            file.outputStream().use { to ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    if (canceled) return
                    val got = from.read(buf)
                    if (got < 0) break
                    n += got
                    if (n > r.size) throw UpdateError("file", "more than was announced")
                    hash.update(buf, 0, got)
                    to.write(buf, 0, got)
                    val now = (n * 100 / r.size).toInt()
                    if (now != percent) { synchronized(lock) { percent = now }; changed() }
                }
            }
        }
        if (n != r.size || hash.digest().joinToString("") { "%02x".format(it) } != r.sha256) throw UpdateError("file", "the file came damaged")
        if (!ours()) throw UpdateError("file", "not a newer sm00Z signed with the same key")
        synchronized(lock) { step = "installing" }
        changed()
        hand()
    }

    // This app, newer, and signed with the same key: Android checks the same again
    private fun ours(): Boolean {
        val pm = activity.packageManager
        @Suppress("DEPRECATION")	// the newer calls need Android 13
        val next = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return false
        @Suppress("DEPRECATION")
        val here = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return next.packageName == here.packageName && next.longVersionCode > here.longVersionCode && (next.signingInfo == null || signers(next) == signers(here))
    }
    private fun signers(p: PackageInfo) = p.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()

    private fun hand() {
        val installer = activity.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(activity.packageName) })
        installer.openSession(id).use { s ->
            s.openWrite("sm00Z", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            // mutable: Android adds its answer to it; explicit (this package) as Android 14 requires of a mutable one
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            s.commit(PendingIntent.getBroadcast(activity, id, Intent(action).setPackage(activity.packageName), flags).intentSender)
        }
    }

    private fun confirmation(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)

    // ---- the network: UpdateFile.kt allows every address, nothing followed by itself

    // Up to 0.6.4 the app signed in to GitHub: what it kept of that goes
    private fun dropSignIn() {
        if (!kept.contains("tokens") && !kept.contains("login")) return
        kept.edit().clear().apply()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("github") }
    }

    fun close() {
        canceled = true
        io.shutdown()
        runCatching { activity.unregisterReceiver(receiver) }
    }
}

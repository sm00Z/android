// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// What the pages ask of the app, as window.AndroidApp (sm00z/cps static/js/flasher/phoneapp.js): what the app is,
// the files it saves, the radios it has backed up, and whether the radio is being used. Files go to Downloads/sm00Z,
// where every file manager finds them and where they stay when the app is removed. Answers are JSON text.
package app.sm00z.cps

import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val FOLDER = "sm00Z"

class AppBridge(private val activity: MainActivity, private val serial: SerialBridge) {
    private val files = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val known = File(activity.filesDir, "radios.json")

    private class Saving(val uri: Uri, val out: OutputStream)
    private val saving = HashMap<String, Saving>()

    @JavascriptInterface
    fun info(): String {
        val battery = activity.getSystemService(BatteryManager::class.java)
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return JSONObject().put("version", BuildConfig.VERSION_NAME).put("writes", JSONArray(listOf("codeplug", "firmware", "recordings", "restore")))
            .put("battery", if (percent in 1..100) percent else JSONObject.NULL).put("charging", battery.isCharging)
            .put("cable", serial.cable()).put("backups", known.exists() && known.readText().contains("\"file\"")).toString()
    }

    // light or dark (the pages' theme.js): whether the phone is set to dark, and the bars around the page to match it
    @JavascriptInterface
    fun night() = activity.night()

    @JavascriptInterface
    fun bars(light: Boolean) = activity.bars(light)

    // the app's language (Language.kt): what was chosen ("" for the phone's), the phone's, and the one in use
    @JavascriptInterface
    fun language(): String = JSONObject().put("chosen", Language.chosen(activity)).put("phone", Language.ofPhone(activity)).put("now", Language.now(activity)).toString()

    @JavascriptInterface
    fun setLanguage(code: String) = Language.choose(activity, code)

    @JavascriptInterface
    fun busy(what: String) = activity.runOnUiThread { activity.busy = what.ifEmpty { null } }

    // ---- a restore: asked in Android's own dialog, which a page can't answer; only then does the lock let the data memory
    // be written (RestoreLock.kt). The answer goes to window.__restoreAnswer

    @JavascriptInterface
    fun allowRestore(repair: Boolean) = activity.runOnUiThread {
        AlertDialog.Builder(activity).setCancelable(false)
            .setTitle(activity.say(if (repair) R.string.repair_title else R.string.restore_title))
            .setMessage(activity.say(if (repair) R.string.repair_text else R.string.restore_text) + "\n\n" + activity.say(R.string.keep_on))
            .setPositiveButton(activity.say(if (repair) R.string.repair_yes else R.string.restore_yes)) { _, _ ->
                activity.restoreAnswer(serial.allowRestore(if (repair) RestoreLock.Allowed.REPAIR else RestoreLock.Allowed.RESTORE))
            }
            .setNegativeButton(activity.say(R.string.cancel)) { _, _ -> activity.restoreAnswer(false) }
            .show()
    }

    @JavascriptInterface
    fun endRestore() { serial.allowRestore(null) }

    // The satellites' orbit data (OrbitFile.kt): the answer goes to window.__orbitsAnswer(status, text). One at a time
    private val asking = AtomicBoolean()

    @JavascriptInterface
    fun orbits(what: String) {
        if (!asking.compareAndSet(false, true)) return activity.orbitsAnswer(429, "")
        thread(name = "orbits") {
            val a = runCatching { OrbitFile { send(it) }.get(what) }.getOrDefault(OrbitFile.Answer(0, ""))
            asking.set(false)
            activity.orbitsAnswer(a.status, a.text)
        }
    }

    @JavascriptInterface
    fun toast(text: String) = activity.runOnUiThread { Toast.makeText(activity, text, Toast.LENGTH_LONG).show() }

    // ---- saving: started, given its bytes in pieces, then read back whole and compared before it shows in Downloads

    private fun answer(fn: () -> JSONObject): String = try {
        fn().toString()
    } catch (e: Exception) {
        JSONObject().put("error", e.message ?: e.javaClass.simpleName).toString()
    }

    @JavascriptInterface
    fun saveStart(name: String, mime: String): String = answer {
        val file = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").ifBlank { "sm00Z.bin" }
        val resolver = activity.contentResolver
        val uri = resolver.insert(files, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file)
            // Android puts its own ending after a name whose ending doesn't fit the type; none does this one
            put(MediaStore.Downloads.MIME_TYPE, typeOf(file))
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: error("the file couldn't be created")
        val out = resolver.openOutputStream(uri) ?: error("the file couldn't be opened")
        val id = ContentUris.parseId(uri).toString()
        synchronized(saving) { saving[id] = Saving(uri, out) }
        JSONObject().put("id", id)
    }

    @JavascriptInterface
    fun saveData(id: String, base64: String): String = dropOnError(id) { s ->
        s.out.write(Base64.decode(base64, Base64.DEFAULT))
        JSONObject()
    }

    @JavascriptInterface
    fun saveEnd(id: String, size: Int, sha256: String): String = dropOnError(id) { s ->
        s.out.close()
        val resolver = activity.contentResolver
        val hash = MessageDigest.getInstance("SHA-256")
        var n = 0L
        (resolver.openInputStream(s.uri) ?: error("the file couldn't be read back")).use { f ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val got = f.read(buf)
                if (got < 0) break
                hash.update(buf, 0, got)
                n += got
            }
        }
        check(n == size.toLong() && hash.digest().joinToString("") { "%02x".format(it) } == sha256.lowercase()) { "the saved file reads back different" }
        resolver.update(s.uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        synchronized(saving) { saving.remove(id) }
        val name = resolver.query(s.uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: error("the saved file can't be found")
        JSONObject().put("name", name).put("place", "Downloads/$FOLDER/$name")
    }

    private fun dropOnError(id: String, fn: (Saving) -> JSONObject): String = answer {
        val s = synchronized(saving) { saving[id] } ?: error("the file isn't being saved any more")
        try {
            fn(s)
        } catch (e: Exception) {
            synchronized(saving) { saving.remove(id) }
            drop(s)
            throw e
        }
    }

    private fun drop(s: Saving) {
        runCatching { s.out.close() }
        runCatching { activity.contentResolver.delete(s.uri, null, null) }	// only the half-written file made here
    }

    // Another page took this one's place: what it was saving is no file
    fun dropUnfinished() {
        val left = synchronized(saving) { saving.values.toList().also { saving.clear() } }
        left.forEach { drop(it) }
    }

    // ---- the files saved, by name: Android shows an app only its own

    // A file's type, by the ending the pages give it
    private fun typeOf(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
        "zip" -> "application/zip"
        "csv" -> "text/csv"
        "wav" -> "audio/x-wav"
        else -> "application/octet-stream"
    }

    private fun find(name: String): Uri? = activity.contentResolver.query(files, arrayOf(MediaStore.Downloads._ID),
        "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
        arrayOf(name, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"), null)?.use { if (it.moveToFirst()) ContentUris.withAppendedId(files, it.getLong(0)) else null }

    fun openSaved(name: String): InputStream? = runCatching { find(name)?.let { activity.contentResolver.openInputStream(it) } }.getOrNull()

    @JavascriptInterface
    fun share(name: String) = activity.runOnUiThread {
        val uri = find(name)
        if (uri == null) return@runOnUiThread openDownloads()
        val send = Intent(Intent.ACTION_SEND).setType(typeOf(name))
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { activity.startActivity(Intent.createChooser(send, activity.say(R.string.share_file))) }
    }

    @JavascriptInterface
    fun openDownloads() = activity.runOnUiThread {
        // Android's own file manager at the app's folder; where it isn't there, whatever shows downloads
        val folder = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
        val ways = listOf("com.google.android.documentsui", "com.android.documentsui")
            .map { Intent(Intent.ACTION_VIEW).setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR).setPackage(it) } + Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
        if (ways.none { runCatching { activity.startActivity(it) }.isSuccess }) toast(activity.say(R.string.no_files_app))
    }

    // ---- the radios backed up (sm00Z Rescue's radios.json), in the app's own storage

    @JavascriptInterface
    fun radios(): String = runCatching { JSONObject(known.readText()).toString() }.getOrDefault("{}")

    @JavascriptInterface
    fun saveRadios(json: String) {
        val text = JSONObject(json).toString()
        val next = File(known.path + ".new")
        next.writeText(text)
        next.renameTo(known)
    }
}

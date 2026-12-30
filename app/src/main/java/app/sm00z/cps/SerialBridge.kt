// SPDX-License-Identifier: MIT
// Copyright (c) 2026 lyra XE1POC (dm32-web-cps-flasher, android/ SerialBridge.kt)
// Copyright (c) 2026 The sm00Z Authors: the lock on what may be written, plug events, ports closed with their page
// The phone's USB host as the page's serial ports (sm00z/cps static/js/flasher/nativeserial.js): the programming
// cable's USB-serial chip driven by usb-serial-for-android (CH340/CH341, FTDI, CP210x, PL2303). The page calls these
// methods as window.AndroidSerial (strings and numbers only); the app answers and sends what the cable receives
// through window.__androidSerial. Opening, writing and closing run in order on one thread; reads come from each port's
// SerialInputOutputManager.
package app.sm00z.cps

import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private const val RT_SYSTEMS = 0x2100
private const val NOT_CHOSEN = "NotFoundError|No port selected by the user."

class SerialBridge(private val activity: MainActivity, private val web: WebView) {
    private val usb = activity.getSystemService(Context.USB_SERVICE) as UsbManager
    private val io = Executors.newSingleThreadExecutor()
    private val ports = ConcurrentHashMap<Int, Open>()		// device id -> the open port
    private val asking = ConcurrentHashMap<Int, Int>()		// device id -> the call waiting for Android's USB permission
    private val permission = activity.packageName + ".USB_PERMISSION"

    val anyOpen get() = ports.isNotEmpty()

    private class Open(val port: UsbSerialPort, val reader: SerialInputOutputManager, val baud: Int) {
        @Volatile var closing = false
        val restore = RestoreLock()	// a new one each time the port is opened: closed, and knowing no radio
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.usbDevice() ?: return
            when (intent.action) {
                permission -> {
                    val call = asking.remove(device.deviceId) ?: return
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) answer(call, "", info(device).toString())
                    else answer(call, NOT_CHOSEN, null)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    asking.remove(device.deviceId)?.let { answer(it, NOT_CHOSEN, null) }
                    if (shut(device.deviceId)) event("error", device.deviceId, "The cable was disconnected.")
                    plugged()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> plugged()
            }
        }
    }

    init {
        val filter = IntentFilter(permission).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") activity.registerReceiver(receiver, filter)
    }

    private fun js(code: String) {
        web.post { web.evaluateJavascript(code, null) }
    }
    private fun answer(call: Int, error: String, value: String?) =
        js("window.__androidSerial?.answer($call,${JSONObject.quote(error)},${JSONObject.quote(value ?: "")})")
    private fun event(kind: String, device: Int, payload: String) =
        js("window.__androidSerial?.$kind($device,${JSONObject.quote(payload)})")
    private fun plugged() = js("dispatchEvent(new Event('cable'))")

    // RT Systems cables hold an FTDI chip under RT Systems' own vendor id, which the library doesn't list
    private fun drivers(): List<UsbSerialDriver> = usb.deviceList.values.mapNotNull {
        UsbSerialProber.getDefaultProber().probeDevice(it) ?: if (it.vendorId == RT_SYSTEMS) FtdiSerialDriver(it) else null
    }
    private fun info(d: UsbDevice) = JSONObject().put("id", d.deviceId).put("vid", d.vendorId).put("pid", d.productId)
        .put("name", name(d))
    private fun name(d: UsbDevice) = d.productName ?: "USB cable"

    // The programming cable plugged in now, "" for none (AppBridge info)
    fun cable(): String = drivers().firstOrNull()?.let { name(it.device) } ?: ""

    // The cables the page may use without asking again (navigator.serial.getPorts)
    @JavascriptInterface
    fun ports(): String = JSONArray(drivers().map { it.device }.filter { usb.hasPermission(it) }.map { info(it) }).toString()

    // navigator.serial.requestPort: the cables with one of these vendor ids (all of them for an empty list), picked from
    // a list when there are several, then Android's permission dialog
    @JavascriptInterface
    fun request(call: Int, vidsJson: String) {
        val vids = JSONArray(vidsJson).let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }
        val devices = drivers().map { it.device }.filter { vids.isEmpty() || it.vendorId in vids }
        activity.runOnUiThread {
            when (devices.size) {
                0 -> answer(call, NOT_CHOSEN, null)
                1 -> permit(call, devices[0])
                else -> AlertDialog.Builder(activity).setTitle(activity.say(R.string.choose_cable))
                    .setItems(devices.map { "%s (%04X:%04X)".format(name(it), it.vendorId, it.productId) }.toTypedArray()) { _, i ->
                        permit(call, devices[i])
                    }
                    .setOnCancelListener { answer(call, NOT_CHOSEN, null) }
                    .show()
            }
        }
    }

    private fun permit(call: Int, d: UsbDevice) {
        if (usb.hasPermission(d)) return answer(call, "", info(d).toString())
        asking[d.deviceId] = call
        // mutable: Android adds the answer to it; explicit (this package) as Android 14 requires of a mutable one
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usb.requestPermission(d, PendingIntent.getBroadcast(activity, d.deviceId, Intent(permission).setPackage(activity.packageName), flags))
    }

    @JavascriptInterface
    fun open(call: Int, device: Int, baud: Int) = io.execute {
        try {
            check(!ports.containsKey(device)) { "The port is already open." }
            val driver = drivers().firstOrNull { it.device.deviceId == device } ?: error("The cable is gone.")
            val conn = usb.openDevice(driver.device) ?: error("No USB permission, or another app holds the cable.")
            val port = driver.ports[0]
            try {
                port.open(conn)
                port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                runCatching { port.setDTR(true); port.setRTS(true) }	// as Web Serial leaves them on open
            } catch (e: Exception) {
                runCatching { port.close() }
                throw e
            }
            lateinit var entry: Open
            val reader = SerialInputOutputManager(port, object : SerialInputOutputManager.Listener {
                override fun onNewData(data: ByteArray) {
                    entry.restore.received(data)
                    event("data", device, Base64.encodeToString(data, Base64.NO_WRAP))
                }
                override fun onRunError(e: Exception) {
                    if (!entry.closing && shut(device)) event("error", device, e.message ?: "USB read error")
                }
            })
            entry = Open(port, reader, baud)
            ports[device] = entry
            reader.start()
            activity.transferChanged()
            answer(call, "", null)
        } catch (e: Exception) {
            answer(call, "NetworkError|${e.message}", null)
        }
    }

    // Twice the time the bytes take on the line, plus 2 s: a slow boot ROM rate still gets its whole write
    @JavascriptInterface
    fun write(call: Int, device: Int, base64: String) = io.execute {
        try {
            val o = ports[device] ?: error("The port is closed.")
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val why = RadioGuard.refused(bytes, o.restore)
            if (why != null) {
                Log.w("sm00Z", "not sent to the radio: $why")
                answer(call, "NotAllowedError|This version of the app can't do that to the radio ($why was not sent).", null)
                return@execute
            }
            o.restore.sent(bytes)
            o.port.write(bytes, (2000 + bytes.size * 20_000L / o.baud).toInt())
            answer(call, "", null)
        } catch (e: Exception) {
            answer(call, "NetworkError|${e.message}", null)
        }
    }

    // The restore confirmed in Android's dialog (AppBridge allowRestore), or null: it's over. False with no radio connected
    fun allowRestore(what: RestoreLock.Allowed?): Boolean {
        ports.values.forEach { it.restore.allow(what) }
        return ports.isNotEmpty()
    }

    @JavascriptInterface
    fun close(call: Int, device: Int) = io.execute {
        shut(device)
        answer(call, "", null)
    }

    // Closes a port once (true the first time): reading stops, DTR and RTS drop as when an OS driver closes it
    private fun shut(device: Int): Boolean {
        val o = ports.remove(device) ?: return false
        o.closing = true
        runCatching { o.reader.stop() }
        runCatching { o.port.setDTR(false); o.port.setRTS(false) }
        runCatching { o.port.close() }
        activity.transferChanged()
        return true
    }

    // Another page took this one's place: nobody holds its ports any more
    fun closePorts() = io.execute { ports.keys.toList().forEach { shut(it) } }

    fun closeAll() {
        if (io.isShutdown) return
        runCatching { activity.unregisterReceiver(receiver) }
        closePorts()
        io.shutdown()
    }
}

private fun Intent.usbDevice(): UsbDevice? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    else @Suppress("DEPRECATION") getParcelableExtra(UsbManager.EXTRA_DEVICE)

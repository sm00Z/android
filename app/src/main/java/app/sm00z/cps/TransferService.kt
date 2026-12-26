// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// While the radio is being read, a notification keeps the app running with the screen off or another app in front, and
// the processor awake. Android allows this kind ("connected device") once the user let the app use the cable.
package app.sm00z.cps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

private const val CHANNEL = "transfer"
private const val WHAT = "what"
private const val LONGEST = 2 * 60 * 60 * 1000L	// a wake lock left behind ends by itself

class TransferService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, say(R.string.transfer_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_transfer).setOngoing(true)
            .setContentTitle(intent?.getStringExtra(WHAT) ?: say(R.string.app_name)).setContentText(say(R.string.transfer_text))
            .setContentIntent(open).build()
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        running = this
        if (!wanted) {	// over before Android got here
            stopSelf()
            return START_NOT_STICKY
        }
        if (awake == null) awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sm00Z:transfer").apply { acquire(LONGEST) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        running = null
        super.onDestroy()
    }

    // Both on the main thread, start() only with a cable open: Android stops an app whose service is ended before it showed
    // its notification, or that has no cable to show for one
    companion object {
        private var wanted = false
        private var running: TransferService? = null

        fun start(context: Context, what: String) {
            wanted = true
            try {
                context.startForegroundService(Intent(context, TransferService::class.java).putExtra(WHAT, what))
            } catch (e: IllegalStateException) {	// the app isn't in front: the transfer runs without it
                Log.w("sm00Z", "transfer service not started", e)
            }
        }

        fun stop() {
            wanted = false
            running?.stopSelf()
        }
    }
}

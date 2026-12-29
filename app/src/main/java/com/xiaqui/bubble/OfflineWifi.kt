package com.xiaqui.bubble

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast

// Main looper only. The application context outlives both the shortcut and projection.
@Suppress("DEPRECATION")
internal class OfflineWifi private constructor(
    private val app: Context, private val wifi: WifiManager, val id: Long
) {
    private val handler = Handler(Looper.getMainLooper())
    private val start = SystemClock.elapsedRealtime()
    private val recovery = OfflineRecovery(start)
    val launchTime = System.currentTimeMillis()
    val quickProbe get() = observing && SystemClock.elapsedRealtime() - start < 5_000
    val observing get() = current === this && recovery.reason == null
    private val poll = Runnable { check() }
    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (isInitialStickyBroadcast || current !== this@OfflineWifi) return
            // Even a brief manual ON followed by OFF revokes our right to enable.
            when (intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1)) {
                WifiManager.WIFI_STATE_ENABLING, WifiManager.WIFI_STATE_ENABLED ->
                    if (!enabling) finish("external", state() == Radio.ON) else check()
                else -> check()
            }
        }
    }
    private var enabling = false

    private fun state() = when (runCatching { wifi.wifiState }.getOrNull()) {
        WifiManager.WIFI_STATE_ENABLED -> Radio.ON
        WifiManager.WIFI_STATE_DISABLED -> Radio.OFF
        WifiManager.WIFI_STATE_ENABLING -> Radio.RISING
        WifiManager.WIFI_STATE_DISABLING -> Radio.FALLING
        else -> Radio.UNKNOWN
    }

    fun check(reason: String? = null) {
        if (current !== this) return
        handler.removeCallbacks(poll)
        val radio = state()
        when (recovery.check(SystemClock.elapsedRealtime(), radio, reason)) {
            RecoveryStep.ENABLE -> {
                enabling = true
                if (state() != Radio.OFF || !runCatching { wifi.setWifiEnabled(true) }.getOrDefault(false))
                    return finish("enable_failed", false)
            }
            RecoveryStep.CONFIRMED -> return finish(recovery.reason ?: "restored", true)
            RecoveryStep.MANUAL -> return finish("unconfirmed", radio == Radio.ON)
            RecoveryStep.WAIT -> Unit
        }
        handler.postDelayed(poll, 400)
    }

    private fun finish(reason: String, on: Boolean) {
        current = null
        handler.removeCallbacks(poll)
        runCatching { app.unregisterReceiver(changes) }
        Log.i("OfflineWifi", "$reason ${SystemClock.elapsedRealtime() - start}ms")
        if (on) clearNotice(app) else Toast.makeText(app, R.string.offline_restore_wifi, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA = "offline_wifi"
        private const val NOTICE = 23
        private var current: OfflineWifi? = null
        private var sequence = SystemClock.elapsedRealtimeNanos()

        private fun marker(app: Context) = app.getSharedPreferences("offline_recovery", Context.MODE_PRIVATE)

        // A process gap loses manual changes. Persist only a reminder, never consent or control.
        fun remindIfInterrupted(app: Context) {
            if (Build.VERSION.SDK_INT != OFFLINE_BOOKLIVE_API || active()) return
            if (!marker(app).getBoolean("pending", false)) return
            val on = runCatching {
                app.getSystemService(WifiManager::class.java).wifiState == WifiManager.WIFI_STATE_ENABLED
            }.getOrDefault(false)
            if (!on) Toast.makeText(app, R.string.offline_restore_wifi, Toast.LENGTH_LONG).show()
            clearNotice(app)
        }

        fun active() = current != null
        fun find(id: Long) = current?.takeIf { it.id == id }

        // Lint checks the manifest even for this Android 6-only call. API 23 has
        // no POST_NOTIFICATIONS permission. Never post on another platform.
        @android.annotation.SuppressLint("NotificationPermission")
        private fun postLegacyNotice(app: Context, notice: Notification) {
            check(Build.VERSION.SDK_INT == Build.VERSION_CODES.M)
            app.getSystemService(NotificationManager::class.java).notify(NOTICE, notice)
        }

        fun disable(app: Context, wifi: WifiManager): OfflineWifi? {
            if (Build.VERSION.SDK_INT != OFFLINE_BOOKLIVE_API || active()) return null
            val owner = OfflineWifi(app, wifi, ++sequence)
            try {
                app.registerReceiver(owner.changes, IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION))
                // Leave a direct manual route even if the process dies during the Binder call.
                val settings = PendingIntent.getActivity(app, 0, Intent(Settings.ACTION_WIFI_SETTINGS),
                    PendingIntent.FLAG_IMMUTABLE)
                val notice = Notification.Builder(app).setSmallIcon(R.drawable.ic_bubble)
                    .setContentTitle(app.getString(R.string.offline_booklive))
                    .setContentText(app.getString(R.string.offline_settings))
                    .setContentIntent(settings).setAutoCancel(true).build()
                check(marker(app).edit().putBoolean("pending", true).commit())
                postLegacyNotice(app, notice)
                if (owner.state() == Radio.ON && wifi.setWifiEnabled(false)) {
                    current = owner
                    owner.handler.postDelayed(owner.poll, 400)
                    return owner
                }
            } catch (_: RuntimeException) {
                // Never infer ownership on a rejected or ambiguous request.
            }
            runCatching { app.unregisterReceiver(owner.changes) }
            if (owner.state() == Radio.ON) clearNotice(app)
            return null
        }

        private fun clearNotice(app: Context) {
            marker(app).edit().remove("pending").apply()
            runCatching { app.getSystemService(NotificationManager::class.java).cancel(NOTICE) }
        }
    }
}

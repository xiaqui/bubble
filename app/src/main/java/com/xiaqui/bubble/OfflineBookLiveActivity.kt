package com.xiaqui.bubble

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** An explicit, fixed BookLive destination. The incoming Intent supplies no settings or target. */
class OfflineBookLiveActivity : Activity() {
    private var owner: OfflineWifi? = null
    private val attempt = OfflineBookLiveAttempt(Build.VERSION.SDK_INT)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private var consent: Intent? = null
    private var resumed = false
    private val poll = Runnable { checkWifi() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OfflineWifi.remindIfInterrupted(applicationContext)
        if (Build.VERSION.SDK_INT != OFFLINE_BOOKLIVE_API) {
            finishWith(R.string.offline_unsupported)
            return
        }
        if (OfflineWifi.active()) return finishWith(R.string.offline_busy)
        if (savedInstanceState != null) {
            finishWith(R.string.offline_cancelled,
                wifiMayBeOff = savedInstanceState.getBoolean(WIFI_DISABLE_REQUESTED))
            return
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(20))
            status = TextView(this@OfflineBookLiveActivity).apply { setText(R.string.offline_booklive) }
            addView(status)
            addView(Button(this@OfflineBookLiveActivity).apply {
                setText(android.R.string.cancel)
                setOnClickListener { finishWith(R.string.offline_cancelled) }
            })
        })
        AlertDialog.Builder(this)
            .setTitle(R.string.offline_booklive)
            .setMessage(R.string.offline_confirm)
            .setPositiveButton(R.string.offline_continue) { _, _ -> askConsent() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun allowed(): Boolean = Settings.canDrawOverlays(this) && hasUsageAccess()

    private fun deviceReady(): Boolean = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun askConsent() {
        if (!resumed || isFinishing) return
        if (!deviceReady()) return finishWith(R.string.offline_cancelled)
        if (!allowed()) return finishWith(R.string.grant_access)
        if (readerLaunch(ReaderApp.BOOKLIVE) == null) return finishWith(R.string.reader_unavailable)
        if (!attempt.requestConsent(allowed = true, bookLiveAvailable = true)) return
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(manager.createScreenCaptureIntent(), SCREEN_CONSENT)
        } catch (_: RuntimeException) {
            finishWith(R.string.capture_failed)
        }
    }

    @Deprecated("The platform supplies the MediaProjection consent through this callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SCREEN_CONSENT || isFinishing) return
        val granted = resultCode == RESULT_OK && data != null
        if (!attempt.acceptConsent(granted, SystemClock.elapsedRealtime())) {
            if (!granted) finishWith(R.string.capture_denied)
            return
        }
        consent = data
        status.setText(R.string.offline_wait)
        if (resumed) checkWifi()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (consent != null) checkWifi()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
        if (consent != null && !isFinishing) finishWith(R.string.offline_cancelled)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(WIFI_DISABLE_REQUESTED, attempt.disableRequested)
    }

    @Deprecated("Used on Android 6.")
    override fun onBackPressed() {
        finishWith(R.string.offline_cancelled)
    }

    override fun onDestroy() {
        owner?.check("cancel")
        clearAttempt()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun checkWifi() {
        val grant = consent ?: return
        if (!resumed || isFinishing) return
        main.removeCallbacks(poll)
        if (!deviceReady()) return finishWith(R.string.offline_cancelled)
        if (!allowed()) return finishWith(R.string.grant_access)
        val launch = readerLaunch(ReaderApp.BOOKLIVE)
            ?: return finishWith(R.string.reader_unavailable)
        val wifi = runCatching { applicationContext.getSystemService(WifiManager::class.java) }.getOrNull()
        val step = attempt.check(SystemClock.elapsedRealtime(), readState = {
            when (wifi?.wifiState) {
                WifiManager.WIFI_STATE_DISABLED -> WifiPower.DISABLED
                WifiManager.WIFI_STATE_ENABLED -> WifiPower.ENABLED
                WifiManager.WIFI_STATE_ENABLING, WifiManager.WIFI_STATE_DISABLING -> WifiPower.CHANGING
                else -> WifiPower.UNAVAILABLE
            }
        }, requestDisable = {
            if (deviceReady() && wifi != null) owner = OfflineWifi.disable(applicationContext, wifi)
            owner != null
        })
        when (step) {
            OfflineLaunchStep.WAIT -> main.postDelayed(poll, 150)
            OfflineLaunchStep.READY -> launchBookLive(grant, launch)
            OfflineLaunchStep.FAILED -> finishWith(R.string.offline_wifi_failed)
            OfflineLaunchStep.CANCELLED -> Unit
        }
    }

    private fun launchBookLive(grant: Intent, launch: Intent) {
        if (!deviceReady() || owner?.observing == false) return finishWith(R.string.offline_cancelled)
        owner?.check()
        if (owner?.observing == false) return finishWith(R.string.offline_cancelled)
        clearAttempt()
        val preferences = getSharedPreferences("reading_settings", MODE_PRIVATE)
        val zoom = ZoomLevels.index(runCatching { preferences.getInt(ZOOM_LEVEL, ZoomLevels.DEFAULT_INDEX) }
            .getOrDefault(ZoomLevels.DEFAULT_INDEX))
        val showControls = runCatching { preferences.getBoolean(SHOW_CONTROLS, false) }.getOrDefault(false)
        val service = Intent(this, ProjectionService::class.java)
            .putExtra(ProjectionService.CONSENT, grant)
            .putExtra(ProjectionService.READER_LAUNCH, launch.component)
            .putExtra(ProjectionService.READER_APP, ReaderApp.BOOKLIVE.preference)
            .putExtra(ProjectionService.ZOOM_LEVEL, zoom)
            .putExtra(ProjectionService.SHOW_CONTROLS, showControls)
        owner?.let { service.putExtra(OfflineWifi.EXTRA, it.id) }
        try {
            check(startProjectionSession(service))
            startActivity(launch)
            owner = null
            finish()
        } catch (_: RuntimeException) {
            owner?.check("launch_failed")
            runCatching { stopService(service) }
            finishWith(R.string.offline_launch_failed, wifiMayBeOff = false)
        }
    }

    private fun finishWith(message: Int, wifiMayBeOff: Boolean = attempt.disableRequested) {
        owner?.check("cancel")
        clearAttempt()
        val text = getString(message)
        Toast.makeText(this, if (wifiMayBeOff) "$text\n${getString(R.string.offline_restore_wifi)}"
            else text, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun clearAttempt() {
        consent = null
        attempt.cancel()
        main.removeCallbacks(poll)
    }

    private companion object {
        const val SCREEN_CONSENT = 1
        const val WIFI_DISABLE_REQUESTED = "wifi_disable_requested"
    }
}

class OfflineShortcutActivity : Activity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT != OFFLINE_BOOKLIVE_API || intent.action != Intent.ACTION_CREATE_SHORTCUT) {
            finish()
            return
        }
        val reader = readerLaunch(ReaderApp.BOOKLIVE)?.component
        if (reader == null) {
            cancelShortcut(R.string.offline_shortcut_reader_missing)
            return
        }
        val icon = runCatching { bookLiveIcon(reader) }.getOrNull()
        if (icon == null) {
            cancelShortcut(R.string.offline_shortcut_icon_failed)
            return
        }
        val result = Intent()
            .putExtra(Intent.EXTRA_SHORTCUT_INTENT, Intent(this, OfflineBookLiveActivity::class.java))
            .putExtra(Intent.EXTRA_SHORTCUT_NAME, getString(R.string.offline_shortcut_name))
            .putExtra(Intent.EXTRA_SHORTCUT_ICON, icon)
        setResult(RESULT_OK, result)
        finish()
    }

    private fun bookLiveIcon(reader: ComponentName): Bitmap? {
        val activity = packageManager.getActivityInfo(reader, 0)
        val iconId = activity.iconResource
        if (iconId == 0) return null
        // Load the launcher's declared resource, without substituting a generic app icon.
        val icon = packageManager.getDrawable(reader.packageName, iconId, activity.applicationInfo) ?: return null
        val width = icon.intrinsicWidth
        val height = icon.intrinsicHeight
        if (!offlineShortcutIconFits(width, height)) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, width, height)
        icon.draw(Canvas(bitmap))
        return bitmap
    }

    private fun cancelShortcut(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        setResult(RESULT_CANCELED)
        finish()
    }
}

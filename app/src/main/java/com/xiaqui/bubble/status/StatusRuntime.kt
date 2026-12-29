package com.xiaqui.bubble.status

import android.app.*
import android.content.*
import android.os.Build
import android.os.IBinder
import android.provider.Settings as SystemSettings
import android.widget.Toast
import com.xiaqui.bubble.Box
import com.xiaqui.bubble.R

/** Main-thread bridge. A new snapshot invalidates even a move away and back. */
internal object StatusRuntime {
    private var display: StatusDisplay? = null
    private var host: StatusService? = null
    private var reader: Any? = null
    private var changed: (() -> Unit)? = null
    var masks: List<Box>? = emptyList()
        private set
    val shared get() = reader != null
    var foreground: String? = null
        private set

    fun attachReader(owner: Any, onChange: () -> Unit) {
        reader = owner
        changed = onChange
        foreground = null
        display?.feedChanged()
    }

    fun publish(owner: Any, pkg: String?) {
        if (reader !== owner || foreground == pkg) return
        foreground = pkg
        display?.feedChanged()
    }

    fun detachReader(owner: Any) {
        if (reader !== owner) return
        reader = null
        foreground = null
        changed = null
        display?.feedChanged()
    }

    fun update(bounds: List<Box>?) {
        if (masks == bounds) return
        masks = bounds
        changed?.invoke()
    }

    fun restore(context: Context) {
        if (display == null && Settings(context).running()) start(context)
    }

    fun start(context: Context) {
        if (display != null || !Settings(context).running()) return
        val app = context.applicationContext
        try {
            check(SystemSettings.canDrawOverlays(app))
            // API 34 requires a separate typed FGS permission. Keep only process-scoped
            // windows there. Never request media projection to keep the clock running.
            if (Build.VERSION.SDK_INT >= 34) open(app)
            else check(context.startService(Intent(context, StatusService::class.java)) != null)
        } catch (_: RuntimeException) {
            failed(app)
        }
    }

    fun open(app: Context, service: StatusService? = null) {
        if (!Settings(app).running()) {
            service?.stopSelf()
            return
        }
        host = service
        if (display != null) return
        val instance = StatusDisplay(app)
        display = instance
        instance.start()
    }

    fun failed(context: Context) {
        Settings(context).setEnabled(false)
        stop(context)
        Toast.makeText(context, R.string.status_failed, Toast.LENGTH_LONG).show()
    }

    fun stop(context: Context) {
        close()
        if (Build.VERSION.SDK_INT < 34) context.stopService(Intent(context, StatusService::class.java))
    }

    fun close(service: StatusService? = null) {
        if (service != null && host !== service) return
        host = null
        val old = display
        display = null
        old?.close()
        update(emptyList())
    }
}

class StatusService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34 || !Settings(this).running()) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val title = getString(R.string.status_title)
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel("status", title, NotificationManager.IMPORTANCE_LOW))
                Notification.Builder(this, "status")
            } else Notification.Builder(this)
            val settings = PendingIntent.getActivity(this, 28, Intent(this, StatusActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE)
            startForeground(28, builder.setSmallIcon(R.drawable.ic_bubble).setContentTitle(title)
                .setContentText(getString(R.string.status_settings)).setContentIntent(settings).setOngoing(true).build())
            StatusRuntime.open(applicationContext, this)
        } catch (_: RuntimeException) {
            StatusRuntime.failed(this)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        StatusRuntime.close(this)
        super.onDestroy()
    }
}

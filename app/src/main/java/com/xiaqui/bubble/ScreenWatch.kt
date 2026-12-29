package com.xiaqui.bubble

import android.content.*
import android.os.Build

/** One screen receiver, released with the last consumer. All callbacks run on main. */
internal object ScreenWatch : BroadcastReceiver() {
    private val observers = mutableMapOf<Any, (Boolean) -> Unit>()

    fun add(context: Context, owner: Any, listener: (Boolean) -> Unit) {
        if (observers.isEmpty()) {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            val app = context.applicationContext
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(this, filter)
        }
        observers[owner] = listener
    }

    fun remove(context: Context, owner: Any) {
        if (observers.remove(owner) != null && observers.isEmpty()) context.applicationContext.unregisterReceiver(this)
    }

    override fun onReceive(context: Context, intent: Intent) {
        observers.values.toList().forEach { it(intent.action != Intent.ACTION_SCREEN_OFF) }
    }
}

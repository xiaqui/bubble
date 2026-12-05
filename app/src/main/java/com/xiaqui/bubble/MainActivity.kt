package com.xiaqui.bubble

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

internal fun Context.dp(value: Int): Int = (resources.displayMetrics.density * value + .5f).toInt()

internal fun Context.hasUsageAccess(): Boolean =
    getSystemService(AppOpsManager::class.java).checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName
    ) == AppOpsManager.MODE_ALLOWED

class MainActivity : Activity() {
    private lateinit var diagnostic: CheckBox
    private lateinit var fixed: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(20))
        }
        fun button(label: Int, click: () -> Unit) {
            controls.addView(Button(this).apply {
                setText(label)
                setOnClickListener { click() }
            })
        }
        controls.addView(TextView(this).apply {
            setText(R.string.app_name)
            textSize = 29f
        })
        controls.addView(TextView(this).apply {
            setText(R.string.intro)
            setPadding(0, dp(12), 0, dp(16))
            textSize = 16f
        })
        button(R.string.overlay_access) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
        }
        button(R.string.usage_access) { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        fixed = CheckBox(this).apply {
            id = R.id.fixed_mode_checkbox
            setText(R.string.fixed_mode)
        }
        diagnostic = CheckBox(this).apply {
            id = R.id.diagnostic_checkbox
            setText(R.string.diagnostics)
        }
        controls.addView(fixed)
        controls.addView(diagnostic)
        button(R.string.start_reader) { askForProjection(READER) }
        button(R.string.start_demo) { askForProjection(DEMO) }
        button(R.string.stop) { stopService(Intent(this, ProjectionService::class.java)) }
        setContentView(ScrollView(this).apply { addView(controls) })
    }

    private fun askForProjection(request: Int) {
        if (!Settings.canDrawOverlays(this) || !hasUsageAccess()) {
            Toast.makeText(this, R.string.grant_access, Toast.LENGTH_LONG).show()
            return
        }
        stopService(Intent(this, ProjectionService::class.java))
        val manager = getSystemService(MediaProjectionManager::class.java)
        val consent = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        startActivityForResult(consent, request)
    }

    @Deprecated("The platform supplies the MediaProjection consent through this callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != READER && requestCode != DEMO) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, R.string.capture_denied, Toast.LENGTH_LONG).show()
            return
        }
        val demo = requestCode == DEMO
        val intent = Intent(this, ProjectionService::class.java)
            .putExtra(ProjectionService.CONSENT, data)
            .putExtra(ProjectionService.DEMO, demo)
            .putExtra(ProjectionService.FIXED, fixed.isChecked)
            .putExtra(ProjectionService.DIAGNOSTICS, diagnostic.isChecked)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        if (demo) startActivity(Intent(this, DemoActivity::class.java)) else moveTaskToBack(true)
    }

    private companion object {
        const val READER = 1
        const val DEMO = 2
    }
}

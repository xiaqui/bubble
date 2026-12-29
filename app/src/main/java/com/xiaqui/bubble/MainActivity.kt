package com.xiaqui.bubble

import android.app.Activity
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

internal fun Context.dp(value: Int): Int = (resources.displayMetrics.density * value + .5f).toInt()

internal fun Context.hasUsageAccess(): Boolean =
    getSystemService(AppOpsManager::class.java).checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName
    ) == AppOpsManager.MODE_ALLOWED

internal fun SharedPreferences.readingMode(): ReadingMode =
    ReadingMode.fromPreference(runCatching { getString(READING_MODE, null) }.getOrNull())

internal fun Context.packageLaunch(pkg: String): Intent? =
    runCatching { packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()

internal const val ZOOM_LEVEL = "zoom_level"
internal const val SHOW_CONTROLS = "show_controls"

internal fun Context.readerLaunch(reader: ReaderApp): Intent? =
    reader.findLaunch(this::packageLaunch) { it.component?.packageName }

internal fun Context.startProjectionSession(intent: Intent): Boolean {
    stopService(Intent(this, ProjectionService::class.java))
    return if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) != null
    else startService(intent) != null
}

class MainActivity : Activity() {
    private lateinit var recordTrace: CheckBox
    private lateinit var diagnostic: CheckBox
    private lateinit var fixed: CheckBox
    private lateinit var showControls: CheckBox
    private lateinit var zoom: Spinner
    private lateinit var readerChoice: Spinner
    private var bookTurn: CheckBox? = null
    private var bookTurnStatus: TextView? = null
    private lateinit var sharingStatus: TextView
    private lateinit var resumeReader: Button

    private val preferences by lazy { getSharedPreferences("reading_settings", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OfflineWifi.remindIfInterrupted(applicationContext)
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
        button(R.string.status_settings) { startActivity(Intent(this, com.xiaqui.bubble.status.StatusActivity::class.java)) }
        controls.addView(TextView(this).apply {
            setText(R.string.reading_settings)
            textSize = 21f
            setPadding(0, dp(18), 0, dp(6))
        })
        sharingStatus = TextView(this).apply {
            setText(R.string.projection_ended)
            setPadding(0, 0, 0, dp(12))
        }
        controls.addView(sharingStatus)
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
        controls.addView(TextView(this).apply { setText(R.string.reading_mode_setting) })
        val modeChoices = RadioGroup(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(RadioButton(this@MainActivity).apply {
                id = R.id.reading_full_auto
                setText(R.string.reading_full_auto)
            })
            addView(RadioButton(this@MainActivity).apply {
                id = R.id.reading_select_bubble
                setText(R.string.reading_select_bubble)
            })
            check(if (preferences.readingMode() == ReadingMode.FULL_AUTO) R.id.reading_full_auto
                else R.id.reading_select_bubble)
            setOnCheckedChangeListener { _, checked ->
                val mode = when (checked) {
                    R.id.reading_full_auto -> ReadingMode.FULL_AUTO
                    R.id.reading_select_bubble -> ReadingMode.SELECT_BUBBLE
                    else -> return@setOnCheckedChangeListener
                }
                preferences.edit().putString(READING_MODE, mode.preference).apply()
            }
        }
        controls.addView(modeChoices)
        showControls = CheckBox(this).apply {
            id = R.id.show_controls_checkbox
            setText(R.string.show_controls)
            isChecked = preferences.getBoolean(SHOW_CONTROLS, false)
            setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean(SHOW_CONTROLS, checked).apply()
            }
        }
        controls.addView(showControls)
        controls.addView(TextView(this).apply {
            setText(R.string.zoom_setting)
            labelFor = R.id.zoom_level
            setPadding(0, dp(10), 0, 0)
        })
        zoom = Spinner(this).apply {
            id = R.id.zoom_level
            val options = List(ZoomLevels.COUNT) { index ->
                getString(R.string.zoom_factor, String.format(Locale.ROOT, "%.2f", ZoomLevels.scale(index)))
            }
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, options).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(zoomIndex())
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                    preferences.edit().putInt(ZOOM_LEVEL, ZoomLevels.index(position)).apply()
                }

                override fun onNothingSelected(parent: AdapterView<*>) = Unit
            }
        }
        controls.addView(zoom)
        if (Build.VERSION.SDK_INT >= 24) {
            controls.addView(TextView(this).apply { setText(R.string.book_turn_explanation) })
            bookTurn = CheckBox(this).apply {
                id = R.id.book_turn_opt_in
                setText(R.string.book_turn_opt_in)
                isSaveEnabled = false
                isChecked = runCatching { preferences.getBoolean(ProjectionService.BOOK_TURN, false) }
                    .getOrDefault(false)
                setOnCheckedChangeListener { _, checked ->
                    preferences.edit().putBoolean(ProjectionService.BOOK_TURN, checked).apply()
                }
            }.also { controls.addView(it) }
            bookTurnStatus = TextView(this).apply {
                setText(R.string.book_turn_permission_disabled)
                setPadding(0, dp(4), 0, dp(4))
            }.also { controls.addView(it) }
            button(R.string.book_turn_settings) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        recordTrace = CheckBox(this).apply {
            id = R.id.reading_trace_checkbox
            setText(R.string.reading_trace_record)
        }
        controls.addView(recordTrace)
        button(R.string.reading_trace_copy) {
            val trace = ReadingTrace.copyText()
            if (trace != null) {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(getString(R.string.reading_trace_copy), trace))
            }
            Toast.makeText(this, if (trace == null) R.string.reading_trace_empty else R.string.reading_trace_copied,
                Toast.LENGTH_SHORT).show()
        }
        controls.addView(TextView(this).apply { setText(R.string.reader_choice) })
        val preferred = ReaderApp.fromPreference(
            runCatching { preferences.getString(READER_APP, null) }.getOrNull()
        )
        readerChoice = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.reader_booklive), getString(R.string.reader_kobo)))
            setSelection(preferred.ordinal)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    preferences.edit().putString(READER_APP, ReaderApp.entries[position].preference).apply()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        controls.addView(readerChoice)
        button(R.string.start_reader) {
            val chosen = ReaderApp.entries.getOrElse(readerChoice.selectedItemPosition) { ReaderApp.BOOKLIVE }
            askForProjection(if (chosen == ReaderApp.KOBO) KOBO_READER else READER)
        }
        button(R.string.start_demo) { askForProjection(DEMO) }
        resumeReader = Button(this).apply {
            setText(R.string.confirm_reader_action)
            setOnClickListener {
                if (ProjectionService.hasReadingSession()) {
                    startService(Intent(this@MainActivity, ProjectionService::class.java)
                        .setAction(ProjectionService.REQUEST_CONFIRM))
                    moveTaskToBack(true)
                } else visibility = View.GONE
            }
        }
        controls.addView(resumeReader)
        button(R.string.stop) { stopService(Intent(this, ProjectionService::class.java)) }
        setContentView(ScrollView(this).apply { addView(controls) })
    }

    override fun onResume() {
        super.onResume()
        com.xiaqui.bubble.status.StatusRuntime.restore(this)
        sharingStatus.visibility =
            if (preferences.getBoolean(ProjectionService.SHARING_ENDED, false)) View.VISIBLE else View.GONE
        resumeReader.visibility = if (ProjectionService.hasReadingSession()) View.VISIBLE else View.GONE
        bookTurnStatus?.visibility =
            if (BookLivePageTurnService.isEnabled(this)) View.GONE else View.VISIBLE
    }

    private fun zoomIndex(): Int =
        ZoomLevels.index(runCatching { preferences.getInt(ZOOM_LEVEL, ZoomLevels.DEFAULT_INDEX) }
            .getOrDefault(ZoomLevels.DEFAULT_INDEX))

    private fun askForProjection(request: Int) {
        if (!Settings.canDrawOverlays(this) || !hasUsageAccess()) {
            Toast.makeText(this, R.string.grant_access, Toast.LENGTH_LONG).show()
            return
        }
        val reader = readerForRequest(request)
        if (!supportsCaptureMode(reader)) return
        if (reader != null && !fixed.isChecked && !diagnostic.isChecked && readerLaunch(reader) == null) {
            Toast.makeText(this, R.string.reader_unavailable, Toast.LENGTH_LONG).show()
            return
        }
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
        val reader = readerForRequest(requestCode)
        if (reader == null && requestCode != DEMO) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, R.string.capture_denied, Toast.LENGTH_LONG).show()
            return
        }
        if (!supportsCaptureMode(reader)) return
        val demo = requestCode == DEMO
        val launch = if (reader != null && !fixed.isChecked && !diagnostic.isChecked) {
            readerLaunch(reader) ?: run {
                Toast.makeText(this, R.string.reader_unavailable, Toast.LENGTH_LONG).show()
                return
            }
        } else null
        val intent = Intent(this, ProjectionService::class.java)
            .putExtra(ProjectionService.CONSENT, data)
            .putExtra(ProjectionService.READER_LAUNCH, launch?.component)
            .putExtra(ProjectionService.READER_APP, reader?.preference)
            .putExtra(ProjectionService.DEMO, demo)
            .putExtra(ProjectionService.FIXED, fixed.isChecked)
            .putExtra(ProjectionService.DIAGNOSTICS, diagnostic.isChecked)
            .putExtra(ProjectionService.ZOOM_LEVEL, ZoomLevels.index(zoom.selectedItemPosition))
            .putExtra(ProjectionService.SHOW_CONTROLS, showControls.isChecked)
            .putExtra(ProjectionService.RECORD_TRACE, launch != null && recordTrace.isChecked)
            .putExtra(ProjectionService.BOOK_TURN, !demo && bookTurn?.isChecked == true)
        recordTrace.isChecked = false
        startProjectionSession(intent)
        if (demo) startActivity(Intent(this, DemoActivity::class.java))
        else if (launch == null) moveTaskToBack(true)
        else if (!runCatching { startActivity(launch); true }.getOrDefault(false)) {
            stopService(intent)
            Toast.makeText(this, R.string.reader_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun supportsCaptureMode(reader: ReaderApp?): Boolean {
        if (reader?.supportsCaptureMode(fixed.isChecked, diagnostic.isChecked) != false) return true
        Toast.makeText(this, R.string.kobo_normal_capture, Toast.LENGTH_LONG).show()
        return false
    }

    private fun readerForRequest(request: Int): ReaderApp? = when (request) {
        READER -> ReaderApp.BOOKLIVE
        KOBO_READER -> ReaderApp.KOBO
        else -> null
    }

    private companion object {
        const val READER = 1
        const val DEMO = 2
        const val KOBO_READER = 3
        const val READER_APP = "reader_app"
    }
}

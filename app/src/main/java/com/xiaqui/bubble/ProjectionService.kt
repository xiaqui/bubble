package com.xiaqui.bubble

import android.app.Activity
import android.app.Notification
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import com.xiaqui.bubble.status.StatusRuntime
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast

class ProjectionService : Service() {
    private var trace: ReadingTraceSession? = null
    private val main = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("Bubble projection")
    private lateinit var worker: Handler
    private lateinit var manager: WindowManager
    private lateinit var windows: BubbleWindows
    private lateinit var usage: UsageStatsManager
    private var receiverRegistered = false
    private var projection: MediaProjection? = null
    private var frames: CaptureFrames? = null
    private lateinit var screen: Screen
    private lateinit var area: Box
    private var demo = false
    private var fixed = false
    private var diagnostics = false
    private var bookTurn = false
    private var showControls = false
    private var confirmedReader: ReaderWindow? = null
    private var zoomScale = ZoomLevels.scale(ZoomLevels.DEFAULT_INDEX)
    private var until = 0L
    private var eventStart = 0L
    private var targetVisible = false
    private var foreground: Foreground? = null
    private var foregroundTime = 0L
    private var activeTarget: Foreground? = null
    private var activeTargetStamp = 0L
    private var confirmationUntil = 0L
    private var confirmationOffer: Pair<Foreground, Long>? = null
    private var readerContinuity: ReaderContinuity? = null
    private var readerPreferenceKey: String? = null
    @Volatile private var displayAsleep = false
    private val recovery = RecognitionRecovery()
    private val recognitionIndicator = RecognitionIndicator()
    private var waitingMessage: Int? = null
    private var busy = false
    @Volatile private var stopped = false
    private var checking = false
    private val pageFollow = PageFollow()
    private val zoomMode = ZoomModeRevision()
    @Volatile private var windowGeneration = 0
    private var reading: Reading? = null
    private var modeContentAvoid: Box? = null
    private var bubbleVisible = false
    private var checkAfter = 0L
    @Volatile private var detector: Detector? = null // Created and closed on the worker.
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (stopped) return
            readerPreferences.edit().putBoolean(SHARING_ENDED, true).apply()
            stopSession(R.string.projection_ended)
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (stopped || !::screen.isInitialized) return
            capturedSize = width to height
            reconcileDisplay()
        }
    }

    private val geometry = DisplayGeometry()
    private var capturedSize: Pair<Int, Int>? = null
    private var waitingForSize = false
    private val checkContentSize = Runnable {
        if (!stopped && waitingForSize) {
            if (capturedSize == readScreen().let { it.width to it.height }) reconcileDisplay()
            else endForResize()
        }
    }

    private fun endForResize() {
        readerPreferences.edit().putBoolean(SHARING_ENDED, true).apply()
        stopSession(R.string.projection_ended)
    }

    // Configuration and capture callbacks can arrive in either order. Never use a
    // differently sized projection as if its coordinates matched the whole display.
    private fun reconcileDisplay() {
        if (stopped || !::screen.isInitialized) return
        val next = readScreen()
        val mismatch = capturedSize?.let { it.first != next.width || it.second != next.height } == true
        if (mismatch && !waitingForSize) {
            waitingForSize = true
            invalidateLayout("capture_size")
            main.postDelayed(checkContentSize, 1500)
        } else if (!mismatch && waitingForSize) {
            waitingForSize = false
            main.removeCallbacks(checkContentSize)
            scheduleMonitor(0)
        }
        if (next == screen) return
        val source = frames ?: return
        invalidateLayout("rotation")
        if (stopped) return
        screen = next
        area = usableArea(next)
        val token = geometry.begin()
        worker.post {
            val resized = runCatching { source.resize(next) }.isSuccess
            main.post {
                if (!stopped && geometry.complete(token)) {
                    if (resized) scheduleMonitor(0) else endForResize()
                }
            }
        }
    }

    private fun invalidateLayout(reason: String) {
        if (stopped) return
        if (reason != "status_layout" || !deviceReady() ||
            activeTarget != null && !stillAtTarget(refreshForeground())) readerContinuity?.pause()
        shelf = ShelfEvidence()
        targetVisible = false
        resetTarget(reason)
        scheduleMonitor(0)
    }

    private fun statusMask(): StatusMask? =
        StatusRuntime.masks?.takeIf { it.isNotEmpty() }?.let { StatusMask(screen.width, screen.height, it) }

    private var offline: OfflineWifi? = null
    private var shelf = ShelfEvidence()
    private var samplingShelf = false
    private var shelfPackage: String? = null

    private fun observeShelf(front: Foreground?) {
        val owner = offline?.takeIf { it.observing } ?: return
        val source = frames ?: return
        if (front == null || front.pkg != shelfPackage || foregroundTime < owner.launchTime) {
            shelf = ShelfEvidence()
            return
        }
        if (samplingShelf || busy || checking || activeTarget != null) return
        samplingShelf = true
        val stamp = foregroundTime
        val evidence = shelf
        val mask = statusMask()
        worker.post {
            source.sampleShelf(mask) { frame ->
                main.post {
                    samplingShelf = false
                    if (!stopped && owner.observing && deviceReady() && evidence === shelf &&
                        refreshForeground() == front && stamp == foregroundTime && activeTarget == null) {
                        evidence.observe(frame)?.let { owner.check(it) }
                    }
                }
            }
        }
    }

    private val monitor = object : Runnable {
        override fun run() {
            if (!checkSession()) return
            if (!deviceReady()) {
                if (offline?.observing == true) shelf = ShelfEvidence()
                leaveTarget("device_unavailable")
                scheduleMonitor(LOCKED_POLL_MS)
                return
            }
            val front = refreshForeground()
            StatusRuntime.publish(this@ProjectionService, front?.pkg)
            observeShelf(front)
            val reader = readerContinuity
            if (reader != null) {
                monitorReader(reader, front)
            } else if (!targetVisible) {
                if (isTarget(front)) {
                    targetVisible = true
                    activeTarget = front
                    showLauncher()
                } else if (SystemClock.elapsedRealtime() >= until) {
                    stopSession()
                }
            } else if (!stillAtTarget(front)) {
                stopSession()
            }
            if (!stopped && activeTarget != null && !busy) {
                if (zoomMode.active && !fixed && !diagnostics && modeContentAvoid != null &&
                    windows.modeLauncherBounds()?.let { it != modeContentAvoid } == true) {
                    if (bubbleVisible && reading != null) showBubble() else showModeWaiting(waitingMessage)
                } else if (!checking && (reader != null && zoomMode.active ||
                        pageFollow.observes(fixed && reading != null)) &&
                    SystemClock.elapsedRealtime() >= checkAfter) {
                    checkPage()
                }
            }
            scheduleMonitor(if (reader != null && activeTarget == null && offline?.quickProbe != true) PAUSE_POLL_MS else 275)
        }
    }

    private fun scheduleMonitor(delay: Long) {
        if (stopped) return
        main.removeCallbacks(monitor)
        main.postDelayed(monitor, delay)
    }

    private fun monitorReader(reader: ReaderContinuity, front: Foreground?) {
        if (activeTarget != null && !stillAtTarget(front)) leaveTarget()
        if (activeTarget != null) return
        if (front != null && reader.isReader(front.pkg, front.activity)) {
            reader.enter()
            activeTarget = front
            activeTargetStamp = foregroundTime
            confirmationOffer = null
            if (zoomMode.active) capture(automatic = true, reason = "reader_enter") else showLauncher()
        } else if (front != null && reader.canOfferConfirmation(front.pkg, front.activity,
                userRequested = SystemClock.elapsedRealtime() < confirmationUntil)) {
            val offer = front to foregroundTime
            if (confirmationOffer == offer) return
            confirmationOffer = offer
            window {
                windows.clear()
                windows.launcher(Box(0, 0, screen.width, screen.height), null, true, active = false) {
                    if (confirmationOffer == offer && checkSession() && deviceReady() &&
                        refreshForeground() == front && foregroundTime == offer.second &&
                        reader.canOfferConfirmation(front.pkg, front.activity,
                            userRequested = SystemClock.elapsedRealtime() < confirmationUntil)) {
                        confirmationUntil = 0L
                        reader.confirmManually(checkNotNull(front.activity))
                        reader.enter()
                        activeTarget = front
                        activeTargetStamp = offer.second
                        confirmationOffer = null
                        capture()
                    }
                }
            }
        } else {
            if (confirmationOffer != null) {
                confirmationOffer = null
                window { windows.clear() }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(WindowManager::class.java)
        usage = getSystemService(UsageStatsManager::class.java)
        windows = BubbleWindows(this, manager)
        workerThread.start()
        worker = Handler(workerThread.looper)
        ScreenWatch.add(this, this) { on ->
            displayAsleep = !on
            if (!on) leaveTarget("screen_off")
            scheduleMonitor(0)
        }
        receiverRegistered = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || stopped) {
            stopSession()
            return START_NOT_STICKY
        }
        if (intent?.action == REQUEST_CONFIRM) {
            if (projection == null) stopSession()
            else if (readerContinuity != null && deviceReady() && checkSession()) {
                confirmationUntil = SystemClock.elapsedRealtime() + CONFIRM_WINDOW_MS
                scheduleMonitor(0)
            }
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY

        offline = intent?.let { OfflineWifi.find(it.getLongExtra(OfflineWifi.EXTRA, 0)) }
        try {
            val confirmAction = intent?.hasExtra(READER_LAUNCH) == true &&
                !intent.getBooleanExtra(DEMO, false) && !intent.getBooleanExtra(FIXED, false) &&
                !intent.getBooleanExtra(DIAGNOSTICS, false)
            startForeground(1, notification(confirmAction))
            @Suppress("DEPRECATION")
            val consent = intent?.getParcelableExtra<Intent>(CONSENT) ?: error("Missing consent")
            demo = intent.getBooleanExtra(DEMO, false)
            fixed = intent.getBooleanExtra(FIXED, false)
            diagnostics = intent.getBooleanExtra(DIAGNOSTICS, false)
            showControls = intent.getBooleanExtra(SHOW_CONTROLS, false)
            zoomScale = ZoomLevels.scale(intent.getIntExtra(ZOOM_LEVEL, ZoomLevels.DEFAULT_INDEX))
            if (!checkSession() || !deviceReady()) {
                stopSession(R.string.projection_ended)
                return START_NOT_STICKY
            }
            if (!demo && !fixed && !diagnostics) {
                @Suppress("DEPRECATION")
                val launch = intent.getParcelableExtra<ComponentName>(READER_LAUNCH)
                val reader = ReaderApp.parse(intent.getStringExtra(READER_APP))
                if (reader == null || launch == null ||
                    !reader.acceptsLaunch(launch.packageName, launch) { packageLaunch(it)?.component }) {
                    stopSession(R.string.reader_unavailable)
                    return START_NOT_STICKY
                }
                bookTurn = reader.allowsPageTurn(Build.VERSION.SDK_INT) &&
                    intent.getBooleanExtra(BOOK_TURN, false)
                if (offline != null && reader == ReaderApp.BOOKLIVE) shelfPackage = launch.packageName
                configureReader(launch)
                zoomMode.enable(readerPreferences.readingMode())
            }
            screen = readScreen()
            area = usableArea(screen)
            val capture = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, consent) ?: error("Missing projection")
            projection = capture
            capture.registerCallback(projectionCallback, main)
            val display = capture.createVirtualDisplay(
                "Bubble Overlay", screen.width, screen.height, screen.dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, null
            ) ?: error("Missing virtual display")
            frames = CaptureFrames(worker, display, screen.width, screen.height)
            if (readerContinuity != null && intent.getBooleanExtra(RECORD_TRACE, false)) {
                @Suppress("DEPRECATION")
                val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
                trace = ReadingTrace.start(version ?: "unknown", SystemClock::elapsedRealtime)
                log("session_start") { "mode=${zoomMode.mode}" }
            }
            readerPreferences.edit().remove(SHARING_ENDED).apply()
            runningReader = if (readerContinuity != null) this else null
            until = SystemClock.elapsedRealtime() + 60_000
            eventStart = System.currentTimeMillis() - 5_000
            StatusRuntime.attachReader(this) { invalidateLayout("status_layout") }
            main.post(monitor)
        } catch (_: RuntimeException) {
            stopSession(R.string.capture_failed)
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        reconcileDisplay()
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun configureReader(launch: ComponentName) {
        val pkg = launch.packageName
        val updated = runCatching { packageManager.getPackageInfo(pkg, 0).lastUpdateTime }.getOrNull()
        val aliasTarget = runCatching { packageManager.getActivityInfo(launch, 0).targetActivity }.getOrNull()
        val launchClasses = setOfNotNull(launch.className, aliasTarget)
        val key = updated?.let { "reader_activity:$pkg" }
        readerPreferenceKey = key
        readerUpdate = updated
        val remembered = key?.let { readerPreferences.getString(it, null) }
            ?.takeIf { it.startsWith("$updated:") }?.substringAfter(':')?.ifBlank { null }
        readerContinuity = ReaderContinuity(pkg, launchClasses, remembered)
    }

    private val readerPreferences by lazy { getSharedPreferences("reading_settings", MODE_PRIVATE) }
    private var readerUpdate: Long? = null

    private fun rememberReader(target: Foreground) {
        val activity = target.activity ?: return
        val key = readerPreferenceKey ?: return
        if (readerContinuity?.verifiedManualActivity(activity) == true) {
            readerPreferences.edit().putString(key, "$readerUpdate:$activity").apply()
        }
    }

    @Suppress("DEPRECATION")
    private fun notification(confirmAction: Boolean): Notification {
        val notifications = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(this, 1, Intent(this, ProjectionService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)
        if (confirmAction) {
            val confirm = PendingIntent.getService(this, 2,
                Intent(this, ProjectionService::class.java).setAction(REQUEST_CONFIRM),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(R.drawable.ic_bubble,
                getString(R.string.confirm_reader_action), confirm).build())
        }
        return builder.setSmallIcon(R.drawable.ic_bubble)
            .setContentTitle(getString(R.string.projection_active))
            .setContentText(getString(R.string.projection_waiting))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(R.drawable.ic_bubble, getString(R.string.stop), stop).build())
            .build()
    }

    private fun refreshForeground(): Foreground? {
        val now = System.currentTimeMillis()
        if (now < foregroundTime) {
            foreground = null
            foregroundTime = 0
        }
        val since = minOf(eventStart, now)
        val events = runCatching { usage.queryEvents(since, now) }.getOrNull() ?: return null
        eventStart = now - 1_500
        val event = UsageEvents.Event()
        while (events.hasNextEvent() && events.getNextEvent(event)) {
            if (event.timeStamp < foregroundTime) continue
            val participant = Foreground(event.packageName, event.className)
            @Suppress("DEPRECATION")
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    foreground = participant
                    foregroundTime = event.timeStamp
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                    if (foreground == participant) {
                        foreground = null
                        foregroundTime = event.timeStamp
                    }
                }
            }
        }
        return foreground
    }

    private fun isTarget(front: Foreground?): Boolean {
        if (front == null) return false
        if (demo) return front.pkg == packageName && front.activity == DemoActivity::class.java.name
        return front.pkg in BOOKLIVE_PACKAGES
    }

    private fun stillAtTarget(front: Foreground?): Boolean {
        if (readerContinuity != null) {
            return front != null && front == activeTarget && foregroundTime == activeTargetStamp
        }
        return isTarget(front) && (demo || front?.pkg == activeTarget?.pkg)
    }

    private fun deviceReady(): Boolean = !displayAsleep &&
        getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun atTarget(): Boolean {
        if (!checkSession()) return false
        if (deviceReady() && stillAtTarget(refreshForeground())) return true
        leaveTarget()
        return false
    }

    private fun leaveTarget(reason: String = "target_departed") {
        val reader = readerContinuity
        if (reader == null) {
            stopSession()
            return
        }
        if (!deviceReady()) confirmationUntil = 0L
        if (activeTarget != null || confirmationOffer != null) {
            reader.pause()
            resetTarget(reason)
        }
    }

    private fun resetTarget(reason: String) {
        activeTarget = null
        confirmationOffer = null
        windowGeneration++
        if (zoomMode.active) zoomMode.refresh()
        busy = false
        checking = false
        confirmedReader = null
        pageFollow.reset()
        recovery.reset()
        indicateRecognition { reset() }
        waitingMessage = null
        bubbleVisible = false
        modeContentAvoid = null
        window { windows.clear() }
        log("reader_pause") { "reason=$reason" }
        recycleReading(reason)
        interruptWork()
    }

    private fun interruptWork() {
        runCatching { detector?.cancelCurrent() }
        val source = frames
        worker.post { source?.interrupt() }
    }

    private fun checkSession(): Boolean {
        if (stopped) return false
        if (!Settings.canDrawOverlays(this) || !hasUsageAccess()) {
            stopSession()
            return false
        }
        if (::screen.isInitialized && screen != readScreen()) {
            reconcileDisplay()
            return false
        }
        return !geometry.resizing && !waitingForSize && (projection == null || StatusRuntime.masks != null)
    }

    private fun showLauncher(message: Int? = null, pollDelayMs: Long = PAGE_POLL_MS) {
        if (stopped || readerContinuity != null && activeTarget == null) return
        waitingMessage = message
        windowGeneration++
        busy = false
        checking = false
        checkAfter = SystemClock.elapsedRealtime() + pollDelayMs
        if (zoomMode.active && !fixed && !diagnostics) {
            showModeWaiting(message)
            return
        }
        recycleReading()
        val edgeLauncher = !demo && !fixed && !diagnostics
        val bounds = if (edgeLauncher) Box(0, 0, screen.width, screen.height) else launcherArea()
        window {
            windows.clear()
            windows.launcher(bounds, message, edgeLauncher, active = false) { capture() }
        }
    }

    private fun capture(automatic: Boolean = false, reason: String = "start") {
        if (busy || !checkSession()) return
        val normalMode = !fixed && !diagnostics
        if (automatic && normalMode && !zoomMode.active) return
        if (!atTarget()) return
        val source = frames ?: return
        val modeToken = when {
            !normalMode -> null
            automatic -> zoomMode.refresh()
            readerContinuity != null -> zoomMode.enable(readerPreferences.readingMode())
            else -> zoomMode.enable()
        }
        if (!automatic && readerContinuity != null) recovery.reset()
        confirmedReader = null
        val started = SystemClock.elapsedRealtime()
        busy = true
        checking = false
        val generation = ++windowGeneration
        if (automatic && readerContinuity != null) reading?.page?.awaitFrame() else recycleReading()
        val selectionCapture = reading?.page?.hasPendingSelection() == true
        trace?.recognitionRequested(automatic && pageFollow.active)
        log("recognition_request") { "reason=$reason selection_recovery=$selectionCapture" }
        indicateRecognition { waiting() }
        modeContentAvoid = null
        bubbleVisible = false
        window {
            windows.clear(keepModeLauncher = normalMode)
            if (normalMode) addModeLauncher()
        }
        main.postDelayed({
            if (!accepts(generation, modeToken)) return@postDelayed
            if (!atTarget()) return@postDelayed
            val target = checkNotNull(foreground)
            val stamp = foregroundTime
            confirmedReader = confirmBookWindow(target)
            if (!automatic && readerContinuity == null) {
                requestShot(source, started, target, stamp, null, generation, modeToken)
                return@postDelayed
            }
            requestPageFrame(source, target, stamp, generation, modeToken, "stability_first") { candidate, _ ->
                if (candidate == null || candidate.isBlack) {
                    if (readerContinuity != null) retryReading() else showLauncher()
                    return@requestPageFrame
                }
                val preparation = if (readerContinuity != null) {
                    pageFollow.prepare(reading?.page, candidate, null, recovery)
                } else if (pageFollow.changed(candidate)) PageFollow.Preparation.READY else PageFollow.Preparation.IDLE
                log("prepare") { "phase=first result=$preparation" }
                when (preparation) {
                    PageFollow.Preparation.RESTORED -> resumeHeldPage()
                    PageFollow.Preparation.READY -> main.postDelayed({
                        requestShot(source, started, target, stamp, candidate, generation, modeToken, selectionCapture)
                    }, PAGE_SETTLE_MS)
                    else -> {
                        settleIdleRecognition(candidate)
                        showLauncher(waitingMessage)
                    }
                }
            }
        }, 120)
    }

    private fun requestShot(
        source: CaptureFrames, started: Long, target: Foreground, stamp: Long,
        candidate: PageSignature?, generation: Int, modeToken: Int?,
        selectionCapture: Boolean = false
    ) {
        requestPageFrame(source, target, stamp, generation, modeToken, "stability_shot", captureStarted = started) { signature, shot ->
            if (shot == null || signature == null) {
                if (readerContinuity != null) retryReading()
                else if (candidate == null) failure(R.string.capture_failed) else showLauncher()
                return@requestPageFrame
            }
            if (readerContinuity != null) {
                val preparation = pageFollow.prepare(reading?.page, signature, candidate, recovery)
                log("prepare") { "phase=shot result=$preparation" }
                if (preparation != PageFollow.Preparation.READY) {
                    shot.bitmap.recycle()
                    when (preparation) {
                        PageFollow.Preparation.RESTORED -> resumeHeldPage()
                        PageFollow.Preparation.UNSTABLE -> retryReading(candidate)
                        else -> {
                            settleIdleRecognition(signature)
                            showLauncher(waitingMessage)
                        }
                    }
                    return@requestPageFrame
                }
            } else if (candidate != null && !pageFollow.ready(candidate, signature)) {
                shot.bitmap.recycle()
                showLauncher(waitingMessage)
                return@requestPageFrame
            }
            if (modeToken != null && readerContinuity == null) pageFollow.submitted(signature)
            worker.post {
                analyze(shot, source, started, target, stamp, generation, modeToken,
                    automatic = candidate != null, selectionCapture = selectionCapture)
            }
        }
    }

    private fun resumeHeldPage() {
        val held = checkNotNull(reading)
        recovery.reset()
        log("restore") { "result=RESTORED" }
        if (held.page.applyPendingSelection()) {
            waitingMessage = null
            busy = false
            showBubble()
        } else showLauncher()
    }

    private fun needsRecognition(current: PageSignature, covered: List<Box> = emptyList()): Boolean =
        if (readerContinuity == null) pageFollow.changed(current, covered)
        else recovery.needsRecognition(pageFollow, current, covered)

    private fun indicateRecognition(change: RecognitionIndicator.() -> Unit) {
        if (readerContinuity == null) return
        recognitionIndicator.change()
        windows.modeLauncherPending(recognitionIndicator.pending)
    }

    private fun settleIdleRecognition(current: PageSignature, covered: List<Box> = emptyList()) {
        if (readerContinuity == null) return
        if (recovery.exhausted) indicateRecognition { failed(exhausted = true) }
        else if (pageFollow.samePage(current, covered)) indicateRecognition { unchangedPage() }
    }

    private fun retryReading(failed: PageSignature? = null, missingFrame: Boolean = failed == null) {
        val exhausted = recovery.failed(failed, reading?.page)
        log("retry") { "missing_frame=$missingFrame exhausted=$exhausted" }
        indicateRecognition { failed(exhausted) }
        val pollDelayMs = if (missingFrame) recovery.frameUnavailable(PAGE_POLL_MS) else PAGE_POLL_MS
        showLauncher(if (exhausted) R.string.reading_retry_exhausted else null, pollDelayMs)
    }

    // Take and validate the actual on-screen button position on the UI thread for each frame.
    // A frame straddling a layout change cannot be attributed to a single mask.
    private fun requestPageFrame(
        source: CaptureFrames, target: Foreground, stamp: Long, generation: Int, modeToken: Int?,
        purpose: String, captureStarted: Long? = null, retryLayout: Boolean = false, discard: () -> Unit = {},
        consume: (PageSignature?, Shot?) -> Unit
    ) {
        val recorded = trace?.frame(purpose, generation, modeToken, reading?.traceId)
        recorded?.event("frame_start")
        if (!accepts(generation, modeToken)) {
            recorded?.event("frame_discard", "reason=stale_generation")
            discard()
            return
        }
        if (!atTarget()) {
            recorded?.event("frame_discard", "reason=target_changed")
            discard()
            return
        }
        fun unstablePlacement() {
            recorded?.event("frame_unavailable", "reason=button_layout")
            if (retryLayout) {
                main.postDelayed({
                    requestPageFrame(source, target, stamp, generation, modeToken, purpose,
                        captureStarted = captureStarted, discard = discard, consume = consume)
                }, 120)
            } else consume(null, null)
        }
        val placement = if (modeToken != null) windows.modeLauncherPlacement() else null
        val modeButton = placement?.bounds
        val mask = statusMask()
        recorded?.event("frame_mask", "button=$modeButton revision=${placement?.revision}")
        if (modeToken != null && (modeButton == null ||
                modeButton.intersect(Box(0, 0, screen.width, screen.height)) != modeButton)) {
            unstablePlacement()
            return
        }
        worker.post {
            val stale = !accepts(generation, modeToken)
            if (stale || !canReadFrame(target, stamp, generation, modeToken)) {
                recorded?.event("frame_discard",
                    if (stale) "reason=stale_generation" else "reason=target_changed")
                discard()
                return@post
            }
            source.request { image ->
                val arrived = SystemClock.elapsedRealtime()
                val signature = runCatching {
                    if (accepts(generation, modeToken) &&
                        canReadFrame(target, stamp, generation, modeToken)) image?.signature(modeButton, mask) else null
                }.getOrNull()
                val shot = runCatching {
                    if (captureStarted != null && image != null && signature != null && !signature.isBlack &&
                        canReadFrame(target, stamp, generation, modeToken)) {
                        val bitmap = image.toBitmap(modeButton, mask)
                        Shot(bitmap, signature, arrived - captureStarted, SystemClock.elapsedRealtime() - arrived)
                    } else null
                }.getOrNull()
                val missingImage = image == null
                main.post frame@{
                    if (!accepts(generation, modeToken)) {
                        recorded?.event("frame_discard", "reason=stale_generation")
                        shot?.bitmap?.recycle()
                        discard()
                        return@frame
                    }
                    if (!atTarget()) {
                        recorded?.event("frame_discard", "reason=target_changed")
                        shot?.bitmap?.recycle()
                        discard()
                        return@frame
                    }
                    if (modeToken != null && windows.modeLauncherPlacement() != placement) {
                        shot?.bitmap?.recycle()
                        unstablePlacement()
                    } else {
                        if (recorded != null) {
                            signature?.traceFrame = recorded
                            val outcome = when {
                                missingImage -> "no_frame"
                                signature == null -> "no_signature"
                                signature.isBlack -> "black_frame"
                                captureStarted != null && shot == null -> "no_bitmap"
                                else -> "ready"
                            }
                            recorded.event("frame_result", "result=$outcome")
                        }
                        consume(signature, shot)
                    }
                }
            }
        }
    }

    private fun canReadFrame(
        target: Foreground, stamp: Long, generation: Int, modeToken: Int? = null
    ): Boolean {
        if (!accepts(generation, modeToken)) return false
        if (runCatching {
                deviceReady() && Settings.canDrawOverlays(this) && !departedSince(target, stamp)
            }.getOrDefault(false)) return true
        main.post {
            if (accepts(generation, modeToken) && checkSession()) leaveTarget()
        }
        return false
    }

    private fun accepts(generation: Int, modeToken: Int?): Boolean =
        !stopped && generation == windowGeneration && (modeToken == null || zoomMode.accepts(modeToken))

    // Check newly reported activity changes again on the worker before copying and using pixels.
    private fun departedSince(target: Foreground, stamp: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now < stamp || !hasUsageAccess()) return true
        val events = usage.queryEvents(maxOf(stamp, now - 10_000), now) ?: return true
        val event = UsageEvents.Event()
        while (events.hasNextEvent() && events.getNextEvent(event)) {
            if (event.timeStamp <= stamp) continue
            @Suppress("DEPRECATION")
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    if (event.packageName != target.pkg ||
                        (demo || readerContinuity != null) && event.className != target.activity) return true
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                    if (event.packageName == target.pkg && event.className == target.activity) return true
                }
            }
        }
        return false
    }

    private fun analyze(
        shot: Shot, source: CaptureFrames, started: Long, target: Foreground, requestStamp: Long,
        generation: Int, modeToken: Int?, automatic: Boolean, selectionCapture: Boolean
    ) {
        if (!accepts(generation, modeToken) || !canReadFrame(target, requestStamp, generation, modeToken)) {
            shot.bitmap.recycle()
            return
        }
        val result = try {
            if (fixed) {
                val w = shot.bitmap.width
                val h = shot.bitmap.height
                Detection(listOf(Bubble(Box(w / 3, h * 2 / 5, w * 2 / 3, h * 3 / 5))))
            } else {
                val initStart = SystemClock.elapsedRealtime()
                val existing = detector
                val active = existing ?: Detector(assets).also { detector = it }
                val inferenceTrace: ((InferencePhase) -> Unit)? = trace?.let { recording ->
                    { phase -> recording.inference(phase, shot.signature.traceFrame) }
                }
                active.detect(shot.bitmap,
                    if (existing == null) SystemClock.elapsedRealtime() - initStart else 0,
                    shot.signature.modeButton, shot.signature.status, inferenceTrace) {
                    canReadFrame(target, requestStamp, generation, modeToken)
                }
            }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
        if (!canReadFrame(target, requestStamp, generation, modeToken)) {
            shot.bitmap.recycle()
            return
        }
        if (result == null || readerContinuity == null && result.bubbles.isEmpty()) {
            shot.bitmap.recycle()
            main.post {
                if (accepts(generation, modeToken) && atTarget()) {
                    if (readerContinuity != null) retryReading(shot.signature)
                    else if (automatic) showLauncher()
                    else failure(if (result == null) R.string.detector_failed else R.string.no_bubbles)
                }
            }
            return
        }

        val orderStarted = SystemClock.elapsedRealtime()
        val sorted = panelReadingOrder(result.bubbles, shot.bitmap.width, shot.bitmap.height,
            shot.signature.modeButton, shot.signature.status, shot.bitmap::getPixel)
        val verifyStarted = SystemClock.elapsedRealtime()
        val orderMs = verifyStarted - orderStarted
        main.post {
            if (!accepts(generation, modeToken)) {
                shot.bitmap.recycle()
                return@post
            }
            requestPageFrame(source, target, requestStamp, generation, modeToken, "adoption",
                retryLayout = modeToken != null, discard = shot.bitmap::recycle) { current, _ ->
                if (!atTarget()) {
                    shot.bitmap.recycle()
                    return@requestPageFrame
                }
                val adoption = if (readerContinuity != null) {
                    pageFollow.complete(reading?.page, shot.signature, current, selectionCapture = selectionCapture)
                } else null
                log("adoption") { "result=$adoption selection_recovery=$selectionCapture" }
                if (adoption == PageFollow.Adoption.RESTORED) {
                    shot.bitmap.recycle()
                    resumeHeldPage()
                    return@requestPageFrame
                }
                val accepted = adoption?.let { it != PageFollow.Adoption.REJECTED } ?: shot.signature.matches(current)
                if (!accepted) {
                    shot.bitmap.recycle()
                    if (readerContinuity != null) {
                        retryReading(shot.signature, missingFrame = current == null || current.isBlack)
                    } else showLauncher()
                } else {
                    val keepOriginal = adoption == PageFollow.Adoption.KEEP_ORIGINAL
                    if (readerContinuity != null) {
                        recovery.reset()
                        waitingMessage = null
                        indicateRecognition { verifiedResult(empty = sorted.isEmpty()) }
                    }
                    if (sorted.isEmpty()) {
                        recycleReading("verified_empty")
                        shot.bitmap.recycle()
                        showLauncher(if (readerContinuity == null) R.string.no_bubbles else null)
                        return@requestPageFrame
                    }
                    rememberReader(target)
                    if (bookTurn && zoomMode.mode.allowsPageTurn) {
                        confirmedReader = confirmLatePageTurnWindow(confirmedReader, shot.signature, current) {
                            confirmBookWindow(target)
                        }
                    }
                    showResult(shot, sorted, result, started, orderMs,
                        SystemClock.elapsedRealtime() - verifyStarted, modeToken, keepOriginal)
                }
            }
        }
    }

    private fun showResult(
        shot: Shot, sorted: List<Bubble>, result: Detection, started: Long, orderMs: Long,
        verifyMs: Long, modeToken: Int?, keepOriginal: Boolean
    ) {
        if (diagnostics) {
            shot.bitmap.recycle()
            window {
                val display = windows.outlines(area, sorted)
                val total = SystemClock.elapsedRealtime() - started
                main.postDelayed({
                    if (display.isAttachedToWindow) {
                        val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                        display.text = getString(R.string.timing_detail, sorted.size, shot.captureMs, shot.convertMs,
                            result.preprocessMs, result.modelInitMs, result.inferenceMs, result.maskMs, orderMs,
                            verifyMs, total, memory / 1024)
                    }
                }, 250)
            }
            val revision = windowGeneration
            main.postDelayed({ if (accepts(revision, modeToken)) showLauncher() }, 2500)
        } else {
            if (modeToken != null && !zoomMode.accepts(modeToken)) {
                shot.bitmap.recycle()
                return
            }
            recycleReading("replacement")
            val id = trace?.nextReading()
            val selectionTrace: ((String, Int) -> Unit)? = trace?.let {
                { reason, index -> log("pending_selection") { "reason=$reason index=$index" } }
            }
            reading = Reading(shot, ReadingPage(shot.signature, BubbleSelection(sorted), selectionTrace,
                SystemClock::elapsedRealtime), id)
            log("reading_created") { "candidates=${sorted.size} keep_original=$keepOriginal" }
            checkAfter = SystemClock.elapsedRealtime() + 600
            if (zoomMode.mode.expandsOnRecognition && !keepOriginal) {
                showBubble()
            } else {
                busy = false
                showModeWaiting()
            }
        }
    }

    private fun showBubble() {
        val selected = reading ?: return
        val normalMode = !fixed && !diagnostics
        if (normalMode && !zoomMode.active) {
            recycleReading()
            showLauncher()
            return
        }
        if (!atTarget() || selected.page.awaitingFrame) return
        if (normalMode && windows.modeLauncherBounds() == null) {
            window {
                addModeLauncher()
                val generation = windowGeneration
                val modeToken = zoomMode.token
                windows.afterModeLauncherLayout {
                    if (accepts(generation, modeToken) && reading === selected && !busy) showBubble()
                }
            }
            busy = false
            return
        }
        if (readerContinuity != null) invalidateOverlayFrame()
        val modeBounds = if (normalMode) windows.modeLauncherBounds() else null
        modeContentAvoid = modeBounds
        bubbleVisible = true
        log("display") { "index=${selected.selection.currentIndex} button=$modeBounds" }
        window {
            if (normalMode) windows.modeOutsideWatcher(null)
            windows.clear(keepModeLauncher = normalMode)
            if (normalMode) {
                installSelectors(selected, modeBounds)
            } else {
                windows.outsideWatcher(area) {
                    if (reading === selected && !busy) showLauncher()
                }
            }
            val mode = zoomMode.mode
            val gestureGeneration = windowGeneration
            val gestureModeToken = zoomMode.token
            fun currentOverlay() = reading === selected && bubbleVisible && !busy
            val closeImage: (() -> Unit)? = if (mode.closesOnImageTap) {
                { if (currentOverlay()) showModeWaiting(reason = "zoom_image_tap") }
            } else null
            val canFinishImageGesture: (() -> Boolean)? = if (mode.allowsImageSwipe(readerContinuity != null)) {
                { accepts(gestureGeneration, gestureModeToken) && currentOverlay() &&
                    !selected.page.awaitingFrame && atTarget() }
            } else null
            windows.zoom(area, selected.shot.bitmap, selected.selection.current,
                selected.selection.hasPrevious, zoomScale, !normalMode || showControls,
                modeBounds, {
                    if (currentOverlay()) {
                        selected.selection.previous()
                        showBubble()
                    }
                }, {
                    if (currentOverlay()) {
                        if (selected.selection.next()) showBubble()
                        else if (mode.allowsPageTurn) {
                            if (!fixed && !diagnostics) turnPage(selected) else showLauncher()
                        }
                    }
                }, {
                    if (currentOverlay()) {
                        if (normalMode) releaseZoomMode() else {
                            pageFollow.reset()
                            confirmedReader = null
                            showLauncher()
                        }
                    }
                }, canGoNext = mode.nextEnabled(selected.selection.hasNext), closeImage = closeImage,
                canFinishImageGesture = canFinishImageGesture, onImageSwipe = { action ->
                    val reason = if (action == ZoomImageGesture.Action.SWIPE_UP) "zoom_image_swipe_up"
                    else "zoom_image_swipe_down"
                    showModeWaiting(reason = reason)
                })
            if (normalMode) {
                addModeLauncher()
                windows.modeOutsideWatcher {
                    if (reading === selected && zoomMode.active && !busy) showModeWaiting(reason = "outside_tap")
                }
            }
        }
        busy = false
    }

    private fun installSelectors(selected: Reading, modeBounds: Box?) {
        val generation = windowGeneration
        val modeToken = zoomMode.token
        log("selectors_install") { "candidates=${selected.selection.bubbles.size} button=$modeBounds" }
        val onReady: ((Boolean) -> Unit)? = if (readerContinuity == null) null else { available ->
            log("selectors_ready") { "owner_window=$generation available=$available current=${accepts(generation, modeToken)}" }
            if (accepts(generation, modeToken) && reading === selected) {
                indicateRecognition {
                    if (!available) failed(exhausted = true)
                    else if (!selected.page.awaitingFrame) selectorsLaidOut()
                }
                if (!available) window { addModeLauncher(R.string.reading_input_unavailable) }
            }
        }
        if (!recovery.exhausted) indicateRecognition { waiting() }
        val touchTrace: ((Int, String) -> Unit)? = trace?.let {
            { index, action -> log("candidate_touch") {
                "index=$index action=$action owner_window=$generation owner_reading=${selected.traceId}"
            } }
        }
        windows.selectors(area, selected.selection.bubbles, modeBounds, onReady, touchTrace) {
            if (accepts(generation, modeToken)) selectBubble(selected, it)
            else log("selection_rejected") { "index=$it reason=stale_window owner_window=$generation" }
        }
    }

    /** Reuse the held bitmap only after a strict capture proves the unoccluded page is unchanged. */
    private fun selectBubble(selected: Reading, index: Int) {
        if (reading !== selected || !zoomMode.active || busy || index !in selected.selection.bubbles.indices) {
            log("selection_rejected") { "index=$index busy=$busy active=${zoomMode.active} same_reading=${reading === selected}" }
            return
        }
        val source = frames ?: return
        val target = foreground ?: return
        val stamp = foregroundTime
        val modeToken = zoomMode.refresh()
        val generation = ++windowGeneration
        busy = true
        checking = false
        indicateRecognition { waiting() }
        modeContentAvoid = null
        window { windows.clear(keepModeLauncher = true) }
        if (readerContinuity != null) selected.page.beginSelection(index, SELECTION_VALID_MS)
        log("selection_accepted") { "index=$index" }
        val onCompared: ((PageMatch) -> Unit)? = trace?.let {
            { result -> log("selection_check") { "index=$index mode=strict result=$result" } }
        }
        val check = DirectSelectionCheck(selected.page, index, mayRecheck = readerContinuity != null, onCompared = onCompared)
        fun verifySelection() {
            if (!accepts(generation, modeToken) || reading !== selected || !atTarget()) return
            requestPageFrame(source, target, stamp, generation, modeToken, "selection") { signature, _ ->
                if (reading !== selected || !atTarget()) return@requestPageFrame
                if (readerContinuity != null && !selected.page.hasPendingSelection()) {
                    retryReading()
                    return@requestPageFrame
                }
                check.inspect(signature, showSelection = {
                    if (readerContinuity != null) {
                        selected.page.cancelSelection("applied_direct")
                        recovery.reset()
                        waitingMessage = null
                    }
                    busy = false
                    showBubble()
                }, recheck = {
                    log("selection_recheck") { "index=$index" }
                    main.postDelayed({ verifySelection() }, PAGE_SETTLE_MS)
                }, changed = {
                    busy = false
                    if (readerContinuity != null) {
                        capture(automatic = true, reason = "selection_changed")
                    } else {
                        val queued = pageFollow.noteKnownChange()
                        recycleReading()
                        if (queued) capture(automatic = true) else showModeWaiting()
                    }
                }, unavailable = {
                    log("selection_unavailable") { "index=$index" }
                    if (readerContinuity != null) retryReading() else {
                        busy = false
                        recycleReading()
                        showModeWaiting()
                    }
                })
            }
        }
        main.postDelayed({ verifySelection() }, 120)
    }

    // A poll started with the previous overlay layout cannot judge this layout's page.
    private fun invalidateOverlayFrame() {
        windowGeneration++
        checking = false
        checkAfter = maxOf(checkAfter, SystemClock.elapsedRealtime() + PAGE_SETTLE_MS)
    }

    private fun showModeWaiting(message: Int? = null, reason: String = "waiting") {
        log("original_size") { "reason=$reason previously_zoomed=$bubbleVisible" }
        if (readerContinuity != null && !atTarget()) return
        if (!zoomMode.active || fixed || diagnostics) {
            showLauncher(message)
            return
        }
        if (readerContinuity != null && reading != null) invalidateOverlayFrame()
        if (windows.modeLauncherBounds() == null) {
            window {
                addModeLauncher()
                val generation = windowGeneration
                val modeToken = zoomMode.token
                windows.afterModeLauncherLayout {
                    if (accepts(generation, modeToken) && !busy) showModeWaiting(message, reason)
                }
            }
            return
        }
        val modeBounds = windows.modeLauncherBounds()
        modeContentAvoid = modeBounds
        bubbleVisible = false
        window {
            windows.modeOutsideWatcher(null)
            windows.clear(keepModeLauncher = true)
            reading?.let { selected ->
                installSelectors(selected, modeBounds)
            }
            val edgeLauncher = !demo
            val bounds = if (edgeLauncher) Box(0, 0, screen.width, screen.height) else launcherArea()
            windows.launcher(bounds, message, edgeLauncher, active = true) { releaseZoomMode() }
            windows.modeLauncherPending(recognitionIndicator.pending)
        }
    }

    private fun addModeLauncher(message: Int? = null) {
        val edgeLauncher = !demo
        val bounds = if (edgeLauncher) Box(0, 0, screen.width, screen.height) else launcherArea()
        windows.launcher(bounds, message, edgeLauncher, active = true) { releaseZoomMode() }
        windows.modeLauncherPending(recognitionIndicator.pending)
    }

    private fun releaseZoomMode() {
        if (!zoomMode.active) return
        zoomMode.disable()
        windowGeneration++
        busy = false
        checking = false
        pageFollow.reset()
        recovery.reset()
        indicateRecognition { reset() }
        confirmedReader = null
        interruptWork()
        modeContentAvoid = null
        bubbleVisible = false
        recycleReading("zoom_disabled")
        showLauncher()
    }

    private fun recycleReading(reason: String = "reset") {
        val previous = reading ?: return
        log("reading_discard") { "reason=$reason" }
        previous.page.cancelSelection(reason)
        reading = null
        if (!previous.shot.bitmap.isRecycled) previous.shot.bitmap.recycle()
    }

    private fun confirmBookWindow(target: Foreground): ReaderWindow? =
        confirmPageTurnWindow(bookTurn, zoomMode.mode, readerContinuity?.isReader(target.pkg, target.activity) == true) {
            bookWindow(target)
        }

    private fun bookWindow(target: Foreground): ReaderWindow? =
        runCatching { BookLivePageTurnService.readerWindow(target.pkg, target.activity) }.getOrNull()

    private fun turnPage(selected: Reading) {
        if (selected.page.awaitingFrame || !zoomMode.mode.allowsPageTurn || !atTarget()) return
        selected.page.cancelSelection("page_turn")
        val target = checkNotNull(foreground)
        val demoToken = if (demo && Build.VERSION.SDK_INT != 23) DemoActivity.currentPageToken() else null
        val reader = confirmedReader?.takeIf { bookTurn && bookWindow(target) === it }
        val point = if (reader == null) null else bookTapPoint()
        if (demoToken == null && (reader == null || point == null)) {
            log("page_turn_fallback") { "confirmed_window=${reader != null} tap_point=${point != null}" }
            showLauncher()
            return
        }

        val source = frames ?: return
        val stamp = foregroundTime
        val modeToken = zoomMode.refresh()
        val generation = ++windowGeneration
        val attempt = PageTurnAttempt()
        indicateRecognition { waiting() }
        busy = true
        checking = false
        if (readerContinuity == null) recycleReading()
        modeContentAvoid = null
        bubbleVisible = false
        window { windows.clear(keepModeLauncher = true) }
        main.postDelayed({
            requestPageFrame(source, target, stamp, generation, modeToken, "page_turn") { current, _ ->
                if (!atTarget()) return@requestPageFrame
                val valid = foreground == target && foregroundTime == stamp &&
                    (demoToken != null || reader != null && bookWindow(target) === reader &&
                        point != null && point == bookTapPoint() &&
                        current?.modeButton?.contains(point.x, point.y) == false)
                val samePage = if (demoToken != null) selected.shot.signature.matches(current)
                    else selected.shot.signature.matchesForTurn(current)
                var sent = false
                attempt.complete(samePage, valid) {
                    if (demoToken != null) DemoActivity.turnPage(demoToken)
                    else if (reader != null && point != null) {
                        sent = runCatching { BookLivePageTurnService.send(reader, area, point) }.getOrDefault(false)
                    }
                }
                if (readerContinuity != null) {
                    if (sent) {
                        recycleReading("page_turn")
                        recovery.invalidate()
                    } else if (!samePage) {
                        retryReading()
                        return@requestPageFrame
                    }
                }
                showLauncher()
            }
        }, 120)
    }

    private fun bookTapPoint(): PageTurnPoint? {
        val systemLeft = if (Build.VERSION.SDK_INT >= 30) {
            manager.maximumWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemGestures()).left
        } else 0
        return pageTurnPoint(area, maxOf(dp(24), systemLeft - area.left + 1))
    }

    private fun checkPage() {
        val generation = windowGeneration
        val fixedPage = if (fixed) reading?.shot?.signature else null
        val modeToken = if (zoomMode.active && !fixed && !diagnostics) zoomMode.token else null
        val covered = windows.contentBounds()
        if (covered.isEmpty() && modeToken == null) return
        val source = frames ?: return
        val consentedTarget = foreground ?: return
        val stamp = foregroundTime
        checking = true
        requestPageFrame(source, consentedTarget, stamp, generation, modeToken, "monitor") { signature, _ ->
            checking = false
            if (!atTarget()) return@requestPageFrame
            val ignored = covered + windows.contentBounds()
            val unavailable = fixedPage == null && (signature == null || signature.isBlackOutside(ignored))
            signature?.traceFrame?.event("monitor_result",
                "result=${if (unavailable) "black" else "ready"} covered=${ignored.take(6)}")
            checkAfter = SystemClock.elapsedRealtime() + PAGE_POLL_MS
            if (fixedPage != null) {
                if (!fixedPage.matches(signature, ignored)) showLauncher()
                return@requestPageFrame
            }
            if (unavailable || signature == null) {
                if (readerContinuity != null) {
                    if (reading?.page?.awaitingFrame == false ||
                        reading == null && !pageFollow.active && !recovery.required) {
                        retryReading()
                    } else {
                        if (!recovery.exhausted) indicateRecognition { waiting() }
                        checkAfter = SystemClock.elapsedRealtime() + recovery.frameUnavailable(PAGE_POLL_MS)
                    }
                } else if (reading != null) {
                    recycleReading()
                    showModeWaiting()
                }
            } else if (reading?.page?.awaitingFrame == true) {
                val held = checkNotNull(reading)
                if (ignored.isEmpty() && pageFollow.restore(held.page, signature)) {
                    resumeHeldPage()
                    return@requestPageFrame
                }
                if (recovery.mayTry(signature, ignored) || held.page.mightMatch(signature, ignored)) {
                    capture(automatic = true, reason = "monitor")
                }
            } else if (needsRecognition(signature, ignored)) {
                capture(automatic = true, reason = "monitor")
            } else {
                recovery.frameAvailable()
                settleIdleRecognition(signature, ignored)
            }
        }
    }

    private fun failure(message: Int) {
        if (!atTarget()) return
        if (fixed || diagnostics) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            showLauncher()
        } else {
            showLauncher(message)
        }
    }

    private inline fun window(action: () -> Unit) {
        try {
            action()
        } catch (_: RuntimeException) {
            stopSession(R.string.capture_failed)
        }
    }

    private fun stopSession(message: Int? = null) {
        if (stopped) return
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        release()
        stopSelf()
    }

    private fun release() {
        if (stopped) return
        stopped = true
        offline?.check("sharing_end")
        offline = null
        if (runningReader === this) runningReader = null
        main.removeCallbacks(monitor)
        runCatching { detector?.cancel() }
        runCatching { windows.clear() }
        recognitionIndicator.reset()
        zoomMode.disable()
        recycleReading("session_end")
        log("session_end") { "" }
        trace?.close()
        main.removeCallbacks(checkContentSize)
        StatusRuntime.detachReader(this)
        if (receiverRegistered) ScreenWatch.remove(this, this)
        val active = projection
        projection = null
        active?.unregisterCallback(projectionCallback)
        active?.stop()
        val source = frames
        frames = null
        worker.post {
            source?.close()
            try {
                detector?.close()
            } finally {
                workerThread.quitSafely()
            }
        }
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }

    @Suppress("DEPRECATION")
    private fun readScreen(): Screen {
        val display = manager.defaultDisplay
        val metrics = DisplayMetrics().also(display::getRealMetrics)
        return Screen(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, display.rotation)
    }

    @Suppress("DEPRECATION")
    private fun launcherArea(): Box {
        val right: Int
        val bottom: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val insets = manager.maximumWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemGestures())
            right = screen.width - insets.right
            bottom = screen.height - insets.bottom
        } else {
            // Older display metrics omit system decorations without reporting which side they occupy.
            val appMetrics = DisplayMetrics().also(manager.defaultDisplay::getMetrics)
            right = appMetrics.widthPixels
            bottom = appMetrics.heightPixels
        }
        return Box(area.left, area.top, minOf(area.right, right).coerceAtLeast(area.left + 1),
            minOf(area.bottom, bottom).coerceAtLeast(area.top + 1))
    }

    private fun usableArea(screen: Screen): Box {
        if (Build.VERSION.SDK_INT >= 30) {
            val insets = manager.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return Box(insets.left, insets.top, screen.width - insets.right, screen.height - insets.bottom)
        }
        return Box(0, dp(24), screen.width, (screen.height - dp(48)).coerceAtLeast(dp(25)))
    }

    private data class Foreground(val pkg: String, val activity: String?)
    private data class Shot(
        val bitmap: Bitmap, val signature: PageSignature, val captureMs: Long, val convertMs: Long
    )
    private data class Reading(val shot: Shot, val page: ReadingPage, val traceId: Long?) {
        val selection: BubbleSelection get() = page.selection
    }

    private inline fun log(event: String, fields: () -> String) {
        trace?.event(event, "window=$windowGeneration operation=${zoomMode.token} reading=${reading?.traceId} ${fields()}")
    }

    internal companion object {
        const val CONSENT = "consent"
        const val DEMO = "demo"
        const val FIXED = "fixed"
        const val DIAGNOSTICS = "diagnostics"
        const val ZOOM_LEVEL = "zoom_level"
        const val SHOW_CONTROLS = "show_controls"
        const val STOP = "stop"
        const val REQUEST_CONFIRM = "request_confirm"
        private var runningReader: ProjectionService? = null
        fun hasReadingSession(): Boolean = runningReader != null
        const val SHARING_ENDED = "sharing_ended"
        const val READER_LAUNCH = "reader_launch"
        const val READER_APP = "reader_app"
        const val RECORD_TRACE = "record_trace"
        const val BOOK_TURN = "book_turn"
        private const val PAUSE_POLL_MS = 1_500L
        private const val LOCKED_POLL_MS = 5_000L
        private const val CONFIRM_WINDOW_MS = 15_000L
        private const val PAGE_POLL_MS = 900L
        // Covers two direct frame timeouts and the first backed-off recovery poll.
        private const val SELECTION_VALID_MS = 8_000L
        private const val PAGE_SETTLE_MS = 200L
        private const val CHANNEL = "projection"
    }
}

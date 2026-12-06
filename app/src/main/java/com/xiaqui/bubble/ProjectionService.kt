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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
        override fun onStop() { stopSession() }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width != screen.width || height != screen.height) stopSession(R.string.restart_rotation)
        }
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { stopSession() }
    }
    private val monitor = object : Runnable {
        override fun run() {
            if (!checkSession()) return
            val front = refreshForeground()
            if (!targetVisible) {
                if (isTarget(front)) {
                    targetVisible = true
                    activeTarget = checkNotNull(front)
                    showLauncher()
                } else if (SystemClock.elapsedRealtime() >= until) {
                    stopSession()
                }
            } else if (!stillAtTarget(front)) {
                stopSession()
            } else if (!busy && zoomMode.active && !fixed && !diagnostics && modeContentAvoid != null &&
                windows.modeLauncherBounds()?.let { it != modeContentAvoid } == true) {
                if (bubbleVisible && reading != null) showBubble() else showModeWaiting()
            } else if (!busy && !checking && pageFollow.observes(fixed && reading != null) &&
                SystemClock.elapsedRealtime() >= checkAfter) {
                checkPage()
            }
            if (!stopped) main.postDelayed(this, 275)
        }
    }

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(WindowManager::class.java)
        usage = getSystemService(UsageStatsManager::class.java)
        windows = BubbleWindows(this, manager)
        workerThread.start()
        worker = Handler(workerThread.looper)
        val off = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff, off, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenOff, off)
        receiverRegistered = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || stopped) {
            stopSession()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY

        try {
            startForeground(1, notification())
            @Suppress("DEPRECATION")
            val consent = intent?.getParcelableExtra<Intent>(CONSENT) ?: error("Missing consent")
            demo = intent.getBooleanExtra(DEMO, false)
            fixed = intent.getBooleanExtra(FIXED, false)
            diagnostics = intent.getBooleanExtra(DIAGNOSTICS, false)
            bookTurn = Build.VERSION.SDK_INT >= 24 && !demo && !fixed && !diagnostics &&
                intent.getBooleanExtra(BOOK_TURN, false)
            showControls = intent.getBooleanExtra(SHOW_CONTROLS, false)
            zoomScale = ZoomLevels.scale(intent.getIntExtra(ZOOM_LEVEL, ZoomLevels.DEFAULT_INDEX))
            if (!checkSession()) return START_NOT_STICKY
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
            until = SystemClock.elapsedRealtime() + 60_000
            eventStart = System.currentTimeMillis() - 2_000
            main.post(monitor)
        } catch (_: RuntimeException) {
            stopSession(R.string.capture_failed)
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::screen.isInitialized && screen != readScreen()) stopSession(R.string.restart_rotation)
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun notification(): Notification {
        val notifications = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(this, 1, Intent(this, ProjectionService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)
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
        val since = maxOf(minOf(eventStart, now), now - 3_000)
        val events = usage.queryEvents(since, now) ?: return null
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

    private fun stillAtTarget(front: Foreground?) =
        isTarget(front) && (demo || front?.pkg == activeTarget?.pkg)

    private fun checkSession(): Boolean {
        if (stopped) return false
        if (!Settings.canDrawOverlays(this) || !hasUsageAccess() ||
            !getSystemService(PowerManager::class.java).isInteractive ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            stopSession()
            return false
        }
        if (::screen.isInitialized && screen != readScreen()) {
            stopSession(R.string.restart_rotation)
            return false
        }
        return true
    }

    private fun showLauncher(message: Int? = null) {
        if (stopped) return
        windowGeneration++
        busy = false
        checking = false
        checkAfter = SystemClock.elapsedRealtime() + PAGE_POLL_MS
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

    private fun capture(automatic: Boolean = false) {
        if (busy || !checkSession()) return
        val normalMode = !fixed && !diagnostics
        if (automatic && normalMode && !zoomMode.active) return
        if (!stillAtTarget(refreshForeground())) {
            stopSession()
            return
        }
        val source = frames ?: return
        val modeToken = if (!normalMode) null else if (automatic) zoomMode.refresh() else zoomMode.enable()
        if (!automatic && bookTurn) {
            val target = checkNotNull(foreground)
            // A manual zoom with the opt-in checked confirms the current reading window.
            confirmedReader = bookWindow(target)
        }
        val started = SystemClock.elapsedRealtime()
        busy = true
        checking = false
        val generation = ++windowGeneration
        recycleReading()
        modeContentAvoid = null
        bubbleVisible = false
        var candidateCovered = emptyList<Box>()
        window {
            windows.clear(keepModeLauncher = automatic && normalMode)
            candidateCovered = windows.currentBounds()
        }
        main.postDelayed({
            if (!accepts(generation, modeToken)) return@postDelayed
            if (!checkSession() || !stillAtTarget(refreshForeground())) {
                stopSession()
                return@postDelayed
            }
            val target = checkNotNull(foreground)
            val stamp = foregroundTime
            worker.post {
                if (stopped) return@post
                if (automatic) {
                    source.request { image ->
                        val candidate = runCatching {
                            if (canReadFrame(target, stamp, generation, modeToken)) image?.signature() else null
                        }.getOrNull()
                        if (candidate == null || !pageFollow.changed(candidate, candidateCovered)) {
                            main.post { if (accepts(generation, modeToken)) showLauncher() }
                        } else {
                            main.post {
                                if (!accepts(generation, modeToken)) return@post
                                // Recognition needs the real pixels under the mode button. Keep this
                                // unavoidable hidden interval to the settled clean-frame request only.
                                window { windows.clear() }
                                worker.postDelayed({
                                    requestShot(source, started, target, stamp, candidate, generation,
                                        modeToken, candidateCovered)
                                }, PAGE_SETTLE_MS)
                            }
                        }
                    }
                } else requestShot(source, started, target, stamp, generation = generation, modeToken = modeToken)
            }
        }, 120)
    }

    private fun requestShot(
        source: CaptureFrames, started: Long, target: Foreground, stamp: Long,
        candidate: PageSignature? = null, generation: Int, modeToken: Int?,
        candidateCovered: List<Box> = emptyList()
    ) {
        if (stopped) return
        source.request { image ->
            val shot = runCatching {
                if (!accepts(generation, modeToken) ||
                    !canReadFrame(target, stamp, generation, modeToken)) return@runCatching null
                val arrived = SystemClock.elapsedRealtime()
                val signature = image?.signature() ?: return@runCatching null
                if (signature.isBlack || candidate != null &&
                    !pageFollow.ready(candidate, signature, candidateCovered))
                    return@runCatching null
                Shot(image.toBitmap(), signature, arrived - started, SystemClock.elapsedRealtime() - arrived)
            }.getOrNull()
            // Let CaptureFrames release its current reader before analyze requests a new one.
            worker.post {
                if (!accepts(generation, modeToken) ||
                    !canReadFrame(target, stamp, generation, modeToken)) shot?.bitmap?.recycle()
                else if (shot == null) main.post {
                    if (accepts(generation, modeToken)) {
                        if (candidate == null) failure(R.string.capture_failed) else showLauncher()
                    }
                }
                else {
                    if (modeToken != null) main.post {
                        if (accepts(generation, modeToken)) {
                            pageFollow.submitted(shot.signature)
                            showBusyModeLauncher()
                        }
                    }
                    analyze(shot, source, started, target, stamp, automatic = candidate != null,
                        generation = generation, modeToken = modeToken)
                }
            }
        }
    }

    private fun canReadFrame(
        target: Foreground, stamp: Long, generation: Int, modeToken: Int? = null
    ): Boolean {
        if (stopped) return false
        if (!runCatching { departedSince(target, stamp) }.getOrDefault(true)) return true
        main.post { if (accepts(generation, modeToken)) stopSession() }
        return false
    }

    private fun accepts(generation: Int, modeToken: Int?): Boolean =
        !stopped && generation == windowGeneration && (modeToken == null || zoomMode.accepts(modeToken))

    // Check newly reported activity changes again on the worker before copying and using pixels.
    private fun departedSince(target: Foreground, stamp: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now < stamp || !hasUsageAccess()) return true
        val events = usage.queryEvents(maxOf(stamp, now - 3_000), now) ?: return true
        val event = UsageEvents.Event()
        while (events.hasNextEvent() && events.getNextEvent(event)) {
            if (event.timeStamp <= stamp) continue
            @Suppress("DEPRECATION")
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    if (event.packageName != target.pkg || demo && event.className != target.activity) return true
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
        automatic: Boolean, generation: Int, modeToken: Int?
    ) {
        val result = try {
            if (fixed) {
                val w = shot.bitmap.width
                val h = shot.bitmap.height
                Detection(listOf(Bubble(Box(w / 3, h * 2 / 5, w * 2 / 3, h * 3 / 5))))
            } else {
                val initStart = SystemClock.elapsedRealtime()
                val existing = detector
                val active = existing ?: Detector(assets).also { detector = it }
                if (stopped) null else active.detect(shot.bitmap,
                    if (existing == null) SystemClock.elapsedRealtime() - initStart else 0)
            }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
        if (!accepts(generation, modeToken) ||
            runCatching { departedSince(target, requestStamp) }.getOrDefault(true)) {
            shot.bitmap.recycle()
            if (!stopped && accepts(generation, modeToken)) main.post {
                if (accepts(generation, modeToken)) stopSession()
            }
            return
        }
        if (result == null || result.bubbles.isEmpty()) {
            shot.bitmap.recycle()
            main.post {
                if (accepts(generation, modeToken)) {
                    if (automatic) showLauncher()
                    else failure(if (result == null) R.string.detector_failed else R.string.no_bubbles)
                }
            }
            return
        }

        val orderStarted = SystemClock.elapsedRealtime()
        val sorted = panelReadingOrder(result.bubbles, shot.bitmap.width, shot.bitmap.height, shot.bitmap::getPixel)
        val verifyStarted = SystemClock.elapsedRealtime()
        val orderMs = verifyStarted - orderStarted
        fun completeVerification(samePage: Boolean, departed: Boolean, verifyMs: Long) {
            if (!accepts(generation, modeToken)) {
                shot.bitmap.recycle()
            } else if (departed || !checkSession() || !stillAtTarget(refreshForeground())) {
                shot.bitmap.recycle()
                stopSession()
            } else if (!samePage) {
                shot.bitmap.recycle()
                showLauncher()
            } else {
                showResult(shot, sorted, result, started, orderMs, verifyMs, modeToken)
            }
        }
        // Keep the release button stable when its masked samples cannot affect the former full-frame
        // decision. Borderline frames get the same clean confirmation used before this change.
        main.post {
            if (!accepts(generation, modeToken)) {
                shot.bitmap.recycle()
                return@post
            }
            var covered = emptyList<Box>()
            window {
                windows.clear(keepModeLauncher = modeToken != null)
                covered = windows.currentBounds()
            }
            worker.postDelayed({
                if (!accepts(generation, modeToken)) {
                    shot.bitmap.recycle()
                    return@postDelayed
                }
                source.request { image ->
                    val departed = !accepts(generation, modeToken) ||
                        runCatching { departedSince(target, requestStamp) }.getOrDefault(true)
                    val current = if (departed) null else runCatching { image?.signature() }.getOrNull()
                    val verifyMs = SystemClock.elapsedRealtime() - verifyStarted
                    main.post verify@{
                        if (!accepts(generation, modeToken)) {
                            shot.bitmap.recycle()
                            return@verify
                        }
                        when (shot.signature.maskedMatch(current, covered + windows.currentBounds())) {
                            MaskedPageMatch.SAME -> completeVerification(true, departed, verifyMs)
                            MaskedPageMatch.CHANGED -> completeVerification(false, departed, verifyMs)
                            MaskedPageMatch.NEEDS_CLEAN_FRAME -> {
                                window { windows.clear() }
                                worker.postDelayed({
                                    if (!accepts(generation, modeToken)) {
                                        shot.bitmap.recycle()
                                        return@postDelayed
                                    }
                                    source.request clean@{ cleanImage ->
                                        val cleanDeparted = !accepts(generation, modeToken) ||
                                            runCatching { departedSince(target, requestStamp) }.getOrDefault(true)
                                        val clean = if (cleanDeparted) null
                                            else runCatching { cleanImage?.signature() }.getOrNull()
                                        val cleanVerifyMs = SystemClock.elapsedRealtime() - verifyStarted
                                        main.post {
                                            completeVerification(shot.signature.matches(clean),
                                                cleanDeparted, cleanVerifyMs)
                                        }
                                    }
                                }, 120)
                            }
                        }
                    }
                }
            }, 120)
        }
    }

    private fun showResult(
        shot: Shot, sorted: List<Bubble>, result: Detection, started: Long, orderMs: Long,
        verifyMs: Long, modeToken: Int?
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
            main.postDelayed({ showLauncher() }, 2500)
        } else {
            if (modeToken != null && !zoomMode.accepts(modeToken)) {
                shot.bitmap.recycle()
                return
            }
            recycleReading()
            reading = Reading(shot, BubbleSelection(sorted))
            checkAfter = SystemClock.elapsedRealtime() + 600
            showBubble()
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
        if (!checkSession() || !stillAtTarget(refreshForeground())) {
            stopSession()
            return
        }
        if (normalMode && windows.modeLauncherBounds() == null) {
            window {
                addModeLauncher()
                windows.afterModeLauncherLayout {
                    if (reading === selected && zoomMode.active && !busy) showBubble()
                }
            }
            busy = false
            return
        }
        val modeBounds = if (normalMode) windows.modeLauncherBounds() else null
        modeContentAvoid = modeBounds
        bubbleVisible = true
        window {
            if (normalMode) windows.modeOutsideWatcher(null)
            windows.clear(keepModeLauncher = normalMode)
            if (normalMode) {
                windows.selectors(area, selected.selection.bubbles, modeBounds) {
                    selectBubble(selected, it)
                }
            } else {
                windows.outsideWatcher(area) {
                    if (reading === selected && !busy) showLauncher()
                }
            }
            windows.zoom(area, selected.shot.bitmap, selected.selection.current,
                selected.selection.hasPrevious, zoomScale, !normalMode || showControls,
                modeBounds, {
                    selected.selection.previous()
                    showBubble()
                }, {
                    if (reading === selected && !busy) {
                        if (selected.selection.next()) showBubble()
                        else if (!fixed && !diagnostics) turnPage(selected)
                        else showLauncher()
                    }
                }, {
                    if (reading === selected && !busy) {
                        if (normalMode) releaseZoomMode() else {
                            pageFollow.reset()
                            confirmedReader = null
                            showLauncher()
                        }
                    }
                })
            if (normalMode) {
                addModeLauncher()
                windows.modeOutsideWatcher {
                    if (reading === selected && zoomMode.active && !busy) showModeWaiting()
                }
            }
        }
        busy = false
    }

    /** Reuse the held bitmap only after a strict capture proves the unoccluded page is unchanged. */
    private fun selectBubble(selected: Reading, index: Int) {
        if (reading !== selected || !zoomMode.active || busy || index !in selected.selection.bubbles.indices)
            return
        val source = frames ?: return
        val target = foreground ?: return
        val stamp = foregroundTime
        val modeToken = zoomMode.refresh()
        val generation = ++windowGeneration
        busy = true
        checking = false
        // The cached bitmap can only be reused after checking every sampled page pixel. An overlay
        // mask cannot recover content hidden by the button, so this strict path briefly hides it.
        modeContentAvoid = null
        window { windows.clear() }
        main.postDelayed({
            if (!accepts(generation, modeToken)) return@postDelayed
            if (!checkSession() || !stillAtTarget(refreshForeground())) {
                stopSession()
                return@postDelayed
            }
            worker.post {
                source.request { image ->
                    val departed = !accepts(generation, modeToken) ||
                        !canReadFrame(target, stamp, generation, modeToken)
                    val signature = if (departed) null else runCatching { image?.signature() }.getOrNull()
                    main.post {
                        if (!accepts(generation, modeToken)) return@post
                        // Direct selection reuses old pixels, so reject even a small text-only page change.
                        val samePage = selected.shot.signature.matchesForTurn(signature)
                        if (departed || !checkSession() || !stillAtTarget(refreshForeground())) {
                            stopSession()
                        } else if (reading !== selected || signature == null || signature.isBlack) {
                            busy = false
                            recycleReading()
                            showModeWaiting()
                        } else if (!samePage) {
                            val queued = pageFollow.noteKnownChange()
                            busy = false
                            recycleReading()
                            if (queued) capture(automatic = true) else showModeWaiting()
                        } else {
                            busy = false
                            selected.selection.select(index)
                            showBubble()
                        }
                    }
                }
            }
        }, 120)
    }

    private fun showModeWaiting(message: Int? = null) {
        if (!zoomMode.active || fixed || diagnostics) {
            showLauncher(message)
            return
        }
        if (windows.modeLauncherBounds() == null) {
            window {
                addModeLauncher()
                windows.afterModeLauncherLayout {
                    if (zoomMode.active && !busy) showModeWaiting(message)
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
                windows.selectors(area, selected.selection.bubbles, modeBounds) {
                    selectBubble(selected, it)
                }
            }
            val edgeLauncher = !demo
            val bounds = if (edgeLauncher) Box(0, 0, screen.width, screen.height) else launcherArea()
            windows.launcher(bounds, message, edgeLauncher, active = true) { releaseZoomMode() }
        }
    }

    private fun addModeLauncher() {
        val edgeLauncher = !demo
        val bounds = if (edgeLauncher) Box(0, 0, screen.width, screen.height) else launcherArea()
        windows.launcher(bounds, null, edgeLauncher, active = true) { releaseZoomMode() }
    }

    private fun showBusyModeLauncher() {
        if (!zoomMode.active || fixed || diagnostics) return
        window {
            modeContentAvoid = null
            bubbleVisible = false
            windows.clear(keepModeLauncher = true)
            addModeLauncher()
        }
    }

    private fun releaseZoomMode() {
        if (!zoomMode.active) return
        zoomMode.disable()
        windowGeneration++
        busy = false
        checking = false
        pageFollow.reset()
        confirmedReader = null
        modeContentAvoid = null
        bubbleVisible = false
        recycleReading()
        showLauncher()
    }

    private fun recycleReading() {
        val previous = reading ?: return
        reading = null
        if (!previous.shot.bitmap.isRecycled) previous.shot.bitmap.recycle()
    }

    private fun bookWindow(target: Foreground): ReaderWindow? =
        runCatching { BookLivePageTurnService.readerWindow(target.pkg, target.activity) }.getOrNull()

    private fun turnPage(selected: Reading) {
        if (!checkSession() || !stillAtTarget(refreshForeground())) {
            stopSession()
            return
        }
        val target = checkNotNull(foreground)
        val demoToken = if (demo && Build.VERSION.SDK_INT != 23) DemoActivity.currentPageToken() else null
        val reader = confirmedReader?.takeIf { bookTurn && bookWindow(target) === it }
        val point = if (reader == null) null else bookTapPoint()
        if (demoToken == null && (reader == null || point == null)) {
            showLauncher()
            return
        }

        val source = frames ?: return
        val stamp = foregroundTime
        val generation = ++windowGeneration
        val attempt = PageTurnAttempt()
        busy = true
        checking = false
        reading = null
        if (!selected.shot.bitmap.isRecycled) selected.shot.bitmap.recycle()
        // Coordinate page turns require the same full strict comparison as direct selection.
        modeContentAvoid = null
        bubbleVisible = false
        window { windows.clear() }
        worker.postDelayed({
            if (!canReadFrame(target, stamp, generation)) return@postDelayed
            source.request { image ->
                val current = runCatching {
                    if (canReadFrame(target, stamp, generation)) image?.signature() else null
                }.getOrNull()
                main.post {
                    if (stopped || generation != windowGeneration) return@post
                    if (!checkSession() || !stillAtTarget(refreshForeground())) {
                        stopSession()
                        return@post
                    }
                    val valid = foreground == target && foregroundTime == stamp &&
                        (demoToken != null || reader != null && bookWindow(target) === reader &&
                            point == bookTapPoint())
                    val samePage = if (demoToken != null) selected.shot.signature.matches(current)
                        else selected.shot.signature.matchesForTurn(current)
                    attempt.complete(samePage, valid) {
                        if (demoToken != null) DemoActivity.turnPage(demoToken)
                        else if (reader != null && point != null) {
                            runCatching { BookLivePageTurnService.send(reader, area, point) }
                        }
                    }
                    // Gestures and their callbacks do not advance the recognition state.
                    showLauncher()
                }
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
        val covered = windows.currentBounds()
        if (covered.isEmpty()) return
        val source = frames ?: return
        val consentedTarget = foreground ?: return
        val stamp = foregroundTime
        checking = true
        worker.post {
            if (stopped) return@post
            source.request { image ->
                val signature = runCatching {
                    if (canReadFrame(consentedTarget, stamp, generation)) image?.signature() else null
                }.getOrNull()
                main.post complete@{
                    if (stopped || generation != windowGeneration) return@complete
                    checking = false
                    if (!checkSession() || !stillAtTarget(refreshForeground())) {
                        stopSession()
                        return@complete
                    }
                    // Mask both observed positions if navigation happened while a frame was arriving.
                    val nextCovered = windows.currentBounds()
                    if (nextCovered.isEmpty()) return@complete
                    val ignored = covered + nextCovered
                    checkAfter = SystemClock.elapsedRealtime() + PAGE_POLL_MS
                    if (fixedPage != null) {
                        if (!fixedPage.matches(signature, ignored)) showLauncher()
                    } else if (pageFollow.changed(signature, ignored)) {
                        capture(automatic = true)
                    } else if ((signature == null || signature.isBlack) && reading != null) {
                        recycleReading()
                        showModeWaiting()
                    }
                }
            }
        }
    }

    private fun failure(message: Int) {
        if (!checkSession() || !stillAtTarget(refreshForeground())) {
            stopSession()
            return
        }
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
        main.removeCallbacksAndMessages(null)
        runCatching { detector?.cancel() }
        runCatching { windows.clear() }
        zoomMode.disable()
        recycleReading()
        if (receiverRegistered) unregisterReceiver(screenOff)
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
    private data class Screen(val width: Int, val height: Int, val dpi: Int, val rotation: Int)
    private data class Shot(
        val bitmap: Bitmap, val signature: PageSignature, val captureMs: Long, val convertMs: Long
    )
    private data class Reading(val shot: Shot, val selection: BubbleSelection)

    internal companion object {
        const val CONSENT = "consent"
        const val DEMO = "demo"
        const val FIXED = "fixed"
        const val DIAGNOSTICS = "diagnostics"
        const val ZOOM_LEVEL = "zoom_level"
        const val SHOW_CONTROLS = "show_controls"
        const val STOP = "stop"
        const val BOOK_TURN = "book_turn"
        private const val PAGE_POLL_MS = 900L
        private const val PAGE_SETTLE_MS = 200L
        private const val CHANNEL = "projection"
    }
}

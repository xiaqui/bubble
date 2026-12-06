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
    private var readerProbe = false
    private var probeTrial: ReaderActionTrial? = null
    private var probeResultWindow: ReaderWindow? = null
    private var confirmedReader: ReaderWindow? = null
    private var legacyReader: Foreground? = null
    private var legacyReaderTime = 0L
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
    private var windowGeneration = 0
    private var reading: Reading? = null
    private var displayedAt: Box? = null
    private var displayedGuide: Box? = null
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
            } else {
                if (legacyReader != null && !legacyReaderIsCurrent()) {
                    legacyReader = null
                    displayedGuide = null
                    window { windows.clearPageGuide() }
                }
                val resultWindow = probeResultWindow
                if (resultWindow != null && probeWindow(front) !== resultWindow) showLauncher(R.string.probe_unknown)
                if (!stopped && !busy && !checking && pageFollow.observes(fixed && reading != null) &&
                    SystemClock.elapsedRealtime() >= checkAfter) {
                    checkPage()
                }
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
            readerProbe = Build.VERSION.SDK_INT == 23 && !demo && !fixed && !diagnostics &&
                intent.getBooleanExtra(READER_PROBE, false)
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
        reading = null
        probeTrial = null
        probeResultWindow = null
        displayedGuide = null
        windowGeneration++
        busy = false
        checking = false
        checkAfter = SystemClock.elapsedRealtime() + PAGE_POLL_MS
        val probe = if (readerProbe) ::inspectReaderAction else null
        window { displayedAt = windows.launcher(area, message, probe) { capture() } }
    }

    private fun capture(automatic: Boolean = false) {
        if (busy || !checkSession()) return
        if (!stillAtTarget(refreshForeground())) {
            stopSession()
            return
        }
        val source = frames ?: return
        probeTrial = null
        probeResultWindow = null
        if (!automatic && bookTurn) {
            val target = checkNotNull(foreground)
            // A manual zoom with the opt-in checked confirms the current reading window.
            confirmedReader = bookWindow(target)
        }
        if (!automatic && Build.VERSION.SDK_INT == 23 && !fixed && !diagnostics) {
            legacyReader = foreground?.takeIf { !it.activity.isNullOrBlank() }
            legacyReaderTime = foregroundTime
        }
        val started = SystemClock.elapsedRealtime()
        busy = true
        checking = false
        windowGeneration++
        window { windows.clear() }
        main.postDelayed({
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
                            if (canReadFrame(target, stamp)) image?.signature() else null
                        }.getOrNull()
                        if (candidate == null || !pageFollow.changed(candidate)) {
                            main.post { showLauncher() }
                        } else {
                            worker.postDelayed({
                                requestShot(source, started, target, stamp, candidate)
                            }, PAGE_SETTLE_MS)
                        }
                    }
                } else requestShot(source, started, target, stamp)
            }
        }, 120)
    }

    private fun requestShot(
        source: CaptureFrames, started: Long, target: Foreground, stamp: Long, candidate: PageSignature? = null
    ) {
        if (stopped) return
        source.request { image ->
            val shot = runCatching {
                if (!canReadFrame(target, stamp)) return@runCatching null
                val arrived = SystemClock.elapsedRealtime()
                val signature = image?.signature() ?: return@runCatching null
                if (signature.isBlack || candidate != null && !pageFollow.ready(candidate, signature))
                    return@runCatching null
                Shot(image.toBitmap(), signature, arrived - started, SystemClock.elapsedRealtime() - arrived)
            }.getOrNull()
            // Let CaptureFrames release its current reader before analyze requests a new one.
            worker.post {
                if (!canReadFrame(target, stamp)) shot?.bitmap?.recycle()
                else if (shot == null) main.post {
                    if (candidate == null) failure(R.string.capture_failed) else showLauncher()
                }
                else {
                    if (!fixed && !diagnostics) pageFollow.submitted(shot.signature)
                    analyze(shot, source, started, target, stamp, automatic = candidate != null)
                }
            }
        }
    }

    private fun canReadFrame(target: Foreground, stamp: Long): Boolean {
        if (stopped) return false
        if (!runCatching { departedSince(target, stamp) }.getOrDefault(true)) return true
        main.post { stopSession() }
        return false
    }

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
        shot: Shot, source: CaptureFrames, started: Long, target: Foreground, requestStamp: Long, automatic: Boolean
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
        if (stopped || runCatching { departedSince(target, requestStamp) }.getOrDefault(true)) {
            shot.bitmap.recycle()
            main.post { stopSession() }
            return
        }
        if (result == null || result.bubbles.isEmpty()) {
            shot.bitmap.recycle()
            main.post {
                if (automatic) showLauncher()
                else failure(if (result == null) R.string.detector_failed else R.string.no_bubbles)
            }
            return
        }

        val orderStarted = SystemClock.elapsedRealtime()
        val sorted = panelReadingOrder(result.bubbles, shot.bitmap.width, shot.bitmap.height, shot.bitmap::getPixel)
        val verifyStarted = SystemClock.elapsedRealtime()
        val orderMs = verifyStarted - orderStarted
        // Both display modes leave the overlay hidden until a fresh frame agrees with the original page.
        source.request { image ->
            val departed = stopped || runCatching { departedSince(target, requestStamp) }.getOrDefault(true)
            val current = if (departed) null else runCatching { image?.signature() }.getOrNull()
            val samePage = shot.signature.matches(current)
            val verifyMs = SystemClock.elapsedRealtime() - verifyStarted
            main.post {
                if (departed || !checkSession() || !stillAtTarget(refreshForeground())) {
                    shot.bitmap.recycle()
                    stopSession()
                } else if (!samePage) {
                    shot.bitmap.recycle()
                    showLauncher()
                } else {
                    showResult(shot, sorted, result, started, orderMs, verifyMs)
                }
            }
        }
    }

    private fun showResult(
        shot: Shot, sorted: List<Bubble>, result: Detection, started: Long, orderMs: Long, verifyMs: Long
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
            reading = Reading(shot, BubbleSelection(sorted))
            checkAfter = SystemClock.elapsedRealtime() + 600
            showBubble()
        }
    }

    private fun showBubble() {
        val selected = reading ?: return
        if (!checkSession() || !stillAtTarget(refreshForeground())) {
            stopSession()
            return
        }
        window {
            val zoom = windows.zoom(area, selected.shot.bitmap, selected.selection.current,
                selected.selection.hasPrevious, zoomScale, {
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
                        pageFollow.reset()
                        confirmedReader = null
                        legacyReader = null
                        showLauncher()
                    }
                }, {
                    if (reading === selected && !busy) showLauncher()
                })
            displayedAt = zoom
            displayedGuide = null
            if (Build.VERSION.SDK_INT == 23) {
                val guide = legacyPageGuide(Build.VERSION.SDK_INT, legacyReaderIsCurrent(),
                    selected.selection.isLast, area, zoom, dp(104).coerceAtMost(area.width / 5),
                    dp(44), legacyGuideLeftGuard())
                displayedGuide = guide?.takeIf(windows::pageGuide)
            }
        }
        busy = false
    }

    private fun legacyReaderIsCurrent(): Boolean =
        legacyReader != null && legacyReader == foreground && legacyReaderTime == foregroundTime

    @Suppress("DEPRECATION")
    private fun legacyGuideLeftGuard(): Int {
        val appMetrics = DisplayMetrics().also(manager.defaultDisplay::getMetrics)
        // App metrics give the total horizontal system inset, but do not identify its side.
        return (screen.width - appMetrics.widthPixels).coerceAtLeast(0) + dp(12)
    }

    private fun probeWindow(target: Foreground?): ReaderWindow? {
        if (!readerProbe || target == null) return null
        return runCatching { BookLivePageTurnService.probeWindow(target.pkg, target.activity) }.getOrNull()
    }

    private fun inspectReaderAction() {
        if (!readerProbe || busy || !checkSession()) return
        val target = refreshForeground()
        if (!stillAtTarget(target)) {
            stopSession()
            return
        }
        val reader = probeWindow(target)
        if (target == null || reader == null) {
            showLauncher(R.string.probe_unknown)
            return
        }
        withProbePage(target) { page, stillCurrent ->
            val valid = canInspectReaderProbe(readerProbe, reader, probeWindow(foreground), page)
            val result = if (valid) runCatching { BookLivePageTurnService.probe(reader, area) }.getOrNull()
                else null
            if (page != null && result != null && stillCurrent() && probeWindow(foreground) === reader) {
                showProbeResult(reader, page, result)
            } else {
                showLauncher(R.string.probe_unknown)
            }
        }
    }

    private fun showProbeResult(reader: ReaderWindow, page: PageSignature, result: ReaderActionProbeResult) {
        val trial = result.candidate?.let { ReaderActionTrial(reader, page, it) }
        probeTrial = trial
        probeResultWindow = reader
        busy = false
        checkAfter = SystemClock.elapsedRealtime() + PAGE_POLL_MS
        val generation = windowGeneration
        val cancel = { if (windowGeneration == generation) showLauncher() }
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (trial != null) {
            for (direction in trial.candidate.directions) {
                val label = when (direction) {
                    ReaderDirection.LEFT -> R.string.probe_try_left
                    ReaderDirection.RIGHT -> R.string.probe_try_right
                }
                actions.add(label to { runReaderAction(trial, direction) })
            }
        }
        actions.add(R.string.probe_cancel to cancel)
        window {
            displayedAt = windows.readerControls(area, probeDetail(result), actions, cancel)
        }
    }

    private fun probeDetail(result: ReaderActionProbeResult): String = buildString {
        append(getString(when (result.reason) {
            ProbeReason.WINDOW -> R.string.probe_unknown
            ProbeReason.ROOT -> R.string.probe_no_root
            ProbeReason.INCOMPLETE -> R.string.probe_incomplete
            ProbeReason.NO_ACTIONS -> R.string.probe_no_actions
            ProbeReason.NO_HORIZONTAL -> R.string.probe_no_horizontal
            ProbeReason.CLASS -> R.string.probe_class_mismatch
            ProbeReason.AREA -> R.string.probe_too_small
            ProbeReason.MULTIPLE -> R.string.probe_multiple
            ProbeReason.UNIQUE -> R.string.probe_one_candidate
        }))
        for ((group, count) in result.groups) {
            append('\n')
            append(getString(R.string.probe_group, group.type, group.area, group.action, count))
        }
        if (result.omitted > 0) {
            append('\n')
            append(getString(R.string.probe_omitted, result.omitted))
        }
    }

    private fun runReaderAction(trial: ReaderActionTrial, direction: ReaderDirection) {
        if (probeTrial !== trial || busy || !checkSession()) return
        val target = refreshForeground()
        if (!stillAtTarget(target)) {
            stopSession()
            return
        }
        if (target == null || probeWindow(target) !== trial.reader) {
            showLauncher(R.string.probe_stale)
            return
        }
        probeTrial = null
        probeResultWindow = null
        withProbePage(target) { page, stillCurrent ->
            val accepted = trial.run(page, probeWindow(foreground), direction) { candidate, chosenDirection ->
                runCatching {
                    BookLivePageTurnService.runProbe(trial.reader, area, candidate, chosenDirection, stillCurrent)
                }.getOrNull()
            }
            val message = when (accepted) {
                true -> R.string.probe_accepted
                false -> R.string.probe_rejected
                null -> R.string.probe_stale
            }
            showLauncher(message)
        }
    }

    private fun withProbePage(target: Foreground, consume: (PageSignature?, () -> Boolean) -> Unit) {
        val source = frames ?: return
        val stamp = foregroundTime
        val generation = ++windowGeneration
        busy = true
        checking = false
        displayedAt = null
        displayedGuide = null
        window { windows.clear() }
        worker.postDelayed({
            if (!canReadFrame(target, stamp)) return@postDelayed
            source.request { image ->
                val signature = runCatching {
                    if (canReadFrame(target, stamp)) image?.signature() else null
                }.getOrNull()
                main.post {
                    if (stopped || generation != windowGeneration || !checkSession()) return@post
                    if (!stillAtTarget(refreshForeground())) {
                        stopSession()
                        return@post
                    }
                    if (foreground != target || foregroundTime != stamp) showLauncher(R.string.probe_stale)
                    else consume(signature) {
                        generation == windowGeneration && checkSession() &&
                            refreshForeground() == target && foregroundTime == stamp
                    }
                }
            }
        }, 120)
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
        window { windows.clear() }
        worker.postDelayed({
            if (!canReadFrame(target, stamp)) return@postDelayed
            source.request { image ->
                val current = runCatching {
                    if (canReadFrame(target, stamp)) image?.signature() else null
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
        val covered = displayedAt ?: return
        val guide = displayedGuide
        val source = frames ?: return
        val consentedTarget = foreground ?: return
        val stamp = foregroundTime
        checking = true
        worker.post {
            if (stopped) return@post
            source.request { image ->
                val signature = runCatching {
                    if (canReadFrame(consentedTarget, stamp)) image?.signature() else null
                }.getOrNull()
                main.post complete@{
                    if (stopped || generation != windowGeneration) return@complete
                    checking = false
                    if (!checkSession() || !stillAtTarget(refreshForeground())) {
                        stopSession()
                        return@complete
                    }
                    // Mask both observed positions if navigation happened while a frame was arriving.
                    val nextCovered = displayedAt ?: return@complete
                    val ignored = covered.union(nextCovered)
                    val nextGuide = displayedGuide
                    val ignoredGuide = if (guide != null && nextGuide != null) guide.union(nextGuide) else guide ?: nextGuide
                    checkAfter = SystemClock.elapsedRealtime() + PAGE_POLL_MS
                    if (fixedPage != null) {
                        if (!fixedPage.matches(signature, ignored)) showLauncher()
                    } else if (pageFollow.changed(signature, ignored, ignoredGuide)) {
                        capture(automatic = true)
                    } else if ((signature == null || signature.isBlack) && reading != null) {
                        showLauncher()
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
        reading = null
        displayedAt = null
        displayedGuide = null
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
        const val STOP = "stop"
        const val BOOK_TURN = "book_turn"
        const val READER_PROBE = "reader_probe"
        private const val PAGE_POLL_MS = 900L
        private const val PAGE_SETTLE_MS = 200L
        private const val CHANNEL = "projection"
    }
}

package com.glassdock.launcher

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fallback foreground service for Fire OS 6 / Fire OS 7 builds where Amazon blocks third-party
 * AccessibilityServices via AmazonA11yAuthorizerCallback.
 *
 * Automatically yields and stops itself whenever [HomeRedirectService] (AccessibilityService) is
 * bound, ensuring Fire OS 8 / Android TV / Google TV devices remain completely unaffected.
 */
class LogcatRedirectService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val overlayActive = AtomicBoolean(false)

    private val keyInterceptor = KeyEventInterceptor(
        scheduler = object : KeyEventInterceptor.DelayScheduler {
            override fun schedule(delayMs: Long, action: () -> Unit): KeyEventInterceptor.Cancellable {
                val runnable = Runnable(action)
                handler.postDelayed(runnable, delayMs)
                return object : KeyEventInterceptor.Cancellable {
                    override fun cancel() {
                        handler.removeCallbacks(runnable)
                    }
                }
            }
        },
        onTrigger = { mapping ->
            WebhookDispatcher.dispatchAsync(mapping.webhookUrl)
        }
    )

    private val homeShortcutInterceptor = KeyEventInterceptor(
        scheduler = object : KeyEventInterceptor.DelayScheduler {
            override fun schedule(delayMs: Long, action: () -> Unit): KeyEventInterceptor.Cancellable {
                val runnable = Runnable(action)
                handler.postDelayed(runnable, delayMs)
                return object : KeyEventInterceptor.Cancellable {
                    override fun cancel() {
                        handler.removeCallbacks(runnable)
                    }
                }
            }
        },
        onTrigger = {
            handler.removeCallbacks(verifyHomeRedirect)
            dismissCoverOverlay()
            HomeRedirectService.launchGlassDock(this)
        }
    )

    private val keySynthesizer = FireOsLogcatFallbackMonitor.KeyPressSynthesizer(
        scheduler = object : KeyEventInterceptor.DelayScheduler {
            override fun schedule(delayMs: Long, action: () -> Unit): KeyEventInterceptor.Cancellable {
                val runnable = Runnable(action)
                handler.postDelayed(runnable, delayMs)
                return object : KeyEventInterceptor.Cancellable {
                    override fun cancel() {
                        handler.removeCallbacks(runnable)
                    }
                }
            }
        },
        nowProvider = { SystemClock.uptimeMillis() },
        onKeyEvent = { action, keyCode, repeatCount ->
            handleSynthesizedKeyEvent(action, keyCode, repeatCount)
        }
    )

    @Volatile
    private var stockLauncherPackages: Set<String> = emptySet()

    private var monitor: FireOsLogcatFallbackMonitor? = null
    private var coverOverlayView: View? = null
    private var coverProgressFill: View? = null
    private var coverProgressTrackWidthPx: Int = 0
    private var coverProgressAnimator: ValueAnimator? = null
    private var pendingCoverDismiss: Runnable? = null
    private var coverVisible: Boolean = false
    private var lastFocusedPackage: String? = null
    private var lastFocusedClass: String? = null
    private var lastHomeRedirectAtMs: Long = 0L
    private var lastHomeLongPressAtMs: Long = 0L
    private var lastSettingsRedirectAtMs: Long = 0L
    private var lastActivityUptimeMs: Long = SystemClock.uptimeMillis()

    private val dismissCoverTimeout = Runnable {
        dismissCoverOverlay(immediate = true)
    }

    private val dismissCoverFadeFallback = Runnable {
        dismissCoverOverlay(immediate = false)
    }

    private val verifyHomeRedirect = Runnable {
        if (overlayActive.get() || HomeRedirectService.isTemporarilyPausedNow()) return@Runnable
        val pkg = lastFocusedPackage ?: return@Runnable
        val cls = lastFocusedClass.orEmpty()
        if (isStockLauncher(pkg) && !HomeRedirectService.isAllowedOverlay(cls)) {
            HomeRedirectService.launchGlassDock(this)
        }
    }

    private val idleScreensaverCheck = Runnable {
        evaluateIdleScreensaver()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        stockLauncherPackages = HomeRedirectService.resolveStockLauncherPackages(this)
        runCatching { WebhookMappingStore.reload(this) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()

        if (HomeRedirectService.isAccessibilityActive(this)) {
            Log.i(TAG, "AccessibilityService is active; stopping fallback monitor.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!FireOsVolumeKeyMonitor.hasReadLogsPermission(this)) {
            Log.w(TAG, "READ_LOGS not granted; cannot start fallback logcat monitor.")
            stopSelf()
            return START_NOT_STICKY
        }

        stockLauncherPackages = HomeRedirectService.resolveStockLauncherPackages(this)
        ensureMonitorRunning()
        prewarmCoverOverlayIfPermitted()
        noteUserActivity()

        if (intent?.getBooleanExtra(EXTRA_LAUNCH_HOME_ON_START, false) == true) {
            HomeRedirectService.launchGlassDock(this)
            handler.removeCallbacks(verifyHomeRedirect)
            handler.postDelayed(verifyHomeRedirect, BOOT_VERIFY_DELAY_MS)
        }

        return START_STICKY
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        monitor?.stop()
        monitor = null
        detachCoverOverlay()
        handler.removeCallbacks(verifyHomeRedirect)
        handler.removeCallbacks(idleScreensaverCheck)
        handler.removeCallbacks(dismissCoverTimeout)
        handler.removeCallbacks(dismissCoverFadeFallback)
        keySynthesizer.reset()
        keyInterceptor.reset()
        homeShortcutInterceptor.reset()
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val notification = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun buildForegroundNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Glass Dock Launcher Service",
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableLights(false)
                    enableVibration(false)
                }
                nm?.createNotificationChannel(channel)
            }
            return Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Glass Dock")
                .setContentText("Home & remote key listener active")
                .setOngoing(true)
                .build()
        }

        return Notification.Builder(this)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Glass Dock")
            .setContentText("Home & remote key listener active")
            .setPriority(Notification.PRIORITY_MIN)
            .setOngoing(true)
            .build()
    }

    private fun ensureMonitorRunning() {
        if (monitor == null) {
            monitor = FireOsLogcatFallbackMonitor(
                context = this,
                onActivityEvent = { event ->
                    handler.post { handleActivityEvent(event) }
                },
                onKeyLogEvent = { keyEvent ->
                    handler.post { keySynthesizer.onRawKeyEvent(keyEvent) }
                },
                onHomeButtonLogEvent = {
                    handler.post { handleEarlyHomePress() }
                },
                onHomeLongPressLogEvent = {
                    handler.post { handleHomeLongPress() }
                }
            )
        }
        monitor?.startIfPermitted()
    }

    private fun handleActivityEvent(event: FireOsLogcatFallbackMonitor.ActivityEvent) {
        if (HomeRedirectService.isAccessibilityActive(this)) {
            stopSelf()
            return
        }

        lastFocusedPackage = event.packageName
        lastFocusedClass = event.className
        noteUserActivity()

        if (HomeRedirectService.isTemporarilyPausedNow()) return

        val pkg = event.packageName
        val cls = event.className

        if (HomeRedirectService.isStockScreensaver(pkg)) {
            dismissCoverOverlay()
            if (ScreensaverPrefs.getTimeoutMs(this) > 0L &&
                !ScreensaverActivity.isRunning &&
                !ScreensaverPrefs.isMediaOrStreamingActive(this)
            ) {
                HomeRedirectService.launchGlassDockScreensaver(this)
            }
            return
        }

        if (HomeRedirectService.isPackageInstaller(pkg)) {
            overlayActive.set(true)
            handler.removeCallbacks(verifyHomeRedirect)
            dismissCoverOverlay()
            return
        }

        if (HomeRedirectService.isSettingsHudActivity(pkg, cls)) {
            dismissCoverOverlay(immediate = true)
            if (isRecentHomeLongPress()) {
                overlayActive.set(false)
                handler.removeCallbacks(verifyHomeRedirect)
                HomeRedirectService.launchGlassDock(this)
                return
            }
            if (SettingsShortcutPrefs.shouldInterceptSettingsHud(this)) {
                overlayActive.set(false)
                handler.removeCallbacks(verifyHomeRedirect)
                triggerSettingsRedirect()
            }
            return
        }

        if (!isStockLauncher(pkg)) {
            overlayActive.set(false)
            handler.removeCallbacks(verifyHomeRedirect)
            if (pkg == packageName) {
                // Keep the branded splash visible until Glass Dock's own activity finishes
                // painting its first frame (and fades it out cleanly), with a safety fallback.
                handler.removeCallbacks(dismissCoverFadeFallback)
                handler.postDelayed(dismissCoverFadeFallback, OWN_ACTIVITY_COVER_FALLBACK_MS)
            } else {
                dismissCoverOverlay(immediate = true)
            }
            return
        }

        if (HomeRedirectService.isStockLauncherSettings(cls)) {
            overlayActive.set(false)
            handler.removeCallbacks(verifyHomeRedirect)
            dismissCoverOverlay()
            triggerSettingsRedirect()
            return
        }

        if (HomeRedirectService.isAllowedOverlay(cls)) {
            overlayActive.set(true)
            handler.removeCallbacks(verifyHomeRedirect)
            dismissCoverOverlay()
            return
        }

        overlayActive.set(false)
        triggerHomeRedirect()
    }

    private fun handleSynthesizedKeyEvent(action: Int, keyCode: Int, repeatCount: Int) {
        if (HomeRedirectService.isAccessibilityActive(this)) {
            stopSelf()
            return
        }
        noteUserActivity()

        if (HomeRedirectService.isKeyCaptureActive()) {
            keyInterceptor.reset()
            homeShortcutInterceptor.reset()
            if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                HomeRedirectService.consumeKeyCaptureIfActive(keyCode)
            }
            return
        }

        runCatching {
            // Tier 1 (Fire OS 6/7 zero-delay path): optional Instant Home Key binding.
            // Non-Home keys never trigger Android's 5-second stopAppSwitches() cooldown.
            val homeBinding = HomeShortcutPrefs.load(this)
            if (homeBinding.isBound && homeBinding.keyCode == keyCode) {
                homeShortcutInterceptor.handleKeyEvent(
                    action = action,
                    keyCode = keyCode,
                    repeatCount = repeatCount,
                    isCanceled = false,
                    mappings = HomeShortcutPrefs.toInterceptorMappings(homeBinding)
                )
                return
            }

            val mappings = WebhookMappingStore.activeMappingsForKey(this, keyCode)
            if (mappings.isNotEmpty()) {
                keyInterceptor.handleKeyEvent(
                    action = action,
                    keyCode = keyCode,
                    repeatCount = repeatCount,
                    isCanceled = false,
                    mappings = mappings
                )
                return
            }

            if (SettingsShortcutPrefs.shouldInterceptGlobalKey(this, keyCode)) {
                if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    triggerSettingsRedirect()
                }
                return
            }

            homeShortcutInterceptor.handleKeyEvent(
                action = action,
                keyCode = keyCode,
                repeatCount = repeatCount,
                isCanceled = false,
                mappings = emptyList()
            )
            keyInterceptor.handleKeyEvent(
                action = action,
                keyCode = keyCode,
                repeatCount = repeatCount,
                isCanceled = false,
                mappings = emptyList()
            )
        }
    }

    private fun handleHomeLongPress() {
        if (HomeRedirectService.isAccessibilityActive(this)) {
            stopSelf()
            return
        }
        noteUserActivity()
        lastHomeLongPressAtMs = SystemClock.uptimeMillis()
        HomeRedirectService.clearTemporaryPause()
        overlayActive.set(false)
        handler.removeCallbacks(verifyHomeRedirect)
        dismissCoverOverlay(immediate = true)
        // Long-pressing Home on Fire OS 6/7 launches HudActivity without triggering
        // Android's 5-second stopAppSwitches() cooldown, so HomeActivity opens in ~70 ms.
        HomeRedirectService.launchGlassDock(this)
    }

    private fun isRecentHomeLongPress(): Boolean {
        val elapsed = SystemClock.uptimeMillis() - lastHomeLongPressAtMs
        return lastHomeLongPressAtMs > 0L && elapsed in 0L..HOME_LONG_PRESS_HUD_WINDOW_MS
    }

    private fun handleEarlyHomePress() {
        if (HomeRedirectService.isAccessibilityActive(this)) {
            stopSelf()
            return
        }
        noteUserActivity()
        // An explicit Home press always exits any temporary stock-settings pause.
        HomeRedirectService.clearTemporaryPause()
        // Show the branded splash the instant Fire OS broadcasts HOME_PRESSED — before
        // com.amazon.tv.launcher even resumes — so the stock launcher never flashes on screen.
        overlayActive.set(false)
        triggerHomeRedirect()
    }

    private fun triggerHomeRedirect() {
        val now = SystemClock.uptimeMillis()
        if (now - lastHomeRedirectAtMs < REDIRECT_DEBOUNCE_MS) return
        lastHomeRedirectAtMs = now
        // Tier 2 (Fire OS 6/7 fallback): show an instant branded splash overlay (<20 ms)
        // to hide the stock launcher during Android's 5-second stopAppSwitches() cooldown.
        showCoverOverlayIfPermitted()
        // Tier 3 (final fallback): launch HomeActivity immediately (for boot/non-Home events)
        // and again right after Android's 5-second Home app-switch cooldown expires.
        HomeRedirectService.launchGlassDock(this)
        handler.removeCallbacks(verifyHomeRedirect)
        handler.postDelayed(verifyHomeRedirect, FIRST_VERIFY_DELAY_MS)
        handler.postDelayed(verifyHomeRedirect, POST_APP_SWITCH_COOLDOWN_DELAY_MS)
    }

    private fun triggerSettingsRedirect() {
        val now = SystemClock.uptimeMillis()
        if (now - lastSettingsRedirectAtMs < REDIRECT_DEBOUNCE_MS) return
        lastSettingsRedirectAtMs = now
        dismissCoverOverlay(immediate = true)
        HomeRedirectService.launchGlassDockSettings(this)
    }

    private fun prewarmCoverOverlayIfPermitted() {
        if (coverOverlayView != null) return
        if (!runCatching { Settings.canDrawOverlays(this) }.getOrDefault(false)) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val overlay = buildCoverOverlayView().apply {
            visibility = View.GONE
            alpha = 1f
        }
        @Suppress("DEPRECATION")
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        val added = runCatching {
            wm.addView(overlay, params)
            true
        }.getOrDefault(false)
        if (added) {
            coverOverlayView = overlay
            coverVisible = false
        }
    }

    private fun showCoverOverlayIfPermitted() {
        if (!runCatching { Settings.canDrawOverlays(this) }.getOrDefault(false)) return
        cancelPendingCoverDismiss()
        handler.removeCallbacks(dismissCoverFadeFallback)
        handler.removeCallbacks(dismissCoverTimeout)
        handler.postDelayed(dismissCoverTimeout, OVERLAY_MAX_DURATION_MS)

        if (coverOverlayView == null) {
            prewarmCoverOverlayIfPermitted()
        }
        val view = coverOverlayView ?: return
        view.animate().cancel()
        view.alpha = 1f
        if (!coverVisible || view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
            coverVisible = true
            restartCoverProgressAnimation()
        }
    }

    private fun restartCoverProgressAnimation() {
        val fill = coverProgressFill ?: return
        val trackWidthPx = coverProgressTrackWidthPx
        if (trackWidthPx <= 0) return
        val startWidthPx = (12 * resources.displayMetrics.density + 0.5f).toInt()
        coverProgressAnimator?.cancel()
        coverProgressAnimator = ValueAnimator.ofInt(startWidthPx, trackWidthPx).apply {
            duration = POST_APP_SWITCH_COOLDOWN_DELAY_MS + 300L
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { anim ->
                val lp = fill.layoutParams
                lp.width = anim.animatedValue as Int
                fill.layoutParams = lp
            }
            start()
        }
    }

    private fun cancelPendingCoverDismiss() {
        pendingCoverDismiss?.let { handler.removeCallbacks(it) }
        pendingCoverDismiss = null
    }

    private fun scheduleCoverDismissAfterDraw(delayMs: Long) {
        cancelPendingCoverDismiss()
        if (!coverVisible || coverOverlayView == null) return
        if (delayMs <= 0L) {
            dismissCoverOverlay(immediate = false)
            return
        }
        val task = Runnable {
            pendingCoverDismiss = null
            dismissCoverOverlay(immediate = false)
        }
        pendingCoverDismiss = task
        handler.postDelayed(task, delayMs)
    }

    private fun dismissCoverOverlay(immediate: Boolean = false) {
        cancelPendingCoverDismiss()
        handler.removeCallbacks(dismissCoverTimeout)
        handler.removeCallbacks(dismissCoverFadeFallback)
        coverProgressAnimator?.cancel()
        coverProgressAnimator = null
        val view = coverOverlayView ?: return
        if (!coverVisible && view.visibility == View.GONE) return

        if (immediate) {
            hideCoverViewNow(view)
            return
        }

        view.animate().cancel()
        view.animate()
            .alpha(0f)
            .setDuration(COVER_FADE_OUT_MS)
            .withEndAction { hideCoverViewNow(view) }
            .start()
    }

    private fun hideCoverViewNow(view: View) {
        view.animate().cancel()
        view.visibility = View.GONE
        view.alpha = 1f
        coverVisible = false
    }

    private fun detachCoverOverlay() {
        cancelPendingCoverDismiss()
        handler.removeCallbacks(dismissCoverTimeout)
        handler.removeCallbacks(dismissCoverFadeFallback)
        coverProgressAnimator?.cancel()
        coverProgressAnimator = null
        coverVisible = false
        coverProgressFill = null
        val view = coverOverlayView ?: return
        coverOverlayView = null
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    private fun buildCoverOverlayView(): View {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density + 0.5f).toInt()

        val root = FrameLayout(this).apply {
            background = UiTheme.backdrop()
        }

        // Subtle ambient radial glow matching Glass Dock branding
        root.addView(
            View(this).apply {
                background = GradientDrawable().apply {
                    gradientType = GradientDrawable.RADIAL_GRADIENT
                    gradientRadius = dp(280).toFloat()
                    colors = intArrayOf(
                        Color.parseColor("#2B38BDF8"),
                        Color.parseColor("#126366F1"),
                        Color.TRANSPARENT
                    )
                }
                layoutParams = FrameLayout.LayoutParams(dp(560), dp(560), Gravity.CENTER)
            }
        )

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        // Official Glass Dock vector emblem (matching docs/static/img/favicon.svg)
        content.addView(
            GlassDockEmblemView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(124), dp(124)).apply {
                    bottomMargin = dp(22)
                }
            }
        )

        content.addView(
            TextView(this).apply {
                text = "Glass Dock"
                textSize = 28f
                letterSpacing = 0.04f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            }
        )

        // Sleek animated glass progress bar matching the Fire OS 6/7 transition window
        val trackWidthPx = dp(180)
        val trackHeightPx = dp(4)
        val progressFill = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#4285F4"),
                    Color.parseColor("#9B72CB"),
                    Color.parseColor("#38BDF8")
                )
            ).apply {
                cornerRadius = trackHeightPx / 2f
            }
            layoutParams = FrameLayout.LayoutParams(dp(12), FrameLayout.LayoutParams.MATCH_PARENT)
        }

        val progressTrack = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = trackHeightPx / 2f
                setColor(Color.parseColor("#24FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(trackWidthPx, trackHeightPx).apply {
                topMargin = dp(20)
            }
            addView(progressFill)
        }
        content.addView(progressTrack)
        coverProgressFill = progressFill
        coverProgressTrackWidthPx = trackWidthPx

        root.addView(content)
        return root
    }

    /**
     * Crisp Canvas reproduction of the official Glass Dock emblem (`docs/static/img/favicon.svg`):
     * dark-glass rounded square, radial glow, 4-point gradient star, and floating glass dock pill.
     */
    private class GlassDockEmblemView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(23, 255, 255, 255)
        }
        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(61, 255, 255, 255)
        }
        private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val starPath = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val s = minOf(w, h).toFloat()
            if (s <= 0f) return
            val ox = (w - s) / 2f
            val oy = (h - s) / 2f
            fun sx(v: Float) = ox + (v / 512f) * s
            fun sy(v: Float) = oy + (v / 512f) * s

            bgPaint.shader = LinearGradient(
                sx(0f), sy(0f), sx(512f), sy(512f),
                intArrayOf(
                    Color.parseColor("#10203B"),
                    Color.parseColor("#070E1A"),
                    Color.parseColor("#030711")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            glowPaint.shader = RadialGradient(
                sx(256f), sy(195f), (235f / 512f) * s,
                intArrayOf(
                    Color.argb(56, 56, 189, 248),
                    Color.argb(20, 99, 102, 241),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP
            )
            borderPaint.strokeWidth = (8f / 512f) * s
            borderPaint.shader = LinearGradient(
                sx(0f), sy(20f), sx(0f), sy(492f),
                Color.argb(61, 255, 255, 255),
                Color.argb(15, 255, 255, 255),
                Shader.TileMode.CLAMP
            )
            starPaint.shader = LinearGradient(
                sx(130f), sy(78f), sx(382f), sy(330f),
                intArrayOf(
                    Color.parseColor("#4285F4"),
                    Color.parseColor("#9B72CB"),
                    Color.parseColor("#D96570")
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            pillStrokePaint.strokeWidth = (5f / 512f) * s

            starPath.reset()
            starPath.moveTo(sx(256f), sy(78f))
            starPath.quadTo(sx(256f), sy(204f), sx(382f), sy(204f))
            starPath.quadTo(sx(256f), sy(204f), sx(256f), sy(330f))
            starPath.quadTo(sx(256f), sy(204f), sx(130f), sy(204f))
            starPath.quadTo(sx(256f), sy(204f), sx(256f), sy(78f))
            starPath.close()
        }

        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat()
            if (s <= 0f) return
            val ox = (width - s) / 2f
            val oy = (height - s) / 2f
            fun sx(v: Float) = ox + (v / 512f) * s
            fun sy(v: Float) = oy + (v / 512f) * s
            fun sr(v: Float) = (v / 512f) * s

            // Dark glass rounded square + glow + border
            rect.set(sx(16f), sy(16f), sx(496f), sy(496f))
            canvas.drawRoundRect(rect, sr(108f), sr(108f), bgPaint)
            canvas.drawRoundRect(rect, sr(108f), sr(108f), glowPaint)
            rect.set(sx(20f), sy(20f), sx(492f), sy(492f))
            canvas.drawRoundRect(rect, sr(104f), sr(104f), borderPaint)

            // 4-point gradient star emblem
            canvas.drawPath(starPath, starPaint)

            // Floating glass dock pill
            rect.set(sx(92f), sy(356f), sx(420f), sy(436f))
            canvas.drawRoundRect(rect, sr(40f), sr(40f), pillFillPaint)
            canvas.drawRoundRect(rect, sr(40f), sr(40f), pillStrokePaint)

            // Dock tile accents
            val tileR = sr(10f)
            tilePaint.color = Color.parseColor("#38BDF8")
            rect.set(sx(132f), sy(378f), sx(176f), sy(414f))
            canvas.drawRoundRect(rect, tileR, tileR, tilePaint)

            tilePaint.color = Color.parseColor("#3B82F6")
            rect.set(sx(196f), sy(378f), sx(240f), sy(414f))
            canvas.drawRoundRect(rect, tileR, tileR, tilePaint)

            tilePaint.color = Color.parseColor("#EF4444")
            rect.set(sx(260f), sy(378f), sx(304f), sy(414f))
            canvas.drawRoundRect(rect, tileR, tileR, tilePaint)

            tilePaint.color = Color.argb(217, 255, 255, 255)
            canvas.drawCircle(sx(354f), sy(396f), sr(18f), tilePaint)
        }
    }

    private fun isStockLauncher(pkg: String): Boolean {
        return pkg != packageName && stockLauncherPackages.contains(pkg)
    }

    private fun noteUserActivity() {
        lastActivityUptimeMs = SystemClock.uptimeMillis()
        scheduleIdleScreensaverCheck()
    }

    private fun scheduleIdleScreensaverCheck(delayOverrideMs: Long? = null) {
        handler.removeCallbacks(idleScreensaverCheck)
        val timeoutMs = runCatching { ScreensaverPrefs.getTimeoutMs(this) }.getOrDefault(0L)
        if (timeoutMs <= 0L) return
        val delayMs = (delayOverrideMs ?: minOf(timeoutMs, IDLE_POLL_INTERVAL_MS))
            .coerceAtLeast(MIN_IDLE_CHECK_MS)
        handler.postDelayed(idleScreensaverCheck, delayMs)
    }

    private fun evaluateIdleScreensaver() {
        val timeoutMs = runCatching { ScreensaverPrefs.getTimeoutMs(this) }.getOrDefault(0L)
        if (timeoutMs <= 0L) return

        if (!ScreensaverPrefs.isDeviceInteractive(this) ||
            ScreensaverActivity.isRunning ||
            HomeRedirectService.isKeyCaptureActive()
        ) {
            scheduleIdleScreensaverCheck(minOf(timeoutMs, IDLE_POLL_INTERVAL_MS))
            return
        }

        if (ScreensaverPrefs.isMediaOrStreamingActive(this)) {
            lastActivityUptimeMs = SystemClock.uptimeMillis()
            scheduleIdleScreensaverCheck(minOf(timeoutMs, IDLE_POLL_INTERVAL_MS))
            return
        }

        val elapsedMs = SystemClock.uptimeMillis() - lastActivityUptimeMs
        if (elapsedMs < timeoutMs) {
            val remainingMs = timeoutMs - elapsedMs
            scheduleIdleScreensaverCheck(minOf(remainingMs, IDLE_POLL_INTERVAL_MS))
            return
        }

        lastActivityUptimeMs = SystemClock.uptimeMillis()
        HomeRedirectService.launchGlassDockScreensaver(this)
    }

    companion object {
        private const val TAG = "GlassDockFallbackSvc"
        private const val CHANNEL_ID = "glassdock_launcher_service"
        private const val NOTIFICATION_ID = 1042
        private const val REDIRECT_DEBOUNCE_MS = 200L
        private const val FIRST_VERIFY_DELAY_MS = 600L
        // Android's PhoneWindowManager calls stopAppSwitches() for 5,000 ms after KEYCODE_HOME,
        // deferring background startActivity() calls on Fire OS 6/7 until the window expires.
        private const val POST_APP_SWITCH_COOLDOWN_DELAY_MS = 5_150L
        private const val HOME_LONG_PRESS_HUD_WINDOW_MS = 1_200L
        private const val OVERLAY_MAX_DURATION_MS = 7_000L
        private const val OWN_ACTIVITY_COVER_FALLBACK_MS = 1_200L
        private const val COVER_FADE_OUT_MS = 220L
        private const val BOOT_VERIFY_DELAY_MS = 1_500L
        private const val IDLE_POLL_INTERVAL_MS = 30_000L
        private const val MIN_IDLE_CHECK_MS = 1_000L

        private const val INTENTIONAL_NAVIGATION_WINDOW_MS = 700L

        const val EXTRA_LAUNCH_HOME_ON_START = "launch_home_on_start"

        @Volatile
        private var activeInstance: LogcatRedirectService? = null

        @Volatile
        private var lastIntentionalNavigationAtMs: Long = 0L

        fun isRunning(): Boolean = activeInstance != null

        fun noteIntentionalNavigation() {
            lastIntentionalNavigationAtMs = SystemClock.uptimeMillis()
        }

        fun showTransitionCoverOnUserLeave() {
            val service = activeInstance ?: return
            if (SystemClock.uptimeMillis() - lastIntentionalNavigationAtMs < INTENTIONAL_NAVIGATION_WINDOW_MS) {
                return
            }
            if (HomeRedirectService.isTemporarilyPausedNow()) return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.showCoverOverlayIfPermitted()
            } else {
                service.handler.post { service.showCoverOverlayIfPermitted() }
            }
        }

        fun ensureStartedIfNeeded(
            context: Context,
            launchHomeOnStart: Boolean = false
        ): Boolean {
            if (HomeRedirectService.isAccessibilityActive(context)) {
                stop(context)
                return false
            }
            if (!FireOsVolumeKeyMonitor.hasReadLogsPermission(context)) {
                return false
            }
            if (activeInstance != null && !launchHomeOnStart) {
                return true
            }
            val appContext = context.applicationContext
            val intent = Intent(appContext, LogcatRedirectService::class.java).apply {
                if (launchHomeOnStart) {
                    putExtra(EXTRA_LAUNCH_HOME_ON_START, true)
                }
            }
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            val instance = activeInstance
            if (instance != null) {
                instance.handler.post { instance.stopSelf() }
                return
            }
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, LogcatRedirectService::class.java)
                )
            }
        }

        fun refreshIdleScreensaverTimer() {
            val service = activeInstance ?: return
            service.handler.post {
                service.noteUserActivity()
            }
        }

        fun dismissTransitionCover(delayAfterDrawMs: Long = 0L) {
            val service = activeInstance ?: return
            service.handler.post {
                service.scheduleCoverDismissAfterDraw(delayAfterDrawMs)
            }
        }
    }
}

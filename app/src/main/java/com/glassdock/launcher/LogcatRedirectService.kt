package com.glassdock.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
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
    private var lastFocusedPackage: String? = null
    private var lastFocusedClass: String? = null
    private var lastHomeRedirectAtMs: Long = 0L
    private var lastSettingsRedirectAtMs: Long = 0L
    private var lastActivityUptimeMs: Long = SystemClock.uptimeMillis()

    private val dismissCoverTimeout = Runnable {
        dismissCoverOverlay()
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
        dismissCoverOverlay()
        handler.removeCallbacks(verifyHomeRedirect)
        handler.removeCallbacks(idleScreensaverCheck)
        handler.removeCallbacks(dismissCoverTimeout)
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
            dismissCoverOverlay()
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
            dismissCoverOverlay()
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

    private fun triggerHomeRedirect() {
        val now = SystemClock.uptimeMillis()
        if (now - lastHomeRedirectAtMs < REDIRECT_DEBOUNCE_MS) return
        lastHomeRedirectAtMs = now
        // Tier 2 (Fire OS 6/7 fallback): show an instant dark-glass cover overlay (<20 ms)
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
        dismissCoverOverlay()
        HomeRedirectService.launchGlassDockSettings(this)
    }

    private fun showCoverOverlayIfPermitted() {
        if (!runCatching { Settings.canDrawOverlays(this) }.getOrDefault(false)) return
        handler.removeCallbacks(dismissCoverTimeout)
        handler.postDelayed(dismissCoverTimeout, OVERLAY_MAX_DURATION_MS)
        if (coverOverlayView != null) return

        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val overlay = buildCoverOverlayView()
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
        }
    }

    private fun dismissCoverOverlay() {
        handler.removeCallbacks(dismissCoverTimeout)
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
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        content.addView(TextView(this).apply {
            text = "Glass Dock"
            textSize = 30f
            typeface = Typeface.create("sans-serif-light", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        content.addView(TextView(this).apply {
            text = "Returning home…"
            textSize = 14f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(Color.parseColor("#8FA0B5"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(content)
        return root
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
        private const val OVERLAY_MAX_DURATION_MS = 6_000L
        private const val BOOT_VERIFY_DELAY_MS = 1_500L
        private const val IDLE_POLL_INTERVAL_MS = 30_000L
        private const val MIN_IDLE_CHECK_MS = 1_000L

        const val EXTRA_LAUNCH_HOME_ON_START = "launch_home_on_start"

        @Volatile
        private var activeInstance: LogcatRedirectService? = null

        fun isRunning(): Boolean = activeInstance != null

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

        fun dismissTransitionCover() {
            val service = activeInstance ?: return
            service.handler.post {
                service.dismissCoverOverlay()
            }
        }
    }
}

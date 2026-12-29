package com.glassdock.launcher

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-polling logcat-backed fallback monitor for Fire OS 6 / Fire OS 7 builds where
 * Amazon's AmazonA11yAuthorizerCallback blocks third-party AccessibilityServices from binding.
 *
 * Reads two tightly filtered logcat streams (requiring READ_LOGS granted via ADB):
 *  1. `-b events`: activity focus / new-intent / resume transitions (stock launcher, settings HUD,
 *     stock screensaver, package installer).
 *  2. `-b main`: Fire OS device control key press logs (`OZ-DCS:KeyPressReceiver` on Fire OS 6/7
 *     and `com_amazon_devicecont..` on newer builds) for Menu/Settings shortcuts and webhook keys.
 */
class FireOsLogcatFallbackMonitor(
    private val context: Context,
    private val onActivityEvent: (ActivityEvent) -> Unit,
    private val onKeyLogEvent: (KeyLogEvent) -> Unit,
    private val onHomeButtonLogEvent: () -> Unit = {},
    private val onHomeLongPressLogEvent: () -> Unit = {}
) {

    data class ActivityEvent(
        val tag: String,
        val packageName: String,
        val className: String
    )

    data class KeyLogEvent(
        val keyCode: Int,
        val action: Int? // null when source log does not include ACTION_DOWN/ACTION_UP explicitly
    )

    private val running = AtomicBoolean(false)

    @Volatile
    private var eventsProcess: Process? = null

    @Volatile
    private var keysProcess: Process? = null

    private var eventsThread: Thread? = null
    private var keysThread: Thread? = null

    fun startIfPermitted(): Boolean {
        if (!FireOsVolumeKeyMonitor.hasReadLogsPermission(context)) return false
        if (!running.compareAndSet(false, true)) return true

        eventsThread = Thread(::runEventsLoop, "glassdock-events-monitor").apply {
            isDaemon = true
            start()
        }
        keysThread = Thread(::runKeysLoop, "glassdock-keys-monitor").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        running.set(false)
        runCatching { eventsProcess?.destroy() }
        runCatching { keysProcess?.destroy() }
        eventsProcess = null
        keysProcess = null
        eventsThread?.interrupt()
        keysThread?.interrupt()
        eventsThread = null
        keysThread = null
    }

    private fun runEventsLoop() {
        while (running.get()) {
            var process: Process? = null
            try {
                val startTimestamp = currentLogcatTimestamp()
                process = ProcessBuilder(
                    "logcat",
                    "-b", "events",
                    "-T", startTimestamp,
                    "-v", "tag",
                    "-s",
                    "am_focused_activity:I",
                    "am_new_intent:I",
                    "am_resume_activity:I",
                    "wm_focused_activity:I",
                    "wm_new_intent:I",
                    "wm_resumed_activity:I"
                ).redirectErrorStream(true).start()
                eventsProcess = process

                process.inputStream.bufferedReader().use { reader ->
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        val parsed = parseActivityEventLine(line) ?: continue
                        onActivityEvent(parsed)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (running.get()) {
                    Log.w(TAG, "Activity events monitor stopped: ${e.message}")
                }
            } finally {
                runCatching { process?.destroy() }
                if (eventsProcess === process) {
                    eventsProcess = null
                }
            }

            if (!sleepBackoff()) break
        }
    }

    private fun runKeysLoop() {
        while (running.get()) {
            var process: Process? = null
            try {
                val startTimestamp = currentLogcatTimestamp()
                process = ProcessBuilder(
                    "logcat",
                    "-b", "main",
                    "-T", startTimestamp,
                    "-v", "tag",
                    "-e", KEY_LOG_REGEX_FILTER
                ).redirectErrorStream(true).start()
                keysProcess = process

                process.inputStream.bufferedReader().use { reader ->
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        if (isHomeLongPressLine(line)) {
                            onHomeLongPressLogEvent()
                            continue
                        }
                        if (isHomeButtonPressLine(line)) {
                            onHomeButtonLogEvent()
                            continue
                        }
                        val parsed = parseKeyLogLine(line) ?: continue
                        onKeyLogEvent(parsed)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (running.get()) {
                    Log.w(TAG, "Key events monitor stopped: ${e.message}")
                }
            } finally {
                runCatching { process?.destroy() }
                if (keysProcess === process) {
                    keysProcess = null
                }
            }

            if (!sleepBackoff()) break
        }
    }

    private fun sleepBackoff(): Boolean {
        if (!running.get()) return false
        return try {
            Thread.sleep(RESTART_BACKOFF_MS)
            true
        } catch (_: InterruptedException) {
            false
        }
    }

    private fun currentLogcatTimestamp(): String {
        return SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
    }

    /**
     * Converts action-less OZ-DCS key press log lines (which fire once on DOWN, optionally
     * repeated while held, and once on UP) into structured (action, keyCode, repeatCount) events
     * suitable for [KeyEventInterceptor] and global key shortcuts.
     */
    class KeyPressSynthesizer(
        private val scheduler: KeyEventInterceptor.DelayScheduler,
        private val nowProvider: () -> Long,
        private val onKeyEvent: (action: Int, keyCode: Int, repeatCount: Int) -> Unit,
        private val tapUpWindowMs: Long = DEFAULT_TAP_UP_WINDOW_MS,
        private val releaseIdleMs: Long = DEFAULT_RELEASE_IDLE_MS,
        private val maxUnpairedHoldMs: Long = DEFAULT_MAX_UNPAIRED_HOLD_MS
    ) {
        private data class ActivePress(
            val downAtMs: Long,
            var inRepeat: Boolean = false,
            var releaseTimer: KeyEventInterceptor.Cancellable? = null
        )

        private val activePresses = mutableMapOf<Int, ActivePress>()

        fun onRawKeyEvent(event: KeyLogEvent) {
            val explicitAction = event.action
            if (explicitAction != null) {
                handleExplicitAction(event.keyCode, explicitAction)
                return
            }

            val keyCode = event.keyCode
            val now = nowProvider()
            val existing = activePresses[keyCode]
            if (existing == null) {
                val press = ActivePress(downAtMs = now)
                activePresses[keyCode] = press
                scheduleAutoRelease(keyCode, press, maxUnpairedHoldMs)
                onKeyEvent(KeyEvent.ACTION_DOWN, keyCode, 0)
                return
            }

            val elapsed = now - existing.downAtMs
            if (!existing.inRepeat && elapsed < tapUpWindowMs) {
                existing.releaseTimer?.cancel()
                activePresses.remove(keyCode)
                onKeyEvent(KeyEvent.ACTION_UP, keyCode, 0)
                return
            }

            existing.inRepeat = true
            scheduleAutoRelease(keyCode, existing, releaseIdleMs)
            onKeyEvent(KeyEvent.ACTION_DOWN, keyCode, 1)
        }

        private fun handleExplicitAction(keyCode: Int, action: Int) {
            when (action) {
                KeyEvent.ACTION_DOWN -> {
                    val existing = activePresses[keyCode]
                    if (existing == null) {
                        val press = ActivePress(downAtMs = nowProvider())
                        activePresses[keyCode] = press
                        onKeyEvent(KeyEvent.ACTION_DOWN, keyCode, 0)
                    } else {
                        existing.inRepeat = true
                        onKeyEvent(KeyEvent.ACTION_DOWN, keyCode, 1)
                    }
                }
                KeyEvent.ACTION_UP -> {
                    activePresses.remove(keyCode)?.releaseTimer?.cancel()
                    onKeyEvent(KeyEvent.ACTION_UP, keyCode, 0)
                }
            }
        }

        private fun scheduleAutoRelease(keyCode: Int, press: ActivePress, delayMs: Long) {
            press.releaseTimer?.cancel()
            press.releaseTimer = scheduler.schedule(delayMs) {
                if (activePresses[keyCode] === press) {
                    activePresses.remove(keyCode)
                    onKeyEvent(KeyEvent.ACTION_UP, keyCode, 0)
                }
            }
        }

        fun reset() {
            activePresses.values.forEach { it.releaseTimer?.cancel() }
            activePresses.clear()
        }

        companion object {
            const val DEFAULT_TAP_UP_WINDOW_MS = 350L
            const val DEFAULT_RELEASE_IDLE_MS = 220L
            const val DEFAULT_MAX_UNPAIRED_HOLD_MS = 900L
        }
    }

    companion object {
        private const val TAG = "GlassDockLogcatMon"
        private const val RESTART_BACKOFF_MS = 2_000L
        private const val KEY_LOG_REGEX_FILTER =
            "Received keyCode:|Received Key name:|getCustomHomeReceiver|HOME_PRESSED received|processHomeButtonPress|Undefined home long press|HOME long press"

        private val HOME_PRESS_LOG_REGEX = Regex(
            """getCustomHomeReceiver|HOME_PRESSED received|processHomeButtonPress"""
        )

        private val HOME_LONG_PRESS_LOG_REGEX = Regex(
            """Undefined home long press|HOME long press"""
        )

        // Matches: I/am_focused_activity: [0,com.amazon.tv.launcher/.ui.HomeActivity_vNext,bringingFoundTaskToFront]
        // and am_new_intent / am_resume_activity / wm_focused_activity / wm_new_intent / wm_resumed_activity
        private val ACTIVITY_EVENT_REGEX = Regex(
            """^[A-Z]/((?:am|wm)_(?:focused_activity|new_intent|resume_activity|resumed_activity))\s*:\s*\[([^\]]+)]"""
        )

        // Matches Fire OS 6/7 OZ-DCS:KeyPressReceiver lines:
        //   I/OZ-DCS:KeyPressReceiver: Received keyCode: KEYCODE_MENU
        private val OZ_DCS_KEY_REGEX = Regex(
            """Received keyCode:\s*(KEYCODE_[A-Z0-9_]+)"""
        )

        // Matches Fire OS 8 com_amazon_devicecont.. lines:
        //   Received Key name: VOLUME_UP, code: 24, action: 0
        private val DEVICE_CONTROL_KEY_REGEX = Regex(
            """Received Key name:\s*[A-Z0-9_]+,\s*code:\s*(\d+),\s*action:\s*([01])"""
        )

        private val FALLBACK_KEYCODE_NAMES = mapOf(
            "KEYCODE_HOME" to KeyEvent.KEYCODE_HOME,
            "KEYCODE_BACK" to KeyEvent.KEYCODE_BACK,
            "KEYCODE_DPAD_UP" to KeyEvent.KEYCODE_DPAD_UP,
            "KEYCODE_DPAD_DOWN" to KeyEvent.KEYCODE_DPAD_DOWN,
            "KEYCODE_DPAD_LEFT" to KeyEvent.KEYCODE_DPAD_LEFT,
            "KEYCODE_DPAD_RIGHT" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "KEYCODE_DPAD_CENTER" to KeyEvent.KEYCODE_DPAD_CENTER,
            "KEYCODE_VOLUME_UP" to KeyEvent.KEYCODE_VOLUME_UP,
            "KEYCODE_VOLUME_DOWN" to KeyEvent.KEYCODE_VOLUME_DOWN,
            "KEYCODE_VOLUME_MUTE" to KeyEvent.KEYCODE_VOLUME_MUTE,
            "KEYCODE_MENU" to KeyEvent.KEYCODE_MENU,
            "KEYCODE_SETTINGS" to KeyEvent.KEYCODE_SETTINGS,
            "KEYCODE_MEDIA_PLAY_PAUSE" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "KEYCODE_MEDIA_REWIND" to KeyEvent.KEYCODE_MEDIA_REWIND,
            "KEYCODE_MEDIA_FAST_FORWARD" to KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            "KEYCODE_CHANNEL_UP" to KeyEvent.KEYCODE_CHANNEL_UP,
            "KEYCODE_CHANNEL_DOWN" to KeyEvent.KEYCODE_CHANNEL_DOWN,
            "KEYCODE_INFO" to KeyEvent.KEYCODE_INFO,
            "KEYCODE_GUIDE" to KeyEvent.KEYCODE_GUIDE,
            "KEYCODE_SEARCH" to KeyEvent.KEYCODE_SEARCH,
            "KEYCODE_POWER" to KeyEvent.KEYCODE_POWER
        )

        internal fun parseActivityEventLine(line: String): ActivityEvent? {
            val match = ACTIVITY_EVENT_REGEX.find(line.trim()) ?: return null
            val tag = match.groupValues[1]
            val payload = match.groupValues[2]
            val parts = payload.split(',')
            val componentToken = parts.firstOrNull { token ->
                val slash = token.indexOf('/')
                slash > 0 && slash < token.lastIndex && !token.contains("://")
            }?.trim() ?: return null

            val slashIndex = componentToken.indexOf('/')
            val pkg = componentToken.substring(0, slashIndex).trim()
            val rawCls = componentToken.substring(slashIndex + 1).trim()
            if (pkg.isEmpty() || rawCls.isEmpty()) return null
            val fullCls = if (rawCls.startsWith(".")) pkg + rawCls else rawCls
            return ActivityEvent(tag = tag, packageName = pkg, className = fullCls)
        }

        internal fun isHomeButtonPressLine(line: String): Boolean {
            return HOME_PRESS_LOG_REGEX.containsMatchIn(line)
        }

        internal fun isHomeLongPressLine(line: String): Boolean {
            return HOME_LONG_PRESS_LOG_REGEX.containsMatchIn(line)
        }

        internal fun parseKeyLogLine(line: String): KeyLogEvent? {
            DEVICE_CONTROL_KEY_REGEX.find(line)?.let { match ->
                val code = match.groupValues[1].toIntOrNull() ?: return null
                val action = match.groupValues[2].toIntOrNull() ?: return null
                if (code <= KeyEvent.KEYCODE_UNKNOWN) return null
                if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return null
                return KeyLogEvent(keyCode = code, action = action)
            }

            OZ_DCS_KEY_REGEX.find(line)?.let { match ->
                val name = match.groupValues[1]
                val code = resolveKeyCodeFromName(name)
                if (code <= KeyEvent.KEYCODE_UNKNOWN) return null
                return KeyLogEvent(keyCode = code, action = null)
            }

            return null
        }

        internal fun resolveKeyCodeFromName(name: String): Int {
            FALLBACK_KEYCODE_NAMES[name]?.let { return it }
            return runCatching { KeyEvent.keyCodeFromString(name) }
                .getOrDefault(KeyEvent.KEYCODE_UNKNOWN)
        }
    }
}

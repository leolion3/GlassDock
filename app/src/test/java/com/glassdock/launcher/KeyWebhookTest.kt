package com.glassdock.launcher

import android.media.AudioAttributes
import android.view.KeyEvent
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class KeyWebhookTest {

    private class FakeScheduler : KeyEventInterceptor.DelayScheduler {
        data class Entry(
            val delayMs: Long,
            val action: () -> Unit,
            var cancelled: Boolean = false,
            var ran: Boolean = false
        )

        val entries = mutableListOf<Entry>()

        override fun schedule(delayMs: Long, action: () -> Unit): KeyEventInterceptor.Cancellable {
            val entry = Entry(delayMs, action)
            entries.add(entry)
            return object : KeyEventInterceptor.Cancellable {
                override fun cancel() {
                    entry.cancelled = true
                }
            }
        }

        fun runPending() {
            entries.filter { !it.cancelled && !it.ran }.forEach {
                it.ran = true
                it.action()
            }
        }
    }

    private fun mapping(
        slot: WebhookSlot = WebhookSlot.VOLUME_UP,
        keyCode: Int = KeyEvent.KEYCODE_CHANNEL_UP,
        triggerMode: TriggerMode = TriggerMode.SINGLE_PRESS,
        url: String = "http://YOUR_HOMEASSISTANT_IP/api/webhook/firetv_vol_up"
    ) = KeyWebhookMapping(
        slot = slot,
        enabled = true,
        keyCode = keyCode,
        triggerMode = triggerMode,
        webhookUrl = url
    )

    @Test
    fun unmappedKeyReturnsFalseAndNeverTriggers() {
        val scheduler = FakeScheduler()
        val fired = mutableListOf<KeyWebhookMapping>()
        val interceptor = KeyEventInterceptor(scheduler) { fired.add(it) }

        assertFalse(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, 0, false, emptyList()))
        assertFalse(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT, 0, false, emptyList()))
        assertTrue(fired.isEmpty())
    }

    @Test
    fun homeKeyIsNeverIntercepted() {
        val scheduler = FakeScheduler()
        val fired = mutableListOf<KeyWebhookMapping>()
        val interceptor = KeyEventInterceptor(scheduler) { fired.add(it) }
        val homeMapping = mapping(keyCode = KeyEvent.KEYCODE_HOME)

        assertFalse(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HOME, 0, false, listOf(homeMapping)))
        assertFalse(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HOME, 0, false, listOf(homeMapping)))
        assertTrue(fired.isEmpty())
    }

    @Test
    fun singlePressFiresOnceOnDownAndConsumesRepeatsAndUp() {
        val scheduler = FakeScheduler()
        val fired = mutableListOf<KeyWebhookMapping>()
        val interceptor = KeyEventInterceptor(scheduler) { fired.add(it) }
        val m = mapping(keyCode = KeyEvent.KEYCODE_CHANNEL_UP, triggerMode = TriggerMode.SINGLE_PRESS)

        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 0, false, listOf(m)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 1, false, listOf(m)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP, 0, false, listOf(m)))
        assertEquals(listOf(m), fired)
    }

    @Test
    fun longPressShortTapCancelsAndPassesThroughNavigation() {
        val scheduler = FakeScheduler()
        val fired = mutableListOf<KeyWebhookMapping>()
        val interceptor = KeyEventInterceptor(scheduler) { fired.add(it) }
        val m = mapping(keyCode = KeyEvent.KEYCODE_DPAD_UP, triggerMode = TriggerMode.LONG_PRESS)

        assertFalse(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, 0, false, listOf(m)))
        assertEquals(1, scheduler.entries.size)
        assertFalse(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP, 0, false, listOf(m)))
        assertTrue(scheduler.entries.first().cancelled)

        scheduler.runPending()
        assertTrue(fired.isEmpty())
    }

    @Test
    fun longPressHoldFiresWebhookSuppressesRepeatsAndConsumesUp() {
        val scheduler = FakeScheduler()
        val fired = mutableListOf<KeyWebhookMapping>()
        val interceptor = KeyEventInterceptor(scheduler) { fired.add(it) }
        val m = mapping(keyCode = KeyEvent.KEYCODE_DPAD_DOWN, triggerMode = TriggerMode.LONG_PRESS)

        assertFalse(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0, false, listOf(m)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 1, false, listOf(m)))

        scheduler.runPending()
        assertEquals(listOf(m), fired)

        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 2, false, listOf(m)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN, 0, false, listOf(m)))
        assertEquals(1, fired.size)
    }

    @Test
    fun dualBindingFiresSingleOnShortTapAndLongOnHold() {
        val scheduler = FakeScheduler()
        val fired = mutableListOf<KeyWebhookMapping>()
        val interceptor = KeyEventInterceptor(scheduler) { fired.add(it) }
        val single = mapping(slot = WebhookSlot.VOLUME_UP, keyCode = KeyEvent.KEYCODE_CHANNEL_UP, triggerMode = TriggerMode.SINGLE_PRESS)
        val long = mapping(slot = WebhookSlot.MUTE, keyCode = KeyEvent.KEYCODE_CHANNEL_UP, triggerMode = TriggerMode.LONG_PRESS)
        val list = listOf(single, long)

        // Short tap -> single press fires on UP
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 0, false, list))
        assertTrue(fired.isEmpty())
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP, 0, false, list))
        assertEquals(listOf(single), fired)

        // Long hold -> long press fires on timeout, UP does not fire single press
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 0, false, list))
        scheduler.runPending()
        assertEquals(listOf(single, long), fired)
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP, 0, false, list))
        assertEquals(listOf(single, long), fired)
    }

    @Test
    fun validWebhookUrlValidation() {
        assertTrue(WebhookMappingStore.isValidWebhookUrl("http://YOUR_HOMEASSISTANT_IP/api/webhook/firetv_vol_up"))
        assertTrue(WebhookMappingStore.isValidWebhookUrl("https://ha.local:8123/api/webhook/test"))
        assertFalse(WebhookMappingStore.isValidWebhookUrl(""))
        assertFalse(WebhookMappingStore.isValidWebhookUrl("ftp://YOUR_HOMEASSISTANT_IP/test"))
        assertFalse(WebhookMappingStore.isValidWebhookUrl("not-a-url"))
    }

    @Test
    fun volumeAndMuteKeycodesAreInterceptedInSinglePressMode() {
        val scheduler = FakeScheduler()
        val fired = mutableListOf<KeyWebhookMapping>()
        val interceptor = KeyEventInterceptor(scheduler) { fired.add(it) }
        val volUp = mapping(slot = WebhookSlot.VOLUME_UP, keyCode = KeyEvent.KEYCODE_VOLUME_UP)
        val volDown = mapping(slot = WebhookSlot.VOLUME_DOWN, keyCode = KeyEvent.KEYCODE_VOLUME_DOWN)
        val mute = mapping(slot = WebhookSlot.MUTE, keyCode = KeyEvent.KEYCODE_VOLUME_MUTE)

        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0, false, listOf(volUp)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0, false, listOf(volUp)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 0, false, listOf(volDown)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN, 0, false, listOf(volDown)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, 0, false, listOf(mute)))
        assertTrue(interceptor.handleKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_MUTE, 0, false, listOf(mute)))
        assertEquals(listOf(volUp, volDown, mute), fired)
    }

    @Test
    fun stockSettingsPackagesExcludedFromStockLaunchers() {
        assertTrue(
            HomeRedirectService.isExcludedHomeCandidate(
                "com.amazon.tv.settings.v2",
                "com.amazon.tv.settings.v2.system.FallbackHome"
            )
        )
        assertTrue(
            HomeRedirectService.isExcludedHomeCandidate(
                "com.android.tv.settings",
                "com.android.tv.settings.FallbackHome"
            )
        )
        assertFalse(
            HomeRedirectService.isExcludedHomeCandidate(
                "com.amazon.tv.launcher",
                "com.amazon.tv.launcher.ui.HomeActivity_vNext"
            )
        )
        assertTrue(HomeRedirectService.isStockLauncherSettings("com.amazon.tv.launcher.ui.MainSettingsActivity"))
        assertTrue(HomeRedirectService.isStockLauncherSettings("com.amazon.tv.launcher.ui.SettingsActivity"))
        assertFalse(HomeRedirectService.isStockLauncherSettings("com.amazon.tv.launcher.ui.HomeActivity_vNext"))
        assertTrue(HomeRedirectService.isGlobalSettingsShortcutKey(KeyEvent.KEYCODE_MENU))
        assertTrue(HomeRedirectService.isGlobalSettingsShortcutKey(KeyEvent.KEYCODE_SETTINGS))
        assertFalse(HomeRedirectService.isGlobalSettingsShortcutKey(KeyEvent.KEYCODE_HOME))
        assertFalse(HomeRedirectService.isGlobalSettingsShortcutKey(KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(
            HomeRedirectService.isSettingsHudActivity(
                "com.amazon.tv.settings.v2",
                "com.amazon.tv.settings.v2.hud.HudActivity"
            )
        )
        assertFalse(
            HomeRedirectService.isSettingsHudActivity(
                "com.amazon.tv.settings.v2",
                "com.amazon.tv.settings.v2.tv.device.DeviceActivity"
            )
        )
        assertTrue(
            HomeRedirectService.isSettingsHudActivity(
                "com.amazon.tv.quicksettings",
                "com.amazon.tv.quicksettings.QuickSettingsActivity"
            )
        )
    }

    @Test
    fun fireOsLogcatFallbackParsesActivityEventsAcrossFireOsVersions() {
        val focused = FireOsLogcatFallbackMonitor.parseActivityEventLine(
            "I/am_focused_activity: [0,com.amazon.tv.launcher/.ui.HomeActivity_vNext,bringingFoundTaskToFront]"
        )
        assertEquals(
            FireOsLogcatFallbackMonitor.ActivityEvent(
                tag = "am_focused_activity",
                packageName = "com.amazon.tv.launcher",
                className = "com.amazon.tv.launcher.ui.HomeActivity_vNext"
            ),
            focused
        )

        val newIntent = FireOsLogcatFallbackMonitor.parseActivityEventLine(
            "I/am_new_intent: [0,62727064,252,com.amazon.tv.launcher/.ui.HomeActivity_vNext,android.intent.action.MAIN,NULL,NULL,270532608]"
        )
        assertEquals("com.amazon.tv.launcher", newIntent?.packageName)
        assertEquals("com.amazon.tv.launcher.ui.HomeActivity_vNext", newIntent?.className)

        val hud = FireOsLogcatFallbackMonitor.parseActivityEventLine(
            "I/am_focused_activity: [0,com.amazon.tv.settings.v2/.hud.HudActivity,startedActivity]"
        )
        assertEquals("com.amazon.tv.settings.v2", hud?.packageName)
        assertEquals("com.amazon.tv.settings.v2.hud.HudActivity", hud?.className)

        val wmResumed = FireOsLogcatFallbackMonitor.parseActivityEventLine(
            "I/wm_resumed_activity: [0,55718813,com.amazon.firehomestarter/com.amazon.firehomestarter.HomeStarterActivity]"
        )
        assertEquals("com.amazon.firehomestarter", wmResumed?.packageName)
        assertEquals("com.amazon.firehomestarter.HomeStarterActivity", wmResumed?.className)

        assertEquals(
            null,
            FireOsLogcatFallbackMonitor.parseActivityEventLine("I/am_pss  : [10258,10118,com.amazon.tv.launcher,100,200,300]")
        )
    }

    @Test
    fun fireOsLogcatFallbackParsesKeyLogLines() {
        assertEquals(
            FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_MENU, null),
            FireOsLogcatFallbackMonitor.parseKeyLogLine("I/OZ-DCS:KeyPressReceiver: Received keyCode: KEYCODE_MENU")
        )
        assertEquals(
            FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_UP, null),
            FireOsLogcatFallbackMonitor.parseKeyLogLine("I/OZ-DCS:KeyPressReceiver: Received keyCode: KEYCODE_VOLUME_UP")
        )
        assertEquals(
            FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_MUTE, null),
            FireOsLogcatFallbackMonitor.parseKeyLogLine("I/OZ-DCS:KeyPressReceiver: Received keyCode: KEYCODE_VOLUME_MUTE")
        )
        assertEquals(
            FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN),
            FireOsLogcatFallbackMonitor.parseKeyLogLine("I/com_amazon_devicecont..: Received Key name: VOLUME_DOWN, code: 25, action: 0")
        )
        assertEquals(
            FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP),
            FireOsLogcatFallbackMonitor.parseKeyLogLine("I/com_amazon_devicecont..: Received Key name: VOLUME_DOWN, code: 25, action: 1")
        )
        assertEquals(
            null,
            FireOsLogcatFallbackMonitor.parseKeyLogLine("I/FireTVKeyPolicyManager: Dynamic key mapping has been enabled")
        )
        assertTrue(
            FireOsLogcatFallbackMonitor.isHomeButtonPressLine(
                "I/OZ-DCS:HomePressReceiver: DCS amazon.intent.action.HOME_PRESSED received, DCS started"
            )
        )
        assertTrue(
            FireOsLogcatFallbackMonitor.isHomeButtonPressLine(
                "I/OZ-DCS:JavaControlApiHandler: processHomeButtonPress"
            )
        )
        assertFalse(
            FireOsLogcatFallbackMonitor.isHomeButtonPressLine(
                "I/OZ-DCS:KeyPressReceiver: Received keyCode: KEYCODE_MENU"
            )
        )
        assertTrue(
            FireOsLogcatFallbackMonitor.isHomeLongPressLine(
                "W/WindowManager: Undefined home long press behavior: 3"
            )
        )
        assertTrue(
            FireOsLogcatFallbackMonitor.isHomeLongPressLine(
                "D/FireTVKeyPolicyManager: Broadcasting the HOME long press for non child profile"
            )
        )
        assertFalse(
            FireOsLogcatFallbackMonitor.isHomeLongPressLine(
                "I/OZ-DCS:HomePressReceiver: DCS amazon.intent.action.HOME_PRESSED received"
            )
        )
    }

    @Test
    fun keyPressSynthesizerDistinguishesShortTapLongHoldAndAutoRelease() {
        val scheduler = FakeScheduler()
        var nowMs = 1_000L
        val emitted = mutableListOf<Triple<Int, Int, Int>>()
        val synth = FireOsLogcatFallbackMonitor.KeyPressSynthesizer(
            scheduler = scheduler,
            nowProvider = { nowMs },
            onKeyEvent = { action, keyCode, repeat -> emitted.add(Triple(action, keyCode, repeat)) }
        )

        // Short tap: DOWN at t=1000, UP at t=1090
        synth.onRawKeyEvent(FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_MENU, null))
        nowMs = 1_090L
        synth.onRawKeyEvent(FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_MENU, null))
        assertEquals(
            listOf(
                Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU, 0),
                Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU, 0)
            ),
            emitted
        )

        // Long hold: DOWN at t=2000, repeat at t=2450, then quiet release timeout
        emitted.clear()
        nowMs = 2_000L
        synth.onRawKeyEvent(FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_UP, null))
        nowMs = 2_450L
        synth.onRawKeyEvent(FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_UP, null))
        assertEquals(
            listOf(
                Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0),
                Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 1)
            ),
            emitted
        )
        scheduler.runPending()
        assertEquals(
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0),
            emitted.last()
        )

        // Explicit action events pass straight through
        emitted.clear()
        synth.onRawKeyEvent(FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN))
        synth.onRawKeyEvent(FireOsLogcatFallbackMonitor.KeyLogEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP))
        assertEquals(
            listOf(
                Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 0),
                Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN, 0)
            ),
            emitted
        )
    }

    @Test
    fun fireOsVolumeKeyMonitorParsesVolumeUpAndDownLinesOnly() {
        assertEquals(
            KeyEvent.ACTION_DOWN to KeyEvent.KEYCODE_VOLUME_UP,
            FireOsVolumeKeyMonitor.parseVolumeKeyLine("Received Key name: VOLUME_UP, code: 24, action: 0")
        )
        assertEquals(
            KeyEvent.ACTION_UP to KeyEvent.KEYCODE_VOLUME_UP,
            FireOsVolumeKeyMonitor.parseVolumeKeyLine("Received Key name: VOLUME_UP, code: 24, action: 1")
        )
        assertEquals(
            KeyEvent.ACTION_DOWN to KeyEvent.KEYCODE_VOLUME_DOWN,
            FireOsVolumeKeyMonitor.parseVolumeKeyLine("Received Key name: VOLUME_DOWN, code: 25, action: 0")
        )
        assertEquals(
            null,
            FireOsVolumeKeyMonitor.parseVolumeKeyLine("Received Key name: VOLUME_MUTE, code: 164, action: 0")
        )
        assertEquals(
            null,
            FireOsVolumeKeyMonitor.parseVolumeKeyLine("Received Key name: FAST_FORWARD, code: 90, action: 0")
        )
    }

    @Test
    fun screensaverPrefsFormatsTimeoutsAndDetectsMediaUsage() {
        assertEquals("Off", ScreensaverPrefs.formatTimeoutLabel(0L))
        assertEquals("1 min", ScreensaverPrefs.formatTimeoutLabel(60_000L))
        assertEquals("3 min", ScreensaverPrefs.formatTimeoutLabel(180_000L))
        assertEquals("5 min", ScreensaverPrefs.formatTimeoutLabel(300_000L))
        assertEquals("30 min", ScreensaverPrefs.formatTimeoutLabel(1_800_000L))
        assertTrue(ScreensaverPrefs.isMediaUsage(AudioAttributes.USAGE_MEDIA))
        assertTrue(ScreensaverPrefs.isMediaUsage(AudioAttributes.USAGE_GAME))
        assertFalse(ScreensaverPrefs.isMediaUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION))
    }

    @Test
    fun settingsShortcutModesControlGlobalKeyAndHudInterception() {
        val global = SettingsShortcutPrefs.Mode.GLOBAL_ALL
        val settingsOnly = SettingsShortcutPrefs.Mode.SETTINGS_KEY_ONLY
        val launcherOnly = SettingsShortcutPrefs.Mode.LAUNCHER_ONLY

        assertEquals(settingsOnly, global.next())
        assertEquals(launcherOnly, settingsOnly.next())
        assertEquals(global, launcherOnly.next())
        assertEquals(global, SettingsShortcutPrefs.Mode.fromStorageValue(null))
        assertEquals(settingsOnly, SettingsShortcutPrefs.Mode.fromStorageValue("settings_key_only"))
        assertEquals(launcherOnly, SettingsShortcutPrefs.Mode.fromStorageValue("launcher_only"))

        assertTrue(SettingsShortcutPrefs.shouldInterceptGlobalKey(global, KeyEvent.KEYCODE_MENU))
        assertFalse(SettingsShortcutPrefs.shouldInterceptGlobalKey(global, KeyEvent.KEYCODE_MENU, isAllAppsVisible = true))
        assertTrue(SettingsShortcutPrefs.shouldInterceptGlobalKey(global, KeyEvent.KEYCODE_SETTINGS, isAllAppsVisible = true))
        assertTrue(SettingsShortcutPrefs.shouldInterceptGlobalKey(global, KeyEvent.KEYCODE_SETTINGS))
        assertTrue(SettingsShortcutPrefs.shouldInterceptSettingsHud(global))

        assertFalse(SettingsShortcutPrefs.shouldInterceptGlobalKey(settingsOnly, KeyEvent.KEYCODE_MENU))
        assertTrue(SettingsShortcutPrefs.shouldInterceptGlobalKey(settingsOnly, KeyEvent.KEYCODE_SETTINGS))
        assertTrue(SettingsShortcutPrefs.shouldInterceptSettingsHud(settingsOnly))

        assertFalse(SettingsShortcutPrefs.shouldInterceptGlobalKey(launcherOnly, KeyEvent.KEYCODE_MENU))
        assertFalse(SettingsShortcutPrefs.shouldInterceptGlobalKey(launcherOnly, KeyEvent.KEYCODE_SETTINGS))
        assertFalse(SettingsShortcutPrefs.shouldInterceptSettingsHud(launcherOnly))
    }

    @Test
    fun homeShortcutPrefsSanitizesKeysAndBuildsInterceptorMappings() {
        assertEquals(KeyEvent.KEYCODE_UNKNOWN, HomeShortcutPrefs.sanitizeKeyCode(KeyEvent.KEYCODE_HOME))
        assertEquals(KeyEvent.KEYCODE_UNKNOWN, HomeShortcutPrefs.sanitizeKeyCode(KeyEvent.KEYCODE_BACK))
        assertEquals(KeyEvent.KEYCODE_UNKNOWN, HomeShortcutPrefs.sanitizeKeyCode(KeyEvent.KEYCODE_POWER))
        assertEquals(KeyEvent.KEYCODE_MEDIA_REWIND, HomeShortcutPrefs.sanitizeKeyCode(KeyEvent.KEYCODE_MEDIA_REWIND))

        val unbound = HomeShortcutPrefs.Binding(KeyEvent.KEYCODE_UNKNOWN, TriggerMode.SINGLE_PRESS)
        assertFalse(unbound.isBound)
        assertTrue(HomeShortcutPrefs.toInterceptorMappings(unbound).isEmpty())

        val bound = HomeShortcutPrefs.Binding(KeyEvent.KEYCODE_MEDIA_REWIND, TriggerMode.LONG_PRESS)
        assertTrue(bound.isBound)
        val mappings = HomeShortcutPrefs.toInterceptorMappings(bound)
        assertEquals(1, mappings.size)
        assertEquals(KeyEvent.KEYCODE_MEDIA_REWIND, mappings.first().keyCode)
        assertEquals(TriggerMode.LONG_PRESS, mappings.first().triggerMode)
    }

    @Test
    fun webhookDispatcherSendsEmptyHttpPost() {
        var receivedMethod: String? = null
        var receivedBodyLength = -1
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/webhook/firetv_vol_up") { exchange ->
            receivedMethod = exchange.requestMethod
            receivedBodyLength = exchange.requestBody.readBytes().size
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val port = server.address.port
            val result = WebhookDispatcher.executePost("http://127.0.0.1:$port/api/webhook/firetv_vol_up")
            assertTrue(result.success)
            assertEquals(200, result.statusCode)
            assertEquals("POST", receivedMethod)
            assertEquals(0, receivedBodyLength)
        } finally {
            server.stop(0)
        }
    }
}

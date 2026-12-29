package com.glassdock.launcher

import android.content.Context
import android.view.KeyEvent

/**
 * Persists an optional zero-delay "Instant Home Key" binding used on Fire OS 6 / 7 devices
 * where Amazon blocks third-party AccessibilityServices and Android's stopAppSwitches() adds
 * a 5-second delay to the physical Home button.
 *
 * Non-Home keys do not trigger stopAppSwitches(), so pressing the bound key jumps directly
 * to Glass Dock Home in ~100 ms.
 */
object HomeShortcutPrefs {

    private const val PREFS_NAME = "glassdock_home_shortcut"
    private const val KEY_CODE = "home_shortcut_key_code"
    private const val KEY_TRIGGER_MODE = "home_shortcut_trigger_mode"

    data class Binding(
        val keyCode: Int,
        val triggerMode: TriggerMode
    ) {
        val isBound: Boolean
            get() = keyCode != KeyEvent.KEYCODE_UNKNOWN && keyCode != KeyEvent.KEYCODE_HOME
    }

    fun load(context: Context): Binding {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val code = prefs.getInt(KEY_CODE, KeyEvent.KEYCODE_UNKNOWN)
            val mode = TriggerMode.fromStorage(prefs.getString(KEY_TRIGGER_MODE, null))
            Binding(
                keyCode = sanitizeKeyCode(code),
                triggerMode = mode
            )
        }.getOrDefault(Binding(KeyEvent.KEYCODE_UNKNOWN, TriggerMode.SINGLE_PRESS))
    }

    fun save(context: Context, binding: Binding) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_CODE, sanitizeKeyCode(binding.keyCode))
                .putString(KEY_TRIGGER_MODE, binding.triggerMode.storageValue)
                .apply()
        }
    }

    fun clear(context: Context) {
        save(context, Binding(KeyEvent.KEYCODE_UNKNOWN, TriggerMode.SINGLE_PRESS))
    }

    internal fun sanitizeKeyCode(keyCode: Int): Int {
        return when (keyCode) {
            KeyEvent.KEYCODE_UNKNOWN,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_POWER -> KeyEvent.KEYCODE_UNKNOWN
            else -> if (keyCode > 0) keyCode else KeyEvent.KEYCODE_UNKNOWN
        }
    }

    internal fun toInterceptorMappings(binding: Binding): List<KeyWebhookMapping> {
        if (!binding.isBound) return emptyList()
        return listOf(
            KeyWebhookMapping(
                slot = WebhookSlot.VOLUME_UP,
                enabled = true,
                keyCode = binding.keyCode,
                triggerMode = binding.triggerMode,
                webhookUrl = ""
            )
        )
    }

    fun formatSummary(binding: Binding): String {
        if (!binding.isBound) return "Not bound · Instant Home on Fire OS 6/7"
        val keyName = WebhookMappingStore.formatKeyName(binding.keyCode)
        return "$keyName (${binding.triggerMode.label})"
    }
}

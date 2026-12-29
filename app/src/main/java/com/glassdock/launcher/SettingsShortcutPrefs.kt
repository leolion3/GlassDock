package com.glassdock.launcher

import android.content.Context
import android.view.KeyEvent

/**
 * Controls how Glass Dock intercepts remote Settings / Menu buttons globally outside the launcher.
 *
 * On the Glass Dock Home screen itself, Menu and Settings always open SettingsHubActivity so the
 * user can never lose access to settings.
 */
object SettingsShortcutPrefs {

    private const val PREFS_NAME = "glassdock_settings_shortcut"
    private const val KEY_MODE = "shortcut_mode"

    enum class Mode(val storageValue: String, val label: String, val toastDescription: String) {
        GLOBAL_ALL(
            storageValue = "global_all",
            label = "Global: Settings & Menu",
            toastDescription = "Global (Settings & Menu in all apps)"
        ),
        SETTINGS_KEY_ONLY(
            storageValue = "settings_key_only",
            label = "Settings key only (pass Menu)",
            toastDescription = "Settings key only (Menu passes to apps)"
        ),
        LAUNCHER_ONLY(
            storageValue = "launcher_only",
            label = "Glass Dock only (pass to apps)",
            toastDescription = "Glass Dock only (pass both keys to apps)"
        );

        fun next(): Mode {
            val all = entries
            return all[(ordinal + 1) % all.size]
        }

        companion object {
            fun fromStorageValue(raw: String?): Mode {
                return entries.firstOrNull { it.storageValue == raw } ?: GLOBAL_ALL
            }
        }
    }

    fun getMode(context: Context): Mode {
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            Mode.fromStorageValue(prefs.getString(KEY_MODE, null))
        }.getOrDefault(Mode.GLOBAL_ALL)
    }

    fun setMode(context: Context, mode: Mode) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MODE, mode.storageValue)
                .apply()
        }
    }

    fun cycleMode(context: Context): Mode {
        val next = getMode(context).next()
        setMode(context, next)
        return next
    }

    fun shouldInterceptGlobalKey(context: Context, keyCode: Int): Boolean {
        return shouldInterceptGlobalKey(
            mode = getMode(context),
            keyCode = keyCode,
            isAllAppsVisible = AllAppsActivity.isRunning
        )
    }

    fun shouldInterceptSettingsHud(context: Context): Boolean {
        return shouldInterceptSettingsHud(getMode(context))
    }

    internal fun shouldInterceptGlobalKey(
        mode: Mode,
        keyCode: Int,
        isAllAppsVisible: Boolean = false
    ): Boolean {
        if (isAllAppsVisible && keyCode == KeyEvent.KEYCODE_MENU) {
            return false
        }
        return when (mode) {
            Mode.GLOBAL_ALL -> keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS
            Mode.SETTINGS_KEY_ONLY -> keyCode == KeyEvent.KEYCODE_SETTINGS
            Mode.LAUNCHER_ONLY -> false
        }
    }

    internal fun shouldInterceptSettingsHud(mode: Mode): Boolean {
        return when (mode) {
            Mode.GLOBAL_ALL,
            Mode.SETTINGS_KEY_ONLY -> true
            Mode.LAUNCHER_ONLY -> false
        }
    }
}

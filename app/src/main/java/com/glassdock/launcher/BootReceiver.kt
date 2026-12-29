package com.glassdock.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ensures Glass Dock launches promptly on boot and keeps the logcat fallback listener active on
 * Fire OS 6/7 devices where Amazon blocks third-party AccessibilityServices from binding.
 *
 * Uses LOCKED_BOOT_COMPLETED + high priority so Glass Dock starts right alongside the system
 * instead of waiting behind dozens of stock Fire OS BOOT_COMPLETED receivers.
 *
 * On devices where [HomeRedirectService] (AccessibilityService) is active (Fire OS 8, Android TV,
 * Google TV), this receiver does not start the fallback service.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED -> {
                if (HomeRedirectService.isAccessibilityActive(context)) {
                    return
                }
                val unlocked = isUserUnlocked(context)
                val shouldLaunchHome = unlocked && bootHomeLaunched.compareAndSet(false, true)
                val startedFallback = LogcatRedirectService.ensureStartedIfNeeded(
                    context = context,
                    launchHomeOnStart = shouldLaunchHome
                )
                if (!startedFallback && shouldLaunchHome) {
                    HomeRedirectService.launchGlassDock(context)
                }
            }

            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (HomeRedirectService.isAccessibilityActive(context)) {
                    return
                }
                val startedFallback = LogcatRedirectService.ensureStartedIfNeeded(
                    context = context,
                    launchHomeOnStart = true
                )
                if (!startedFallback) {
                    HomeRedirectService.launchGlassDock(context)
                }
            }
        }
    }

    private fun isUserUnlocked(context: Context): Boolean {
        val um = context.getSystemService(Context.USER_SERVICE) as? UserManager ?: return true
        return runCatching { um.isUserUnlocked }.getOrDefault(true)
    }

    companion object {
        private val bootHomeLaunched = AtomicBoolean(false)
    }
}

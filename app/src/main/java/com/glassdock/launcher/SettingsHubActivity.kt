package com.glassdock.launcher

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Platform-agnostic TV settings hub supporting Fire OS, Android TV, and Google TV,
 * plus Glass Dock in-app GitHub Releases updater and weather unit preferences.
 */
class SettingsHubActivity : Activity() {

    private data class SettingsItem(
        val key: String,
        val iconType: String,
        val title: String,
        val subtitle: String,
        val accentHex: String,
        val tileTopHex: String,
        val tileBottomHex: String,
        val componentClass: String? = null,
        val fallbackActions: List<String> = emptyList(),
        val onCustomClick: (() -> Unit)? = null
    )

    private val isFireTv: Boolean by lazy { detectFireTvEnvironment() }
    private val allItems: List<SettingsItem> by lazy { buildSettingsItems() }

    private var updateSubtitleView: TextView? = null
    private var weatherSubtitleView: TextView? = null

    private var updateDialog: Dialog? = null
    private var dialogStatusView: TextView? = null
    private var dialogNotesView: TextView? = null
    private var dialogProgressTrack: FrameLayout? = null
    private var dialogProgressFill: View? = null
    private var dialogPrimaryBtn: TextView? = null
    private var dialogAutoBtn: TextView? = null

    private val updateListener: (UpdateState) -> Unit = { state ->
        if (!isFinishing && !isDestroyed) {
            renderUpdateCardSubtitle(state)
            renderUpdateDialogState(state)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRoot())
        if (intent.getBooleanExtra(EXTRA_OPEN_UPDATER, false)) {
            window.decorView.post {
                if (!isFinishing && !isDestroyed) openUpdateDialog()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        UpdateManager.addListener(updateListener)
        refreshWeatherSubtitle()
    }

    override fun onPause() {
        UpdateManager.removeListener(updateListener)
        super.onPause()
    }

    override fun onDestroy() {
        updateDialog?.dismiss()
        updateDialog = null
        super.onDestroy()
    }

    private fun buildRoot(): ScrollView = ScrollView(this).apply {
        background = UiTheme.backdrop()
        isFillViewport = true
        clipChildren = false
        clipToPadding = false
        addView(buildContainer())
    }

    private fun buildContainer(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(52), dp(36), dp(52), dp(44))
        clipChildren = false
        clipToPadding = false
        addView(buildHeader())
        addView(buildAvailableGrid())
    }

    private fun buildHeader(): FrameLayout = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(24) }
        addView(buildHeaderTitle())
        addView(buildHeaderHint())
    }

    private fun buildHeaderTitle(): TextView = TextView(this).apply {
        text = if (isFireTv) "Fire TV Settings" else "TV Settings"
        textSize = 26f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.CENTER_VERTICAL
        )
    }

    private fun buildHeaderHint(): TextView = TextView(this).apply {
        text = "v${UpdateManager.currentVersionName(this@SettingsHubActivity)}  ·  Back to return"
        textSize = 13f
        setTextColor(Color.parseColor("#6E7C8E"))
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL
        )
    }

    private fun buildAvailableGrid(): GridLayout = GridLayout(this).apply {
        columnCount = 3
        clipChildren = false
        clipToPadding = false
        populateGrid(this, allItems.filter(::isItemAvailable))
    }

    private fun populateGrid(grid: GridLayout, items: List<SettingsItem>) {
        items.forEachIndexed { idx, item ->
            val card = buildSettingsCard(item)
            grid.addView(card)
            if (idx == 0) card.requestFocus()
        }
    }

    private fun buildSettingsCard(item: SettingsItem): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isFocusableInTouchMode = true
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = UiTheme.glassCard(context, item.accentHex, false)
        layoutParams = GridLayout.LayoutParams().apply {
            width = dp(268)
            height = dp(86)
            setMargins(dp(8), dp(8), dp(8), dp(8))
        }
        addView(buildCardIcon(item))
        addView(buildCardLabels(item))
        bindCardInteractions(this, item)
    }

    private fun buildCardIcon(item: SettingsItem): FrameLayout = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) }
        background = UiTheme.iconTile(context, item.tileTopHex, item.tileBottomHex, radiusDp = 14)
        addView(UtilityIconView(context, item.iconType))
    }

    private fun buildCardLabels(item: SettingsItem): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        addView(buildLabelText(item.title, 15f, Color.WHITE, Typeface.BOLD, 0))
        val subtitle = buildLabelText(
            item.subtitle,
            12f,
            Color.parseColor("#7E8C9E"),
            Typeface.NORMAL,
            dp(2)
        )
        when (item.key) {
            KEY_UPDATE_CARD -> updateSubtitleView = subtitle
            KEY_WEATHER_CARD -> weatherSubtitleView = subtitle
        }
        addView(subtitle)
    }

    private fun buildLabelText(
        content: String,
        sizeSp: Float,
        color: Int,
        style: Int,
        topPaddingPx: Int
    ): TextView = TextView(this).apply {
        text = content
        textSize = sizeSp
        typeface = Typeface.create("sans-serif-medium", style)
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, topPaddingPx, 0, 0)
    }

    private fun bindCardInteractions(card: LinearLayout, item: SettingsItem) {
        card.setOnFocusChangeListener { view, focused ->
            view.animateFocus(focused, 1.04f)
            view.background = UiTheme.glassCard(this, item.accentHex, focused)
        }
        card.setOnClickListener { openSubSetting(item) }
    }

    private fun openSubSetting(item: SettingsItem) {
        val customAction = item.onCustomClick
        if (customAction != null) {
            customAction()
            return
        }
        launchSystemSetting(item)
    }

    private fun toggleWeatherUnit() {
        val nextFahrenheit = !WeatherClient.isFahrenheit(this)
        WeatherClient.setFahrenheit(this, nextFahrenheit)
        refreshWeatherSubtitle()
        val label = if (nextFahrenheit) "Fahrenheit (°F)" else "Celsius (°C)"
        Toast.makeText(this, "Weather units set to $label", Toast.LENGTH_SHORT).show()
    }

    private fun weatherSubtitleText(): String {
        val unit = if (WeatherClient.isFahrenheit(this)) "°F (Fahrenheit)" else "°C (Celsius)"
        val city = WeatherClient.cachedCity(this)
        return if (city != null) "$city · $unit" else "Auto location · $unit"
    }

    private fun refreshWeatherSubtitle() {
        weatherSubtitleView?.text = weatherSubtitleText()
    }

    private fun renderUpdateCardSubtitle(state: UpdateState) {
        val view = updateSubtitleView ?: return
        val current = UpdateManager.currentVersionName(this)
        view.text = when (state) {
            is UpdateState.Idle -> "v$current · Check GitHub Releases"
            is UpdateState.Checking -> "Checking GitHub Releases..."
            is UpdateState.UpToDate -> "v${state.currentVersion} · Up to date"
            is UpdateState.Available -> "v${state.release.versionName} available"
            is UpdateState.Downloading -> "Downloading v${state.release.versionName} (${state.progressPercent}%)"
            is UpdateState.ReadyToInstall -> "Ready to install v${state.release.versionName}"
            is UpdateState.Error -> state.message
        }
    }

    private fun openUpdateDialog() {
        updateDialog?.dismiss()

        val dialog = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(24), dp(28), dp(24))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F00C1322"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(500), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        card.addView(TextView(this).apply {
            text = "Glass Dock Updates"
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })

        val statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#9FB0C4"))
            setPadding(0, dp(8), 0, dp(12))
        }
        dialogStatusView = statusView
        card.addView(statusView)

        val progressFill = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(Color.parseColor("#38BDF8"))
            }
            layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        dialogProgressFill = progressFill

        val progressTrack = FrameLayout(this).apply {
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(Color.parseColor("#24FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(8)
            ).apply { bottomMargin = dp(12) }
            addView(progressFill)
        }
        dialogProgressTrack = progressTrack
        card.addView(progressTrack)

        val notesView = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        dialogNotesView = notesView

        val notesScroller = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(130)
            ).apply { bottomMargin = dp(18) }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#59060B14"))
                setStroke(dp(1), Color.parseColor("#1AFFFFFF"))
            }
            addView(notesView)
        }
        card.addView(notesScroller)

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        val autoBtn = buildDialogButton(autoDownloadLabel()) {
            val next = !UpdateManager.isAutoDownloadEnabled(this)
            UpdateManager.setAutoDownloadEnabled(this, next)
            dialogAutoBtn?.text = autoDownloadLabel()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(10)
        }
        dialogAutoBtn = autoBtn

        val primaryBtn = buildDialogButton("Check Now") {
            handleUpdatePrimaryAction()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(10)
        }
        dialogPrimaryBtn = primaryBtn

        val closeBtn = buildDialogButton("Close") {
            dialog.dismiss()
        }

        buttonRow.addView(autoBtn)
        buttonRow.addView(primaryBtn)
        buttonRow.addView(closeBtn)
        card.addView(buttonRow)

        dialog.setContentView(card)
        dialog.setOnDismissListener {
            updateDialog = null
            dialogStatusView = null
            dialogNotesView = null
            dialogProgressTrack = null
            dialogProgressFill = null
            dialogPrimaryBtn = null
            dialogAutoBtn = null
        }

        updateDialog = dialog
        dialog.show()
        dialog.window?.setLayout(dp(520), LinearLayout.LayoutParams.WRAP_CONTENT)
        renderUpdateDialogState(UpdateManager.currentState)
        primaryBtn.requestFocus()

        if (UpdateManager.currentState is UpdateState.Idle) {
            UpdateManager.checkForUpdates(this, force = true)
        }
    }

    private fun buildDialogButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = UiTheme.pillButton(context, false)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnFocusChangeListener { v, focused ->
                v.background = UiTheme.pillButton(context, focused)
                setTextColor(if (focused) Color.WHITE else Color.parseColor("#CBD5E1"))
            }
            setOnClickListener { onClick() }
        }

    private fun autoDownloadLabel(): String {
        return if (UpdateManager.isAutoDownloadEnabled(this)) {
            "Auto-download: ON"
        } else {
            "Auto-download: OFF"
        }
    }

    private fun handleUpdatePrimaryAction() {
        when (val state = UpdateManager.currentState) {
            is UpdateState.ReadyToInstall -> UpdateManager.installUpdate(this, state.apkFile)
            is UpdateState.Available -> UpdateManager.downloadUpdate(this, state.release)
            is UpdateState.Error -> {
                if (state.release != null) {
                    UpdateManager.downloadUpdate(this, state.release)
                } else {
                    UpdateManager.checkForUpdates(this, force = true)
                }
            }

            is UpdateState.Idle,
            is UpdateState.UpToDate -> UpdateManager.checkForUpdates(this, force = true)

            is UpdateState.Checking,
            is UpdateState.Downloading -> Unit
        }
    }

    private fun renderUpdateDialogState(state: UpdateState) {
        if (updateDialog?.isShowing != true) return

        val installed = UpdateManager.currentVersionName(this)
        val statusView = dialogStatusView ?: return
        val notesView = dialogNotesView ?: return
        val track = dialogProgressTrack ?: return
        val fill = dialogProgressFill ?: return
        val primary = dialogPrimaryBtn ?: return

        when (state) {
            is UpdateState.Idle -> {
                statusView.text = "Installed: v$installed · Ready to check GitHub Releases."
                notesView.text = "Updates are fetched directly from github.com/${BuildConfig.GITHUB_REPO}/releases."
                track.visibility = View.GONE
                primary.text = "Check Now"
                primary.isEnabled = true
            }

            is UpdateState.Checking -> {
                statusView.text = "Installed: v$installed · Checking for updates..."
                notesView.text = "Contacting GitHub Releases API..."
                track.visibility = View.GONE
                primary.text = "Checking..."
                primary.isEnabled = false
            }

            is UpdateState.UpToDate -> {
                statusView.text = "You're up to date on Glass Dock v${state.currentVersion}."
                notesView.text = "No newer release was found on GitHub."
                track.visibility = View.GONE
                primary.text = "Check Again"
                primary.isEnabled = true
            }

            is UpdateState.Available -> {
                val sizeMb = formatMegabytes(state.release.apkSizeBytes)
                statusView.text = "Update available: v${state.release.versionName} (installed v$installed · $sizeMb)"
                notesView.text = state.release.releaseNotes.ifBlank { "New Glass Dock release available." }
                track.visibility = View.GONE
                primary.text = "Download v${state.release.versionName}"
                primary.isEnabled = true
            }

            is UpdateState.Downloading -> {
                statusView.text = "Downloading v${state.release.versionName}... ${state.progressPercent}%"
                notesView.text = state.release.releaseNotes.ifBlank { "Downloading APK from GitHub Releases..." }
                track.visibility = View.VISIBLE
                track.post {
                    val widthPx = (track.width * (state.progressPercent / 100f)).toInt()
                    fill.layoutParams = FrameLayout.LayoutParams(
                        widthPx.coerceAtLeast(dp(6)),
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                primary.text = "Downloading ${state.progressPercent}%"
                primary.isEnabled = false
            }

            is UpdateState.ReadyToInstall -> {
                statusView.text = "v${state.release.versionName} is verified and ready to install (installed v$installed)."
                notesView.text = state.release.releaseNotes.ifBlank { "Press Install to open the system updater." }
                track.visibility = View.GONE
                primary.text = "Install v${state.release.versionName}"
                primary.isEnabled = true
            }

            is UpdateState.Error -> {
                statusView.text = "Update error: ${state.message}"
                notesView.text = state.release?.releaseNotes?.ifBlank { null }
                    ?: "Check your network connection or try again."
                track.visibility = View.GONE
                primary.text = if (state.release != null) "Retry Download" else "Retry Check"
                primary.isEnabled = true
            }
        }
    }

    private fun formatMegabytes(bytes: Long): String {
        if (bytes <= 0L) return "APK"
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(java.util.Locale.US, "%.1f MB", mb)
    }

    private fun launchSystemSetting(item: SettingsItem) {
        val intent = resolveLaunchIntent(item)
        if (intent != null && startSettingsIntent(intent)) return
        Toast.makeText(this, "${item.title} could not be opened", Toast.LENGTH_SHORT).show()
    }

    private fun startSettingsIntent(intent: Intent): Boolean {
        HomeRedirectService.pauseRedirectTemporarily()
        return runCatching { startActivity(intent) }.isSuccess
    }

    private fun isItemAvailable(item: SettingsItem): Boolean {
        return item.onCustomClick != null || resolveLaunchIntent(item) != null
    }

    private fun resolveLaunchIntent(item: SettingsItem): Intent? {
        return resolveDirectIntent(item.componentClass)
            ?: resolveFallbackIntent(item.fallbackActions)
    }

    private fun resolveDirectIntent(componentClass: String?): Intent? {
        if (componentClass.isNullOrBlank()) return null
        val intent = Intent().setComponent(ComponentName(FIRE_TV_SETTINGS_PACKAGE, componentClass))
        return intent.takeIf(::canLaunch)
    }

    private fun resolveFallbackIntent(actions: List<String>): Intent? {
        return actions.asSequence()
            .map(::Intent)
            .firstOrNull(::canLaunch)
    }

    private fun canLaunch(intent: Intent): Boolean {
        val info = packageManager.resolveActivity(intent, 0)?.activityInfo ?: return false
        if (!info.exported || info.packageName in BLOCKED_SETTINGS_HOSTS) return false
        val permission = info.permission ?: return true
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun detectFireTvEnvironment(): Boolean {
        val hasFireSettings = runCatching {
            packageManager.getPackageInfo(FIRE_TV_SETTINGS_PACKAGE, 0)
        }.isSuccess
        return hasFireSettings || Build.MANUFACTURER.equals("Amazon", ignoreCase = true)
    }

    private fun buildSettingsItems(): List<SettingsItem> = listOf(
        SettingsItem(
            "wifi",
            "wifi",
            "Network & Wi-Fi",
            "Wi-Fi, proxy & signal",
            "#38BDF8",
            "#0284C7",
            "#075985",
            "com.amazon.tv.settings.v2.tv.network.NetworkActivity",
            listOf(
                Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_NETWORK_OPERATOR_SETTINGS
            )
        ),
        SettingsItem(
            "display",
            "display",
            "Display & Sounds",
            "Resolution, HDR & audio",
            "#A78BFA",
            "#7C3AED",
            "#4C1D95",
            "com.amazon.tv.settings.v2.tv.display_sounds.DisplayAndSoundsActivity",
            listOf(
                Settings.ACTION_DISPLAY_SETTINGS,
                Settings.ACTION_SOUND_SETTINGS
            )
        ),
        SettingsItem(
            "apps",
            "apps",
            "Applications",
            "Manage apps & permissions",
            "#34D399",
            "#059669",
            "#065F46",
            "com.amazon.tv.settings.v2.tv.applications.ApplicationsActivity",
            listOf(
                Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS,
                Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS,
                Settings.ACTION_APPLICATION_SETTINGS
            )
        ),
        SettingsItem(
            "bluetooth",
            "bluetooth",
            "Remotes & Bluetooth",
            "Controllers & speakers",
            "#60A5FA",
            "#2563EB",
            "#1E3A8A",
            "com.amazon.tv.settings.v2.tv.controllers_bluetooth_devices.ControllersAndBluetoothActivity",
            listOf(
                Settings.ACTION_BLUETOOTH_SETTINGS,
                Settings.ACTION_INPUT_METHOD_SETTINGS
            )
        ),
        SettingsItem(
            "device",
            "device",
            if (isFireTv) "My Fire TV" else "Device & System",
            "About, ADB & restart",
            "#FB923C",
            "#EA580C",
            "#9A3412",
            "com.amazon.tv.settings.v2.tv.device.DeviceActivity",
            if (isFireTv) {
                listOf(Settings.ACTION_DEVICE_INFO_SETTINGS)
            } else {
                listOf(Settings.ACTION_DEVICE_INFO_SETTINGS, Settings.ACTION_SETTINGS)
            }
        ),
        SettingsItem(
            "preferences",
            "settings",
            if (isFireTv) "Preferences" else "System Settings",
            "Privacy, language & time",
            "#94A3B8",
            "#475569",
            "#1E293B",
            "com.amazon.tv.settings.v2.tv.preferences.PreferencesActivity",
            if (isFireTv) emptyList() else listOf(Settings.ACTION_SETTINGS)
        ),
        SettingsItem(
            "accessibility",
            "settings",
            "Accessibility",
            "Services & captions",
            "#F472B6",
            "#DB2777",
            "#831843",
            "com.amazon.tv.settings.v2.tv.accessibility.AccessibilityActivity",
            listOf(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        ),
        SettingsItem(
            "account",
            "device",
            "Account & Profile",
            if (isFireTv) "Amazon account settings" else "Accounts & sign-in",
            "#FBBF24",
            "#D97706",
            "#78350F",
            "com.amazon.tv.settings.v2.tv.my_account.MyAccountActivity",
            listOf(
                Settings.ACTION_SYNC_SETTINGS,
                Settings.ACTION_ADD_ACCOUNT
            )
        ),
        SettingsItem(
            "screensaver",
            "display",
            "Screensaver",
            "Start ambient clock now",
            "#38BDF8",
            "#0F172A",
            "#1E293B",
            onCustomClick = { startActivity(Intent(this, ScreensaverActivity::class.java)) }
        ),
        SettingsItem(
            KEY_WEATHER_CARD,
            "weather",
            "Weather Units",
            weatherSubtitleText(),
            "#FBBF24",
            "#B45309",
            "#78350F",
            onCustomClick = ::toggleWeatherUnit
        ),
        SettingsItem(
            KEY_UPDATE_CARD,
            "update",
            "Glass Dock Updates",
            "v${UpdateManager.currentVersionName(this)} · Check GitHub Releases",
            "#34D399",
            "#047857",
            "#064E3B",
            onCustomClick = ::openUpdateDialog
        )
    )

    companion object {
        const val EXTRA_OPEN_UPDATER = "open_updater"
        private const val KEY_UPDATE_CARD = "glassdock_updates"
        private const val KEY_WEATHER_CARD = "glassdock_weather"
        private const val FIRE_TV_SETTINGS_PACKAGE = "com.amazon.tv.settings.v2"
        private val BLOCKED_SETTINGS_HOSTS = setOf(
            "com.amazon.tv.launcher",
            "com.amazon.firehomestarter"
        )
    }
}

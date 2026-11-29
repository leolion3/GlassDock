#!/usr/bin/env bash
set -euo pipefail

APK_URL="https://github.com/leolion3/GlassDock/releases/latest/download/app-release.apk"
TMP_APK="$(mktemp /tmp/glassdock-XXXXXX.apk)"
trap 'rm -f "$TMP_APK"' EXIT

# 1. Verify ADB connection
if ! command -v adb >/dev/null 2>&1; then
  echo "Error: adb is not installed or not in PATH." >&2
  exit 1
fi

if ! adb get-state >/dev/null 2>&1; then
  echo "Error: No active ADB device found. Run 'adb connect <FIRE_TV_IP>:5555' first." >&2
  exit 1
fi

echo "==> Connected to $(adb get-serialno)"

# 2. Download latest Glass Dock APK
echo "==> Downloading latest Glass Dock release..."
curl -fsSL -o "$TMP_APK" "$APK_URL"

# 3. Speed up UI animations
echo "==> Speeding up UI animations (0.5x)..."
adb shell settings put global window_animation_scale 0.5 || true
adb shell settings put global transition_animation_scale 0.5 || true
adb shell settings put global animator_duration_scale 0.5 || true

# 4. Restrict background activity
echo "==> Restricting background activity..."
BG_PACKAGES=(
  com.netflix.ninja
  com.disney.disneyplus
  com.amazon.firetv.youtube
  com.amazon.firebat
  com.amazon.venezia
  com.amazon.ceviche
  com.amazon.prism.android.service
  com.amazon.whisperlink.core.android
  com.amazon.vizzini
  com.amazon.neo.minerva
  com.amazon.device.telemetry.emitter
)

for pkg in "${BG_PACKAGES[@]}"; do
  adb shell cmd appops set "$pkg" RUN_IN_BACKGROUND ignore >/dev/null 2>&1 || true
done

# 5. Disable OTA updates, telemetry, Alexa & bloatware
echo "==> Disabling OTA updates, telemetry, and bloatware (ignoring missing/protected packages)..."
DISABLE_PACKAGES=(
  # OTA updates
  com.amazon.device.software.ota
  com.amazon.device.software.ota.override
  com.amazon.settings.systemupdates
  # Telemetry, ads, ACR & diagnostics
  com.amazon.tv.acr
  com.amazon.ftvads.deeplinking
  com.amazon.hybridadidservice
  com.amazon.advertisingidsettings
  com.amazon.media.recommendations
  com.amazon.dp.logger
  com.amazon.perfcollection
  com.amazon.perfc
  com.amazon.wirelessmetrics.service
  com.amazon.device.crashmanager
  com.amazon.device.logmanager
  com.amazon.device.metrics
  com.amazon.tcomm
  com.amazon.client.metrics
  # Alexa voice & background services
  com.amazon.vizzini
  com.amazon.alexamediaplayer.runtime.ftv
  com.amazon.tv.alexanotifications
  com.amazon.tv.alexaalerts
  com.amazon.alexadirectivebrokerservice
  com.amazon.alexa.datastore.app
  # Built-in Amazon & pre-installed bloatware
  com.amazon.imdb.tv.android.app
  com.amazon.bueller.music
  com.amazon.bueller.photos
  com.amazon.ags.app
  com.amazon.amazonshop
  com.amazon.hedwig
  com.amazon.luna
  com.amazon.gamehub
  com.amazon.minitv.android.app
  com.amazon.shoptv.client
  com.amazon.shoptv.firetv.client
  com.amazon.cloud9
  com.amazon.tv.livetv
  com.amazon.smarthomemapviewapp
  com.amazon.spotify.mediabrowserservice
  com.amazon.sneakpeek
  com.amazon.tv.ftvambient
  com.amazon.tmm.tutorial
  com.amazon.storm.lightning.tutorial
  com.amazon.tv.releasenotes
  de.swr.ard.avp.mobile.android.amazon
)

for pkg in "${DISABLE_PACKAGES[@]}"; do
  adb shell pm disable-user --user 0 "$pkg" >/dev/null 2>&1 || true
done

# 6. Trim caches
echo "==> Trimming app caches..."
adb shell pm trim-caches 1G >/dev/null 2>&1 || true

# 7. Install Glass Dock & grant permissions
echo "==> Installing Glass Dock..."
adb install -r "$TMP_APK"

echo "==> Configuring Glass Dock as default launcher..."
adb shell cmd package set-home-activity com.glassdock.launcher/.HomeActivity >/dev/null 2>&1 || true
adb shell appops set com.glassdock.launcher SYSTEM_ALERT_WINDOW allow
adb shell dumpsys deviceidle whitelist +com.glassdock.launcher >/dev/null 2>&1 || true
adb shell am set-standby-bucket com.glassdock.launcher active >/dev/null 2>&1 || true
adb shell settings put secure accessibility_enabled 1
adb shell settings put secure enabled_accessibility_services com.glassdock.launcher/com.glassdock.launcher.HomeRedirectService

# 8. Disable ADB debugging and reboot
echo "==> Disabling ADB debugging and rebooting Fire TV..."
adb shell "settings put global adb_enabled 0 && reboot" >/dev/null 2>&1 || true

echo "==> Done! Your Fire TV is rebooting into Glass Dock."

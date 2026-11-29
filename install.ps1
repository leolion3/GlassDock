$ErrorActionPreference = "Stop"

$ApkUrl = "https://github.com/leolion3/GlassDock/releases/latest/download/app-release.apk"
$TmpApk = Join-Path $env:TEMP ("glassdock-" + [guid]::NewGuid().ToString() + ".apk")

try {
    # 1. Verify ADB connection
    if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
        Write-Error "adb is not installed or not in PATH."
    }

    $state = & adb get-state 2>$null
    if ($LASTEXITCODE -ne 0 -or $state -ne "device") {
        Write-Error "No active ADB device found. Run 'adb connect <FIRE_TV_IP>:5555' first."
    }

    $serial = & adb get-serialno
    Write-Host "==> Connected to $serial"

    # 2. Download latest Glass Dock APK
    Write-Host "==> Downloading latest Glass Dock release..."
    Invoke-WebRequest -Uri $ApkUrl -OutFile $TmpApk -UseBasicParsing

    # 3. Speed up UI animations
    Write-Host "==> Speeding up UI animations (0.5x)..."
    & adb shell settings put global window_animation_scale 0.5 2>$null
    & adb shell settings put global transition_animation_scale 0.5 2>$null
    & adb shell settings put global animator_duration_scale 0.5 2>$null

    # 4. Restrict background activity
    Write-Host "==> Restricting background activity..."
    $BgPackages = @(
        "com.netflix.ninja",
        "com.disney.disneyplus",
        "com.amazon.firetv.youtube",
        "com.amazon.firebat",
        "com.amazon.venezia",
        "com.amazon.ceviche",
        "com.amazon.prism.android.service",
        "com.amazon.whisperlink.core.android",
        "com.amazon.vizzini",
        "com.amazon.neo.minerva",
        "com.amazon.device.telemetry.emitter"
    )

    foreach ($pkg in $BgPackages) {
        & adb shell cmd appops set $pkg RUN_IN_BACKGROUND ignore 2>$null | Out-Null
    }

    # 5. Disable OTA updates, telemetry, Alexa & bloatware
    Write-Host "==> Disabling OTA updates, telemetry, and bloatware (ignoring missing/protected packages)..."
    $DisablePackages = @(
        # OTA updates
        "com.amazon.device.software.ota",
        "com.amazon.device.software.ota.override",
        "com.amazon.settings.systemupdates",
        # Telemetry, ads, ACR & diagnostics
        "com.amazon.tv.acr",
        "com.amazon.ftvads.deeplinking",
        "com.amazon.hybridadidservice",
        "com.amazon.advertisingidsettings",
        "com.amazon.media.recommendations",
        "com.amazon.dp.logger",
        "com.amazon.perfcollection",
        "com.amazon.perfc",
        "com.amazon.wirelessmetrics.service",
        "com.amazon.device.crashmanager",
        "com.amazon.device.logmanager",
        "com.amazon.device.metrics",
        "com.amazon.tcomm",
        "com.amazon.client.metrics",
        # Alexa voice & background services
        "com.amazon.vizzini",
        "com.amazon.alexamediaplayer.runtime.ftv",
        "com.amazon.tv.alexanotifications",
        "com.amazon.tv.alexaalerts",
        "com.amazon.alexadirectivebrokerservice",
        "com.amazon.alexa.datastore.app",
        # Built-in Amazon & pre-installed bloatware
        "com.amazon.imdb.tv.android.app",
        "com.amazon.bueller.music",
        "com.amazon.bueller.photos",
        "com.amazon.ags.app",
        "com.amazon.amazonshop",
        "com.amazon.hedwig",
        "com.amazon.luna",
        "com.amazon.gamehub",
        "com.amazon.minitv.android.app",
        "com.amazon.shoptv.client",
        "com.amazon.shoptv.firetv.client",
        "com.amazon.cloud9",
        "com.amazon.tv.livetv",
        "com.amazon.smarthomemapviewapp",
        "com.amazon.spotify.mediabrowserservice",
        "com.amazon.sneakpeek",
        "com.amazon.tv.ftvambient",
        "com.amazon.tmm.tutorial",
        "com.amazon.storm.lightning.tutorial",
        "com.amazon.tv.releasenotes",
        "de.swr.ard.avp.mobile.android.amazon"
    )

    foreach ($pkg in $DisablePackages) {
        & adb shell pm disable-user --user 0 $pkg 2>$null | Out-Null
    }

    # 6. Trim caches
    Write-Host "==> Trimming app caches..."
    & adb shell pm trim-caches 1G 2>$null | Out-Null

    # 7. Install Glass Dock & grant permissions
    Write-Host "==> Installing Glass Dock..."
    & adb install -r $TmpApk
    if ($LASTEXITCODE -ne 0) {
        Write-Error "Failed to install Glass Dock APK."
    }

    Write-Host "==> Configuring Glass Dock as default launcher..."
    & adb shell cmd package set-home-activity com.glassdock.launcher/.HomeActivity 2>$null | Out-Null
    & adb shell appops set com.glassdock.launcher SYSTEM_ALERT_WINDOW allow
    & adb shell dumpsys deviceidle whitelist +com.glassdock.launcher 2>$null | Out-Null
    & adb shell am set-standby-bucket com.glassdock.launcher active 2>$null | Out-Null
    & adb shell settings put secure accessibility_enabled 1
    & adb shell settings put secure enabled_accessibility_services com.glassdock.launcher/com.glassdock.launcher.HomeRedirectService

    # 8. Disable ADB debugging and reboot
    Write-Host "==> Disabling ADB debugging and rebooting Fire TV..."
    & adb shell "settings put global adb_enabled 0 && reboot" 2>$null | Out-Null

    Write-Host "==> Done! Your Fire TV is rebooting into Glass Dock."
}
finally {
    if (Test-Path $TmpApk) {
        Remove-Item $TmpApk -Force
    }
}

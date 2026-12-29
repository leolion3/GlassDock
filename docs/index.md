# Glass Dock for Fire TV

!!! info "Version 1.4.0 adds automatic Fire OS 6 & 7 support (boot auto-launch, instant Hold-Home shortcut, branded transition splash, All Fire TV Settings fallback, and a zero-polling logcat listener when Amazon blocks third-party accessibility services) plus a 3-state Settings Button toggle for apps like Plex—while keeping Fire OS 8 / Android TV uninterrupted. Auto-updates are enabled since v1.2."

A lightweight, ad-free, dark-glass custom launcher for Amazon Fire TV Sticks—complete with a
built-in Settings Hub, automatic app categorization, and a rotating 1080p landscape screensaver powered by Bing.

!!! info "Transparency Note: AI was used to assist with writing both the launcher code and this documentation. However, every command, build, and deployment step in this guide has been personally executed, tested, and verified on real hardware by me - a real human ;]"

## Demo

<div class="demo-grid" markdown>

<div class="demo-card" markdown>
![Glass Dock Home Screen](static/img/launcher.png)
Home Screen & Floating Glass Dock
</div>

<div class="demo-card" markdown>
![All Apps Library](static/img/allapps.png)
All Apps Library with Custom Vector Icons
</div>

<div class="demo-card" markdown>
![Settings Hub](static/img/settings.png)
Direct Fire TV Settings Hub
</div>

<div class="demo-card" markdown>
![Ambient Screensaver](static/img/screensaver.png)
Rotating 1080p Landscape Screensaver
</div>

</div>

---

## Quick Install (Automated Script)

Already enabled **ADB Debugging** (Step 1) and connected via `adb connect <FIRE_TV_IP>:5555` (Step 2)? Run the one-line installer below to automatically debloat, download and install the latest Glass Dock release, configure the Home button redirect, disable ADB debugging, and reboot your Fire TV:

=== "macOS / Linux (Bash / Zsh)"

```bash
curl -fsSL https://raw.githubusercontent.com/leolion3/GlassDock/main/install.sh | bash
```

=== "Windows (PowerShell)"

```powershell
irm "https://raw.githubusercontent.com/leolion3/GlassDock/main/install.ps1" | iex
```

**Already installed and only want to update Glass Dock (without re-running debloat or rebooting)?**

=== "macOS / Linux (Bash / Zsh)"

```bash
curl -fsSL https://raw.githubusercontent.com/leolion3/GlassDock/main/install.sh | bash -s -- --update
```

=== "Windows (PowerShell)"

```powershell
& ([scriptblock]::Create((irm "https://raw.githubusercontent.com/leolion3/GlassDock/main/install.ps1"))) -Update
```

!!! info "Prefer to do it manually? Skip the script and follow Steps 1–6 below to review and run every command yourself."

---

## Step 1: Enable Developer Mode on Fire TV

Before your computer can talk to your Fire TV Stick, you need to unlock the hidden Developer Options
menu:

1. On your Fire TV, go to **Settings** (gear icon) → **My Fire TV** → **About**.
2. Highlight **Fire TV Stick** (the very first item) and press the **Select (center)** button on
   your remote **7 times** quickly.
3. A toast message will say *"No need, you are already a developer."*
4. Press **Back** once. You will now see **Developer Options** in the menu.
5. Open **Developer Options** and turn **ADB Debugging** to **ON**.
6. Go back to **About** → **Network** and write down your Fire TV's **IP Address** (e.g.,
   `192.168.1.50`).

---

## Step 2: Install ADB & Connect from Your Computer

You only need a computer on the same Wi-Fi network as your Fire TV Stick.

=== "macOS"

```bash
brew install android-platform-tools
```

=== "Windows (PowerShell)"

```powershell
winget install Google.PlatformTools
```

=== "Linux (Ubuntu/Debian)"

```bash
sudo apt update && sudo apt install adb
```

Connect to your Fire TV Stick (replace `192.168.1.50` with your Stick's IP - You can get this in the "Network" section of your settings):

```bash
adb connect 192.168.1.50:5555
```

!!! info "Allow USB Debugging Prompt"
Look at your TV screen—a popup will ask to **Allow USB debugging**. Check **"Always allow from this
computer"** and click **OK**. Run `adb devices` to confirm your Stick is listed as `device`.

---

## Step 3: Block Amazon Auto-Updates & Telemetry

Amazon frequently pushes firmware updates that patch custom launchers. Add the following domains to
your **Pi-hole**, **AdGuard Home**, **UniFi**, or router's DNS blocklist to freeze your firmware and
block telemetry/ads:

```txt
softwareupdates.amazon.com
updates.amazon.com
prod.ota-cloudfront.net
d1s31zyz7dcc2d.cloudfront.net
amzdigital-a.akamaihd.net
amzdigitaldownloads.edgesuite.net
device-metrics-us.amazon.com
device-metrics-us-2.amazon.com
device-metrics-eu.amazon.com
device-messaging-na.amazon.com
device-messaging-eu.amazon.com
fls-na.amazon.com
fls-eu.amazon.com
unagi-na.amazon.com
unagi-eu.amazon.com
arcus-uswest.amazon.com
mads.amazon.com
mads-eu.amazon.com
aax-us-east.amazon-adsystem.com
aax-eu.amazon-adsystem.com
c.amazon-adsystem.com
s.amazon-adsystem.com
adtago.s3.amazonaws.com
aan.amazon.com
avs-alexa-na.amazon.com
avs-alexa-eu.amazon.com
alexa.amazon.com
alexa.amazon.de
api.amazonalexa.com
bob-dispatch-prod-na.amazon.com
bob-dispatch-prod-eu.amazon.com
```

---

## Step 4: Debloat, Optimize & Speed Up Fire TV (Optional)

You can safely speed up UI animations, restrict background RAM usage, and disable unused Amazon
bloatware, telemetry, and OTA update services.

!!! warning "Important Note for ARD / ZDF Mediathek Users: Do **not** blindly disable Amazon's system WebView or media/account services. Disabling those underlying services will cause **ARD Mediathek** and **ZDF Mediathek** to fail to load or crash on startup. Stick strictly to the safe list below (and skip the ARD Mediathek line if you use it)."

### 1. Speed Up UI Animations

Cuts window, transition, and animator durations in half (`0.5x`) so navigation feels noticeably snappier:

```bash
adb shell settings put global window_animation_scale 0.5
adb shell settings put global transition_animation_scale 0.5
adb shell settings put global animator_duration_scale 0.5
```

### 2. Restrict Background Activity (Free Up RAM)

Stops streaming apps, Amazon storefront/helper services, and telemetry emitters from running in the
background when you aren't actively using them:

```bash
# Streaming apps (stops background preloading/RAM hogging)
adb shell cmd appops set com.netflix.ninja RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.disney.disneyplus RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.amazon.firetv.youtube RUN_IN_BACKGROUND ignore

# Amazon storefront, Whisperlink, and background helper services
adb shell cmd appops set com.amazon.firebat RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.amazon.venezia RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.amazon.ceviche RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.amazon.prism.android.service RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.amazon.whisperlink.core.android RUN_IN_BACKGROUND ignore

# Alexa & telemetry background emitters
adb shell cmd appops set com.amazon.vizzini RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.amazon.neo.minerva RUN_IN_BACKGROUND ignore
adb shell cmd appops set com.amazon.device.telemetry.emitter RUN_IN_BACKGROUND ignore
```

### 3. Disable OTA System Updates

Prevents Fire OS from downloading or applying firmware updates on-device (best paired with the DNS
blocklist in Step 3):

```bash
adb shell pm disable-user --user 0 com.amazon.device.software.ota
adb shell pm disable-user --user 0 com.amazon.device.software.ota.override
adb shell pm disable-user --user 0 com.amazon.settings.systemupdates
```

### 4. Disable Telemetry, Ads, ACR & Diagnostics

Disables Automatic Content Recognition (ACR), ad tracking, recommendation engines, and diagnostic
loggers:

```bash
adb shell pm disable-user --user 0 com.amazon.tv.acr
adb shell pm disable-user --user 0 com.amazon.ftvads.deeplinking
adb shell pm disable-user --user 0 com.amazon.hybridadidservice
adb shell pm disable-user --user 0 com.amazon.advertisingidsettings
adb shell pm disable-user --user 0 com.amazon.media.recommendations
adb shell pm disable-user --user 0 com.amazon.dp.logger
adb shell pm disable-user --user 0 com.amazon.perfcollection
adb shell pm disable-user --user 0 com.amazon.perfc
adb shell pm disable-user --user 0 com.amazon.wirelessmetrics.service
adb shell pm disable-user --user 0 com.amazon.device.crashmanager
adb shell pm disable-user --user 0 com.amazon.device.logmanager
adb shell pm disable-user --user 0 com.amazon.device.metrics
adb shell pm disable-user --user 0 com.amazon.tcomm
adb shell pm disable-user --user 0 com.amazon.client.metrics
```

### 5. Disable Alexa Voice & Background Services

Skip this block if you actively use the Alexa voice button on your remote:

```bash
adb shell pm disable-user --user 0 com.amazon.vizzini
adb shell pm disable-user --user 0 com.amazon.alexamediaplayer.runtime.ftv
adb shell pm disable-user --user 0 com.amazon.tv.alexanotifications
adb shell pm disable-user --user 0 com.amazon.tv.alexaalerts
adb shell pm disable-user --user 0 com.amazon.alexadirectivebrokerservice
adb shell pm disable-user --user 0 com.amazon.alexa.datastore.app
```

### 6. Disable Built-in Amazon & Pre-installed Bloatware

Disables Amazon Music, Photos, Freevee, News, Luna, Silk Browser, Live TV, Shopping, Game Hub,
Ambient Experience, tutorials, and pre-installed regional apps:

```bash
# Core Amazon media, shopping, news & gaming apps
adb shell pm disable-user --user 0 com.amazon.imdb.tv.android.app
adb shell pm disable-user --user 0 com.amazon.bueller.music
adb shell pm disable-user --user 0 com.amazon.bueller.photos
adb shell pm disable-user --user 0 com.amazon.ags.app
adb shell pm disable-user --user 0 com.amazon.amazonshop
adb shell pm disable-user --user 0 com.amazon.hedwig
adb shell pm disable-user --user 0 com.amazon.luna
adb shell pm disable-user --user 0 com.amazon.gamehub
adb shell pm disable-user --user 0 com.amazon.minitv.android.app
adb shell pm disable-user --user 0 com.amazon.shoptv.client
adb shell pm disable-user --user 0 com.amazon.shoptv.firetv.client

# Silk Browser, Live TV, Ambient Experience, Smart Home & tutorials
adb shell pm disable-user --user 0 com.amazon.cloud9
adb shell pm disable-user --user 0 com.amazon.tv.livetv
adb shell pm disable-user --user 0 com.amazon.smarthomemapviewapp
adb shell pm disable-user --user 0 com.amazon.spotify.mediabrowserservice
adb shell pm disable-user --user 0 com.amazon.sneakpeek
adb shell pm disable-user --user 0 com.amazon.tv.ftvambient
adb shell pm disable-user --user 0 com.amazon.tmm.tutorial
adb shell pm disable-user --user 0 com.amazon.storm.lightning.tutorial
adb shell pm disable-user --user 0 com.amazon.tv.releasenotes

# Optional: Pre-installed ARD Mediathek (skip this line if you use ARD Mediathek)
adb shell pm disable-user --user 0 de.swr.ard.avp.mobile.android.amazon
```

### 7. Trim App Caches

Reclaims up to 1 GB of cached app data across the device to free up storage:

```bash
adb shell pm trim-caches 1G
```

!!! info "Missing Packages: If any command prints `Unknown package`, that app simply isn't installed on your specific Fire TV model—you can safely ignore it and move on."

!!! warning "Protected System Packages: Newer Fire TV hardware and Fire OS builds lock down certain core Amazon services (including the stock launcher and OTA updater) at the system level."

If a command returns a `SecurityException` or refuses to disable a protected package, that's expected on unrooted devices. You can safely skip those — Glass Dock overrides the Home button via its Accessibility Service on Fire OS 8 / Android TV, or automatically via its zero-polling logcat fallback on Fire OS 6 & 7, without needing to disable the stock launcher.

---

## Step 5: Install Glass Dock & Set as Default Launcher

1. Download the latest `app-release.apk` from
   the [GitHub Releases](https://github.com/leolion3/GlassDock/releases) page.
2. Install the APK onto your Fire TV Stick:
   ```bash
   adb install -r app-release.apk
   ```
3. Grant Glass Dock permission to stay awake, draw over other apps, install in-app updates, read Fire OS key/activity logs (`READ_LOGS`), and redirect the **Home** button:
   ```bash
   adb shell cmd package set-home-activity com.glassdock.launcher/.HomeActivity
   adb shell appops set com.glassdock.launcher SYSTEM_ALERT_WINDOW allow
   # Fire OS 7+ / Android 8+:
   adb shell appops set com.glassdock.launcher REQUEST_INSTALL_PACKAGES allow
   # Fire OS 6 (Android 7.1, API 25):
   adb shell settings put secure install_non_market_apps 1
   adb shell pm grant com.glassdock.launcher android.permission.READ_LOGS
   adb shell dumpsys deviceidle whitelist +com.glassdock.launcher
   adb shell am set-standby-bucket com.glassdock.launcher active
   adb shell settings put secure accessibility_enabled 1
   adb shell settings put secure enabled_accessibility_services com.glassdock.launcher/com.glassdock.launcher.HomeRedirectService
   adb shell am start -n com.glassdock.launcher/.HomeActivity
   ```
4. Press the **Home** button on your Fire TV remote—Glass Dock will now take over.

!!! info "Fire OS 6 & 7 Automatic Fallback (3-Tier Home Handling)"
    On Fire OS 6 (e.g. Fire TV Stick 4K 1st Gen) and patched Fire OS 7 builds, Amazon blocks third-party Accessibility Services at the framework level (`AmazonA11yAuthorizerCallback`) and resets `accessibility_enabled` to `0` on reboot. When Glass Dock detects that `HomeRedirectService` is blocked, it automatically activates its zero-polling `LogcatRedirectService` (powered by `READ_LOGS`) and early boot receiver (`LOCKED_BOOT_COMPLETED`)—while remaining completely inactive on Fire OS 8 / Android TV where Accessibility Services bind normally:

    1. **Tier 1 — Hold Home (~0.8 s) or Instant Home Key (~70–100 ms, zero 5 s delay):** **Holding the Home button** on Fire OS 6/7 bypasses Android's 5-second `stopAppSwitches()` lock automatically and jumps straight to Glass Dock Home in ~70 ms with zero configuration (while **Settings `⚙`** and **Menu `☰`** still open Settings Hub). Optionally, open **Settings Hub → Instant Home Key** *(shown only on Fire OS 6/7 fallback mode)* to bind any spare button for single-tap instant Home.
    2. **Tier 2 — Instant Branded Splash Overlay (< 20 ms):** Short-tapping the physical **Home** button immediately displays a pre-warmed full-screen Glass Dock splash overlay (using `SYSTEM_ALERT_WINDOW`) so Amazon's stock UI never flashes during Android's 5-second post-Home cooldown.
    3. **Tier 3 — Automatic Post-Cooldown Redirect:** As soon as Android's 5-second `stopAppSwitches()` window clears (or immediately if overlays aren't granted), Glass Dock brings `HomeActivity` to the foreground and dismisses the cover seamlessly.

    *Note:* **Boot**, **Hold Home**, **Settings**, and **Menu** always launch immediately on Fire OS 6/7. Running `am start -n com.glassdock.launcher/.HomeActivity` once after installation (handled automatically by `install.sh` / `install.ps1`) ensures Android removes the app from its initial stopped state and delivers boot broadcasts on restart. On Fire OS 6 where Amazon locks Display & Sounds, Preferences, Accessibility, and Account behind its launcher-only permission, **Settings Hub** automatically shows an **All Fire TV Settings** tile that temporarily pauses redirection so you can access them cleanly (pressing **Home** returns straight to Glass Dock).

### In-App Auto-Updates

Glass Dock automatically checks GitHub Releases every 12 hours (using ETag caching), downloads and verifies the latest APK's SHA-256 checksum in the background, and displays a subtle **Install** badge on the Home screen and inside **Settings Hub → Glass Dock Updates**.

* If you ran the automated install script (or granted `REQUEST_INSTALL_PACKAGES` above), pressing **Install** opens the 1-click system update prompt immediately—no PC or ADB required.
* Upgrading from `v1.0.0` or `v1.1.0`? Those early builds used ephemeral debug signing keys, so run the install script one final time (it will automatically perform a clean reinstall onto the persistent release signature). Every release afterward updates seamlessly in-place.

### Home Assistant Remote Webhooks

Glass Dock's Accessibility Service can also intercept remote buttons and send non-blocking local HTTP `POST` webhooks to Home Assistant (e.g. to control an AV receiver or speaker volume):

1. Open **Settings Hub** (press the **Menu `☰`** button on your remote from anywhere) and select **Remote Webhooks**.
2. For each slot (**Volume Up**, **Volume Down**, **Mute**):
   * Click **Bind Key** and press the remote button you want to remap (press **Back** to cancel).
   * Toggle between **Single Press** and **Long Press** (~450 ms hold, which preserves normal single-press navigation).
   * Enter your Home Assistant webhook URL (e.g. `http://YOUR_HOMEASSISTANT_IP/api/webhook/firetv_vol_up`) and press **Done / Next**.
   * Click **Test** to send an immediate test `POST` request.

!!! note "Remapping Fire TV Volume +/- Keys"
    On Fire OS 8 over HDMI, Amazon intercepts physical **Volume +/-** before Android's Accessibility Service receives them, while **Mute** passes through natively. Granting `android.permission.READ_LOGS` (done automatically by `install.sh` / `install.ps1` or via `adb shell pm grant com.glassdock.launcher android.permission.READ_LOGS`) enables Glass Dock's zero-polling Fire OS volume monitor so physical **Volume +**, **Volume -**, and **Mute** can all be bound directly—even while streaming video. (If your remote's volume keys are programmed in IR-only mode for a TV/soundbar, disable Equipment Control for volume in Fire TV Settings or bind Rewind/FF, Channel +/-, or D-pad Long Press instead.)

!!! tip "Remote Shortcuts & Settings Button Mode"
    * **Hold Home (~0.8 s) *(Fire OS 6 & 7)*:** Jumps straight to Glass Dock Home in **~70 ms** with zero 5-second delay, zero Amazon launcher flash, and no extra buttons to bind (short-tapping Home still works via the branded splash transition).
    * **Settings (`⚙`) / Menu (`☰`) button:** Opens the Glass Dock **Settings Hub** from anywhere by default (inside **All Apps**, pressing **Menu `☰`** pins/unpins apps instead of opening Settings). If apps like **Plex**, **Kodi**, or **SmartTube** use the Menu button for in-app options, open **Settings Hub → Settings Button** to cycle between:
        1. **Global: Settings & Menu** *(default)*
        2. **Settings key only (pass Menu)** *(keeps `⚙` global, passes `☰` straight through to apps)*
        3. **Glass Dock only (pass to apps)** *(passes both keys to other apps while still working on the Glass Dock Home screen)*
    * **Play/Pause button** (on Home screen): Launches the **Ambient Landscape Screensaver** immediately (configurable idle timeout under **Settings Hub → Screensaver**, defaulting to 3 minutes).

---

## Step 6: Final Cleanup & Troubleshooting

### Turn Off ADB Debugging

Once everything works, go to **Settings Hub → My Fire TV → Developer Options** and switch **ADB
Debugging** back to **OFF** for security. All of your settings and the launcher override will
persist.

### Home Button Isn't Redirecting?

**On Fire OS 8 / Android TV / Google TV**, verify that the Accessibility Service is bound:

```bash
adb shell "dumpsys accessibility | grep -i glassdock"
```

You should see `com.glassdock.launcher/com.glassdock.launcher.HomeRedirectService` under **Bound
services**. If it isn't bound, reset it with:

```bash
adb shell settings put secure enabled_accessibility_services ""
adb shell settings put secure enabled_accessibility_services com.glassdock.launcher/com.glassdock.launcher.HomeRedirectService
adb shell settings put secure accessibility_enabled 1
```

**On Fire OS 6 & patched Fire OS 7**, Amazon blocks third-party Accessibility Services (`dumpsys accessibility` shows `services:{}`), so Glass Dock uses `LogcatRedirectService` instead. Verify it is running and has `READ_LOGS`:

```bash
adb shell pm grant com.glassdock.launcher android.permission.READ_LOGS
adb shell am start -n com.glassdock.launcher/.HomeActivity
adb shell "dumpsys activity services com.glassdock.launcher | grep LogcatRedirectService"
```

### How to Revert to the Stock Amazon Launcher

If you ever want to go back to the default Fire TV interface:

```bash
adb shell settings put secure enabled_accessibility_services ""
adb uninstall com.glassdock.launcher
```

---

Looking for more tools and experiments? Check out my other [projects](https://leonardhaddad.com).

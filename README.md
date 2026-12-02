# Glass Dock

A lightweight, ad-free, dark-glass custom launcher for Amazon Fire TV and Android TV—built with a direct TV Settings Hub, automatic app categorization, local IP-detected weather, a cached 1080p landscape screensaver, and built-in GitHub Releases auto-updates.

![Glass Dock Home Screen](docs/static/img/launcher.png)

## Documentation & Install Guide

Full screenshots, DNS blocklists, bloatware cleanup, and step-by-step ADB installation instructions live on the docs site:

👉 **[glassdock.dev](https://glassdock.dev)** *(or view the raw guide in [`docs/index.md`](docs/index.md))*

## Quick Links

- **Download APK:** [Latest GitHub Release](https://github.com/leolion3/GlassDock/releases/latest)
- **Install Guide:** [glassdock.dev](https://glassdock.dev)
- **More Projects:** [leonardhaddad.com](https://leonardhaddad.com)

## Build Locally

```bash
./gradlew testDebugUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

## Release Signing (Required for In-App Auto-Updates)

Tagged releases (`v*`) in `.github/workflows/ci.yml` sign `app-release.apk` with a persistent release keystore so Android allows seamless in-place upgrades. Generate a keystore once and add these four repository secrets in GitHub (**Settings → Secrets and variables → Actions**):

```bash
keytool -genkeypair -v -keystore glassdock-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias glassdock
base64 -i glassdock-release.jks | pbcopy
```

- `KEYSTORE_BASE64` — Base64-encoded contents of `glassdock-release.jks`
- `KEYSTORE_PASSWORD` — Keystore password
- `KEY_ALIAS` — Key alias (e.g. `glassdock`)
- `KEY_PASSWORD` — Key password

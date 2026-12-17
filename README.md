# BitChord Hi-Fi Bridge (Android)

An on-device Android loopback server (`127.0.0.1:8765`) built specifically for **BitChord**, linking your **Qobuz** subscription and **Monochrome / Hi-Fi API** endpoints with ISRC-first matching and highest-quality stream ranking.

## Features
- **Exact BitChord Addon Protocol:** Serves `/<mode>/manifest.json`, `/<source>/<mode>/manifest.json`, `/search`, `/stream/{id}`, `/resolve-isrc`, `/resolve`, `/album/{id}`, `/artist/{id}`, `/playlist/{id}`, `/health`, and `/icon.png`.
- **Qobuz Subscription Linking:** Sign in with email/password or paste `app_id`, `app_secret`, and `user_auth_token` directly (encrypted via Android Keystore AES-256-GCM). Streams up to 24-bit/192 kHz FLAC with real FLAC STREAMINFO header probing.
- **Monochrome (`monochrome.st`) & Custom Hi-Fi API Failover:** Prioritized list of base URLs with automatic failover on errors or rate limits.
- **Best-Match & Highest-Quality Engine:** ISRC-first matching, normalized title/artist scoring with ±5s duration filtering, quality-first ranking (`24/192` -> `24/96` -> `16/44.1 FLAC` -> `320kbps`), and automatic cross-source fallback.

## Build the APK via GitHub Actions (No Local Android Studio Needed)
1. Unzip this folder and push it to a new GitHub repository.
2. Open the **Actions** tab -> **Build Debug APK**.
3. Once the workflow finishes, download **BitChordHiFiBridge-debug-apk** (`app-debug.apk`) and install it on your Android device.

## Build Locally in Android Studio
1. Open the unzipped folder in Android Studio (JDK 17, AGP 8.7+).
2. Run `./gradlew assembleDebug` (or click **Run**).

## Add to BitChord
1. Open **Hi-Fi Bridge** on your Android device, link Qobuz / Monochrome in the **Sources** tab, and tap **Start Server** on the **Server** tab.
2. Tap **Copy Manifest URL** (e.g. `http://127.0.0.1:8765/quality/manifest.json`).
3. In BitChord, go to **Settings -> Sources -> Add an addon** and paste the URL.

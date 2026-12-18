# BitChord Hi-Fi Bridge

An on-device Android loopback addon server (`http://127.0.0.1:8765`) built for **BitChord**. It connects your **Qobuz** subscription and **Monochrome / Hi-Fi API** endpoints with ISRC-first matching, automatic failover, and highest-quality FLAC stream selection.

## Features

- **Direct Qobuz Login (No Manual Keys Needed):**
  - **In-App Browser Sign-In:** Sign in via Qobuz's web login (`play.qobuz.com`), handling captchas and 2FA automatically. The app captures your session token and extracts + verifies the matching `app_id` and `app_secret` from Qobuz's live web bundle.
  - **Email & Password Sign-In:** Auto-fetches `app_id` and `app_secret` in the background.
  - **Manual Override:** Advanced section available to paste a custom `App ID`, `App Secret`, or `User Auth Token`.
  - **Encrypted Storage:** Secrets are encrypted at rest with Android Keystore (`AES-256-GCM`).
- **True Hi-Res FLAC Probing:** Streams Qobuz up to **24-bit / 192 kHz FLAC** (format waterfall `27 -> 7 -> 6 -> 5`) and probes the FLAC `STREAMINFO` header (`Range: bytes=0-65535`) to report accurate sample rate and bit depth.
- **Monochrome & Hi-Fi API Failover:** Add one or more base URLs (one per line); endpoints are queried in priority order with automatic failover.
- **ISRC-First, Version-Aware Matching:** Exact normalized ISRC matches take priority; fallback matching scores normalized title, primary artist, version qualifiers, and duration. Hi-Res, Lossless, and High quality ranks break ties only after match accuracy, and duration outliers over 30 seconds are skipped when a closer match exists.
- **BitChord Addon Protocol:** Runs in an Android `ForegroundService` (`specialUse`) with live request logs and a built-in self-test.

## Addon Endpoints

Base URL: `http://127.0.0.1:8765`  
Modes: `quality` (default), `speed`, `auto`

| Endpoint | Purpose |
| --- | --- |
| `/{mode}/manifest.json` | Unified Qobuz + Monochrome BitChord manifest |
| `/{source}/{mode}/manifest.json` | Single-source manifest (`qobuz` or `monochrome`) |
| `/{mode}/search?q=...` | Multi-source search merged and ranked by match accuracy, then audio quality |
| `/{mode}/stream/{source}:{id}` | Resolves playable stream URL with cross-source fallback |
| `/{mode}/resolve-isrc?isrc=...` | Resolves an ISRC to the highest-quality track ID |
| `/{mode}/resolve?title=...&artist=...` | Resolves track metadata (with optional `isrc` and `durationMs`) |
| `/{mode}/album/{source}:{id}` | Album metadata and tracklist |
| `/{mode}/artist/{source}:{id}` | Artist metadata and discography |
| `/{mode}/playlist/{source}:{id}` | Playlist metadata and tracklist |
| `/health` | Local server and source configuration status |

## Build the APK

### Option 1: GitHub Actions (No Local Setup)
1. Push this repository to GitHub (including `.github/workflows/build-apk.yml`).
2. Open the **Actions** tab -> **Build Debug APK**.
3. Download the **`BitChordHiFiBridge-debug-apk`** artifact and install `app-debug.apk` on your Android device.

### Option 2: Android Studio
1. Open the project in Android Studio with **JDK 17** and **Android SDK 35**.
2. Run `./gradlew assembleDebug` (or click **Run**).

## Setup with BitChord

1. Open **Hi-Fi Bridge** on your Android device and go to the **Sources** tab.
2. Tap **Sign in with Qobuz (Browser)** to link your Qobuz account, and/or add your Monochrome / Hi-Fi API endpoints and tap **Save Endpoints**.
3. Go to the **Server** tab and tap **Start Server**.
4. Tap **Self-Test** to confirm `Manifest`, `Search`, and `Stream` all pass.
5. Tap **Copy Manifest URL** (e.g., `http://127.0.0.1:8765/quality/manifest.json`).
6. Open **BitChord -> Settings -> Sources -> Add an addon** and paste the URL.

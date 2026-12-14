# StreamLite Browser

Lightweight Android WebView browser built with **Kotlin**, **Jetpack Compose (Material 3)**, **Material Icons Extended**, and **AndroidX Media3 (ExoPlayer)** — featuring an automatic 3-button video overlay (**Download**, **Fullscreen**, **Copy**) and a **uBlock-style multi-layer AdBlocker**.

## Features
- **Lightweight Core**: Uses Android System WebView (no bundled Chromium binary) + R8 shrinking for a compact APK.
- **Automatic 3-Button Video Overlay**: Playing any web video pops up floating **Download**, **Fullscreen**, and **Copy** controls:
  - **Download**: Saves direct `.mp4`/`.webm` files and merges `.m3u8` (HLS) streams (including AES-128 support) into `Downloads/StreamLite/` with captured `Referer`/`Cookie`/`User-Agent` headers.
  - **Fullscreen**: Opens the sniffed stream inside the built-in **Media3 ExoPlayer** fullscreen player with playback speed (`0.75x`–`2x`) and aspect ratio (`Fit`/`Fill`/`Zoom`) controls.
  - **Copy**: Copies the original `.m3u8` / `.mpd` / `.mp4` stream URL to clipboard.
- **uBlock-Style AdBlocker**:
  - Network host + parent-domain filtering (offline bundled blocklist + 1-tap online sync from Peter Lowe & StevenBlack lists for 100k+ rules).
  - VAST/IMA video-ad & third-party ad script blocking.
  - Cosmetic CSS hiding, `window.open` popunder blocking, and transparent video click-hijack removal.

## Build APK via GitHub Actions
1. Push this directory to a GitHub repository (`main` or `master` branch).
2. Open the **Actions** tab in your GitHub repository.
3. Wait for **Build StreamLite APK** to finish (~2–3 minutes).
4. Download **StreamLite-release-apk** (compact, installable APK) from the workflow **Artifacts**.

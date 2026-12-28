# Reed — Minimalist RSS Reader

A calm, modern, yet minimalist Android RSS reader built with a zero-dependency native Android SDK shell and a refined editorial reading UI.

## Features

- **Editorial Minimalist Design**: Warm neutrals, serif reading typography, single terracotta accent, hairline dividers, and automatic edge-to-edge Android status/navigation bar matching.
- **Themes & Comfort**: *Paper Light*, *Warm Sepia*, *Obsidian Dark*, and *System* theme sync; switchable *Serif / Sans / Mono* fonts, text size (`14–24px`), line spacing, and *Editorial / Minimal / Compact* article densities.
- **Multi-Format Feed Engine**: Native CORS-free fetching supporting **RSS 2.0**, **RSS 1.0 (RDF)**, **Atom 1.0**, and **JSON Feed 1.0/1.1**, with redirect handling, gzip decompression, charset detection, HTML sanitization, and website feed auto-discovery.
- **Distraction-Free Reader Mode**: Scroll progress indicator, reading time estimates, full-article extraction (**Reader mode**), and per-feed **Always fetch full text** auto-reader toggle.
- **Deep Reading & Focus Controls**: Automatic **Resume Reading Position** with card progress indicators and one-tap restart banner, **Reading Ruler** (focus band dimming lines outside your reading window; tap to reposition), and subtle **Bionic Focus** anchor bolding inside the `Aa` sheet.
- **Smart Lenses**: Lightweight Inbox filter pills for *All*, *Unread*, *Unfinished*, *Today*, *Quick (<3 min)*, *Long (6+ min)*, and *Saved*.
- **Tablet, Foldable & Landscape Split-Pane**: Automatic two-column layout (`>= 820px`) with keyboard shortcuts (`j`/`k`, `m`, `s`, `f`, `l`, `u`, `b`, `t`, `/`, `r`, `Esc`, `?`).
- **Listen / Read Aloud (Offline TTS)**: Built-in Android `TextToSpeech` mini-player with Play/Pause, paragraph skip, speed cycle (`0.85×–2×`), progress bar, and live active-paragraph highlighting.
- **Volume-Key Scrolling**: Smoothly page up/down in Reader mode with hardware volume buttons (automatically defers to speech volume while Listen mode is speaking).
- **Highlights & Margin Notes**: Select any passage in Reader mode to save warm inline highlights across 4 colors with optional notes, browse them in **Saved → Highlights**, and export as **Markdown (`.md`)**.
- **Image Lightbox & Offline Image Cache**: Tap any article image for full-screen pinch-to-zoom (`1×–4×`), pan, double-tap zoom, and swipe-down dismiss, backed by a disk-based 60 MB LRU offline image cache.
- **Custom Folders & Feed Editing**: Create, rename, delete, and reorder folders and feeds; customize display titles and pick from a 12-swatch accent palette.
- **Read-It-Later & Home Screen Widget**: Share any URL into Reed to either **Save to Reading List** (clipped for offline reading) or **Subscribe to RSS Feed**; includes a resizable `Reed Headlines` Android home screen widget with live unread count and deep-links straight into Reader mode.
- **Offline-First & Portable**: Atomic local JSON persistence, **OPML import/export**, and full **JSON Backup & Restore** (*Merge* or *Replace*).

## Project Structure

```text
.
├── AndroidManifest.xml                  # Permissions, intents, widget receiver, version
├── build.sh                             # Zero-dependency aapt2/javac/d8/zipalign/apksigner build
├── .github/workflows/release.yml        # CI build & release (triggers only on push to main)
├── assets/www/index.html                # Editorial UI, feed/OPML/readability engine, Lightbox, TTS UI
├── res/                                 # Launcher icons, light/dark themes, AppWidget layout & drawables
└── src/com/reed/rssreader/
    ├── MainActivity.java                # Edge-to-edge WebView host, image proxy, SAF pickers, volume keys
    ├── ReedBridge.java                  # @JavascriptInterface native Android bridge
    ├── FeedFetcher.java                 # HttpURLConnection fetcher (redirects, gzip, charset sniffing)
    ├── ImageCache.java                  # Disk-backed SHA-256 LRU offline image cache
    ├── ReedTts.java                     # Offline Android TextToSpeech queue engine
    └── ReedWidgetProvider.java          # Minimalist home screen AppWidgetProvider
```

## Build Locally

Requirements:
- JDK 11+ (tested with JDK 21)
- Android SDK with `platforms/android-35` and `build-tools/35.0.0`
- Python 3 (for zip packaging `classes.dex`)

```bash
export ANDROID_HOME=/path/to/android-sdk
./build.sh
```

This compiles resources, Java sources, and DEX bytecode (`minSdk 24` / Android 7.0+ → `targetSdk 35` / Android 15), aligns the APK, signs it with APK Signature Scheme v2 & v3, and verifies the signature with `apksigner`.

## Automated Releases (GitHub Actions)

`.github/workflows/release.yml` runs **only when new code is pushed to `main`**:
1. Builds and signs `Reed-RSS-Reader-v<versionName>.apk` using `./build.sh`.
2. Creates a GitHub Release tagged `v<versionName>` (or `v<versionName>-<short-sha>` if that tag already exists) with the APK attached and auto-generated notes.

### Optional: Persistent Signing Key for In-Place Updates

To keep releases signed with the same keystore so Android updates cleanly over previous installs, add these repository secrets (**Settings → Secrets and variables → Actions**):

| Secret | Description |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded contents of your `.jks` keystore (`base64 -w 0 reed-release.jks`) |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias (defaults to `reedkey`) |
| `ANDROID_KEY_PASSWORD` | Key password (defaults to keystore password) |

If `ANDROID_KEYSTORE_BASE64` is not set, CI generates a temporary keystore so builds still succeed and attach a valid signed APK.

## Installing the APK

Download the latest `.apk` from the **Releases** page on your Android device (Android 7.0+) and allow *"Install unknown apps"* when prompted.

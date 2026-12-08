# Kino Android Video Player — Uni PC & Antigravity Handoff Guide

Welcome! This archive contains the complete **Kino** offline Android video player project so you can pick up development seamlessly on your uni PC using **Antigravity**.

---

## 1. Quick Start on Your Uni PC

1. **Unzip** this archive to a clean local folder (avoid deeply nested paths with spaces if possible, e.g., `C:\Dev\kino-player` or `~/dev/kino-player`).
2. **Prerequisites** (install if not already on your uni PC):
   - **JDK 17 or JDK 21** (tested on JDK 21)
   - **Android SDK** with **Platform 36 (`android-36`)** and **Build-Tools 36.0.0**
   - **Python 3** (for `tools/check_release.py`)
   - **Git** (optional; full `.git` history is included)
3. **Set `local.properties`** at the project root to point to your uni PC's Android SDK path, e.g.:
   ```properties
   sdk.dir=C\:\\Users\\YOUR_USER\\AppData\\Local\\Android\\Sdk
   ```
   *(On macOS/Linux: `sdk.dir=/Users/YOUR_USER/Library/Android/sdk` or `/home/YOUR_USER/Android/Sdk`)*
4. **Open the folder in Antigravity** and paste the prompt from **`ANTIGRAVITY_PROMPT.txt`** as your first message.

---

## 2. Signing Keystore & In-Place S25 Upgrade (READ THIS!)

- The installed app on the Samsung Galaxy S25 has:
  - **Application ID:** `com.vela.player`
  - **User-facing Name:** `Kino`
  - **Room DB:** `vela_database` (`version = 1`)
  - **DataStore:** `vela_settings`
- **CRITICAL RULE:** Never change `applicationId`, Kotlin package names (`com.vela.player`), signing certificate, Room DB name, or DataStore name unless you explicitly intend to wipe existing watch history, settings, and the user's saved TMDB API key.
- **Keystore Privacy:** Your personal `keystore/` folder is included in this local handoff ZIP so release APKs built on your uni PC keep the exact same signing key (allowing seamless `adb install -r` upgrades over the phone's existing app). **Keep `keystore/` strictly private — it is `.gitignore`d and must NEVER be committed or pushed to GitHub or printed in logs.**

---

## 3. Project Architecture Map

```
app/src/main/java/com/vela/player/
├── MainActivity.kt                  # Single Activity, edge-to-edge, PiP, deep links, background scan trigger
├── data/
│   ├── local/                       # Room DB v1 (media_items, series, watch_progress, series_preferences, media_overrides, watch_history)
│   ├── preferences/                 # DataStore ("vela_settings"): theme, resume rewind, watched %, gestures, subtitles, TMDB key, thumbnail_cache_version
│   ├── repository/LibraryRepository.kt # Reactive Home/Series flows, progress saving, Series Detail cover priority, last-stopped thumbnail capture
│   ├── scanner/
│   │   ├── LibraryScanner.kt        # All-Files + SAF + MediaStore scanner + background v3 mid-episode & last-stopped thumbnail pass
│   │   ├── ThumbnailGenerator.kt    # FFmpeg-backed frame extractor (v3 mid-episode 28%–68% + exact _pos_<sec>.jpg resume frames; MICROSECOND seeks!)
│   │   ├── VideoFingerprinter.kt    # Size + SHA-256(head+mid+tail) fingerprint surviving renames & moves
│   │   ├── SubtitleLocator.kt       # Sidecar SRT/VTT/ASS discovery + charset detection (juniversalchardet)
│   │   └── BackupManager.kt         # Manual & automatic JSON progress export/import (Documents/Vela)
│   └── tmdb/TmdbMetadataFetcher.kt  # Optional offline-cached TMDB posters, backdrops, summaries, episode titles
├── domain/
│   ├── logic/ResumePolicy.kt        # Resume rewind math, watched threshold, series Continue/Up Next targeting
│   └── parser/                      # FilenameParser + FolderSequenceResolver (including gibberish-filename grouping)
├── playback/
│   ├── VelaPlaybackService.kt       # VelaPlayerManager + MediaSessionService + NextRenderersFactory + libass ASS overlay + ordered progress saves
│   ├── SubtitleOffsetHelper.kt      # Subtitle timing offset math (also drives AssRenderer clock shift)
│   ├── TrackPreferences.kt          # Stable per-series audio/subtitle track matching
│   └── VolumeBoostAudioProcessor.kt # Soft-limited 100%–200% volume boost + audio delay
├── ui/
│   ├── theme/VelaTheme.kt           # Cinema Crimson (#E5223B) + OLED True Black (#06070A) + Obsidian Titanium (#11131A / #252A38) + Light + Material You
│   ├── home/                        # HomeScreen (Continue Watching Hero + Row, Recently Added, Series, Movies)
│   ├── series/                      # SeriesDetailScreen (Strict cover banner: Custom -> TMDB -> Local Frame; overflow custom cover menu; ordered episodes)
│   ├── library/                     # LibraryScreen (Series, Movies, virtualized Folders + search)
│   ├── player/                      # PlayerScreen (gestures, HUD, Episodes drawer, PiP, no Skip Intro / no Sleep Timer), PlayerViewModel, PlayerSheets
│   ├── settings/                    # SettingsScreen (Folders, Resume, Subtitles/Audio, Gestures, Theme, Backup, History, TMDB, About)
│   └── onboarding/                  # OnboardingScreen
└── widget/ContinueWatchingWidget.kt # Glance 4x2 and 2x2 Home screen Continue Watching widgets

tools/
├── check_release.py                 # Verifies signed APK: 12 ARM64 16 KB libs, JNI/R8 keeps, ART Baseline Profile
└── host/                            # API 36 Robolectric QA suite (LibraryHostTest + PreviewTest UI & icon screenshot generator)
```

---

## 4. Crucial Engineering Gotchas (Read Before Editing!)

1. **NextLib Frame Seeks Use MICROSECONDS, NOT Milliseconds:**
   - In `nextlib-mediainfo:1.11.1-0.16.0`, BOTH `MediaThumbnailRetriever.getFrameAtTime(timeUs)` and `MediaInfo.getFrameAt(durationMillis)` pass the raw `Long` to FFmpeg `av_rescale_q(..., {1, 1_000_000}, stream->time_base)`. Passing milliseconds causes seeks to land 1,000× too early (e.g. 1–2 s into the intro/HBO static!). Always use `ThumbnailGenerator.toSeekTimeUs(ms)` (`ms * 1_000L`).
2. **Never Combine `DecoderManager` with `AssRenderersFactory`:**
   - `VelaPlayerManager` intentionally uses `NextRenderersFactory` directly (`EXTENSION_RENDERER_MODE_ON`, switching to `EXTENSION_RENDERER_MODE_PREFER` for software decoding). `DecoderManager.attach(player)` causes an `IllegalStateException` with `AssRenderersFactory`. Guarded by `LibraryHostTest`.
3. **Never Modify Core Playback/DB/Identity Without Explicit Reason:**
   - Core resume persistence, `VideoFingerprinter`, `FilenameParser`, `FolderSequenceResolver`, `SubtitleLocator`, `TmdbMetadataFetcher`, and Room v1 schema are battle-tested and verified.

---

## 5. Essential Commands

```bash
# 1. Run all 31 JVM unit tests
./gradlew :app:testDebugUnitTest

# 2. Run Robolectric host QA + generate UI & icon PNG screenshots (app/build/reports/host-images/)
./gradlew --init-script tools/host/init.gradle :app:testDebugUnitTest --tests "qa.*"

# 3. Build Debug & Signed Release APKs
./gradlew :app:assembleDebug :app:assembleRelease

# 4. Copy & Verify Release APK
cp app/build/outputs/apk/release/app-release.apk output/kino-release.apk
python tools/check_release.py output/kino-release.apk
apksigner verify --verbose --print-certs output/kino-release.apk

# 5. Install in place on Samsung Galaxy S25 (preserves all data)
adb install -r output/kino-release.apk
```

---

## 6. Current State & Planned Next Steps

- **Already Done & Verified:**
  - App branded **Kino** (`com.vela.player`), Cinema Crimson (`#E5223B`) + Obsidian Titanium OLED theme, Series Detail strict custom/TMDB/local cover banner, microsecond-fixed `v3` mid-episode thumbnails (28%–68%) + exact **last-stopped frame** covers (`_pos_<sec>.jpg`) for in-progress videos, Skip Intro & Sleep Timer removed.
  - Latest signed release APK is pre-built at `output/kino-release.apk`.
- **Planned Next by User:**
  - Redesign/replace the Kino app icon (`ic_launcher_foreground.xml`, `ic_launcher_background.xml`, `ic_launcher_monochrome.xml`, `ic_splash_logo.xml`).
  - Continue polish and real-device testing on the Samsung Galaxy S25.

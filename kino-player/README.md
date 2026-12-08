# Kino — Offline Android Video Player

Personal offline video player crafted for Samsung Galaxy S25 (Android 15+, One UI 7+, 120 Hz AMOLED).  
Netflix-style Continue Watching & instant resume paired with VLC-level playback, audio, and styled subtitle control.

> **Moving to another PC / resuming in Antigravity?** Read [HANDOFF_UNI_PC.md](HANDOFF_UNI_PC.md) and paste [ANTIGRAVITY_PROMPT.txt](ANTIGRAVITY_PROMPT.txt) into your new Antigravity session.

## Highlights
- **Never Lose Your Place**: Content fingerprinting (`fileSize + SHA-256(head 64 KB + mid 24 KB + tail 64 KB)`) survives file renames and moves, saves every 5 s plus on pause/stop/rotation/swipe-away, keeps progress for 30 days if a file disappears, rewinds 3 s on resume (configurable 0/3/5/10 s), and automatically advances finished episodes to **Up next**.
- **Exact Last-Stopped Covers & Distinct Episode Snapshots**:
  - In-progress episodes/movies capture and display the **exact frame where you stopped watching** as their cover on the Home Continue Watching hero card, Continue Watching row, active episode row, and widget (automatically restoring the clean mid-episode cover when watched or reset).
  - Unwatched episodes extract deterministically varied mid-episode frames (28%–68% of duration, skipping intros/credits and dark/uniform frames) using microsecond-accurate FFmpeg seeking.
- **Smart Series & Gibberish Sequence Detection**: Groups `S01E03`, `1x05`, anime `[Group] Title - 12`, folder seasons (`Show/Season 2/E07`), multi-episode files (`S01E01-E02`), years, and specials (`S00`/`OVA`) — plus `FolderSequenceResolver` for numbered gibberish releases in dedicated show folders.
- **Series Cover Priority**: Series Detail hero banner enforces **Custom Cover → TMDB Backdrop/Poster → Local Video Frame**, with **Set / Change / Remove custom cover** right in the top-right overflow menu.
- **Media3 + NextLib FFmpeg + Native libass**: Hardware video decoding first with FFmpeg/dav1d software fallback; DTS, TrueHD, AC-3, E-AC-3, FLAC, Opus audio; native `libass` styled ASS/SSA anime typesetting; auto-detected external `.srt`/`.vtt`/`.ass` with automatic charset detection (`juniversalchardet`).
- **Flagship Cinema Crimson AMOLED UI**: True-black OLED (`#06070A`), obsidian-titanium cards (`#11131A`) with crisp `1.dp` hairline borders (`#252A38`), vibrant Cinema Crimson (`#E5223B`) CTAs with pure white typography, plus optional Light theme & Material You dynamic color.
- **Clean, Clutter-Free Gestures & Controls**: Single-tap HUD, stacking double-tap ±10 s, left brightness & right volume swipe, horizontal scrub with accurate live thumbnail preview, press-and-hold 2× speed, pinch-to-zoom, aspect cycling, touch lock (long-press unlock), right-edge Episodes drawer, 5 s Up Next overlay, Picture-in-Picture, soft-limited 200% volume boost, audio delay, and ±100 ms hold-to-repeat subtitle sync.
- **100% Offline & Private**: Zero analytics, zero ads, zero tracking. Optional TMDB posters/episode titles are OFF by default and require pasting your own API key in Settings.

## Safe In-Place Upgrade Identity
- **User-facing App Name:** `Kino` (defined in `app/src/main/res/values/strings.xml`)
- **Application ID / Package Name:** `com.vela.player` (**DO NOT CHANGE** if you want `adb install -r` to preserve watch history, settings, and TMDB API key)
- **Room Database & DataStore:** `vela_database` (`version = 1`) and `vela_settings` (**DO NOT RENAME**)

## Build from Source
Requirements: JDK 17+ (tested on JDK 21) and Android SDK 36.

```bash
# Run JVM unit tests (31 tests covering parser, resume, fingerprints, tracks, thumbnails & backdrop priority)
./gradlew :app:testDebugUnitTest

# Run API 36 Robolectric Host QA & UI/Icon screenshot suite (outputs PNGs to app/build/reports/host-images/)
./gradlew --init-script tools/host/init.gradle :app:testDebugUnitTest --tests "qa.*"

# Build Debug APK
./gradlew :app:assembleDebug

# Build Signed Release APK (R8 minify + resource shrinking + Baseline Profile)
./gradlew :app:assembleRelease

# Verify Release APK (12 ARM64 16 KB libs, JNI/R8 keeps, ART Baseline Profile)
python tools/check_release.py output/kino-release.apk
```

## Installing on Samsung Galaxy S25
1. Enable **Install unknown apps** if installing directly on-device (e.g., via WhatsApp/My Files).
2. If Google Play Protect warns about a personal sideloaded build, tap **More details → Install anyway**.
3. On first launch, grant **All files access** so Kino can read video folders and sidecar subtitles (or use SAF folder picker fallback).

Or upgrade in place over USB via ADB (preserves all watch progress & settings):
```bash
adb install -r output/kino-release.apk
```

## License
Licensed under **GNU GPLv3** (`LICENSE`) to respect NextLib's GPLv3 FFmpeg media3 extensions.

# Kino (formerly Vela) — Progress Log

## Working Name & Identity
- **App Name:** `Kino` (user-facing `app_name` in `app/src/main/res/values/strings.xml`)
- **Application ID:** `com.vela.player` (debug suffix `.debug`) — **kept intact** so `adb install -r` upgrades seamlessly without losing watch history, settings, or saved TMDB API key.
- **Target Device:** Samsung Galaxy S25 (Android 15+, One UI 7+, 120 Hz AMOLED)
- **Visual Direction:** Flagship Cinema OLED — True-black OLED (`#06070A`), obsidian-titanium surfaces (`#11131A` / `#191C26`) with crisp `1.dp` `#252A38` hairline borders, Cinema Crimson primary (`#E5223B` with pure `#FFFFFF` CTA text/icons, `#2D0E17` container, `#FF6B7F` highlight), optional Light theme & Material You dynamic color.
- **Launcher Icon:** Minimalist black cat silhouette inside a warm-gold play button (`ic_launcher_foreground`, `ic_launcher_background`, `ic_launcher_monochrome`, `ic_splash_logo`) — user plans to redesign/swap logo later.

## Tech Stack & Key Decisions
- **Core:** Kotlin 2.3.20, Jetpack Compose (BOM 2026.03.01), Material 3, Single Activity, Navigation Compose 2.9.6, MVVM + UDF, Hilt 2.59.2 (KSP 2.3.6), Coroutines & Flow.
- **Playback:** AndroidX Media3 1.11.1 + **NextLib (`nextlib-media3ext:1.11.1-0.16.0` & `nextlib-mediainfo:1.11.1-0.16.0`)** + **libass-android (`io.github.peerless2012:ass-media:0.5.1`)**.
  - `NextRenderersFactory` runs directly in `EXTENSION_RENDERER_MODE_ON` (hardware MediaCodec video/audio first + FFmpeg fallback for DTS/TrueHD/AC-3/E-AC-3/FLAC/Opus/unsupported video) and switches cleanly to `EXTENSION_RENDERER_MODE_PREFER` when the user taps **Try software decoding**.
  - Independent libass overlay clock (`subtitleClockUs`) shifts `AssRenderer` timestamps cleanly without breaking `AssRenderersFactory.createSecondaryRenderer`.
- **CRITICAL NextLib Microsecond Quirk (Documented & Tested!):**
  - Disassembly of `libmediainfo.so` in `nextlib-mediainfo:1.11.1-0.16.0` proved that BOTH `MediaThumbnailRetriever.getFrameAtTime(timeUs)` AND `MediaInfo.getFrameAt(durationMillis)` pass the raw `Long` straight to `av_rescale_q(ts, {1, 1_000_000}, stream->time_base)` (**MICROSECONDS**, despite NextLib naming `MediaInfo.getFrameAt`'s Kotlin parameter `durationMillis`).
  - All thumbnail extraction (`ThumbnailGenerator.toSeekTimeUs`) and player scrub preview (`PlayerViewModel.requestScrubPreview`) multiply milliseconds by `1_000L` and are guarded by unit tests in `KinoPolishTest`.
- **Thumbnails & Last-Stopped Resume Covers:**
  - Base mid-episode covers (`${fingerprint}_v3.jpg`) sample deterministically varied frames strictly in **28%–68%** of duration (golden-ratio sequence by season/episode/fingerprint), checking luminance + contrast std-dev to skip dark/uniform frames.
  - In-progress videos (`positionMs >= 3s` and not watched) automatically capture the exact stopped-at frame to `${fingerprint}_pos_${sec}.jpg` (on pause, exit, background, episode switch, AND retroactively during library scan for previously paused episodes) and update `media_items.thumbnailPath` with zero Room schema migration. Completing or resetting progress restores the clean `_v3.jpg` base cover and deletes temporary `_pos_*.jpg` files.
- **Gibberish-Aware Series Parser:** Two-pass `FilenameParser` + `FolderSequenceResolver` identifies Season/Episode order and numbered gibberish releases without merging unrelated downloads or movie trilogies.
- **Fingerprinting:** `fileSize + SHA-256(head 64 KB + mid 24 KB + tail 64 KB)` (with legacy v1 ID preservation) survives renames and moves; 30-day orphan progress retention.

## Reusable Host QA Harness
Run on any Windows/Linux/macOS machine without a physical device:
```bash
# Standard JVM unit tests (31 tests)
./gradlew :app:testDebugUnitTest

# API 36 Robolectric host QA (Room 1,000-file scan/move/restore, ExoPlayer+NextLib+libass lifecycle, Compose + Glance widget + adaptive icon screenshots at 100% and 200% font)
./gradlew --init-script tools/host/init.gradle :app:testDebugUnitTest --tests "qa.*"

# Post-R8 release verification (12 ARM64 16 KB libs, JNI descriptors, reflection/serializer symbols, ART Baseline Profile)
python tools/check_release.py output/kino-release.apk
```

## Completed Phases
- [x] **M1–M4:** Core offline video player, gestures/subtitles/audio/PiP/MediaSession, AMOLED + Material You, Glance widgets, shortcuts, backup/restore, Baseline Profile, R8 release.
- [x] **Phases 1–8 (Audit, Hardening & Visual QA):** Signing hygiene, lint fatal checks, ordered resume writes, `TrackKey` preferences, independent libass timing, virtualized Folders, NextLib+libass crash fix, 200% font accessibility audit, off-main cold-start WorkManager scheduling.
- [x] **Phase 9 (Kino Rebrand & Polish Pass 1 — `f96aa8e`):** Renamed user-facing branding to `Kino` (preserving `com.vela.player` in-place upgrade), new adaptive black-cat play button icon, Series Detail strict hero cover priority (`Custom Cover → TMDB → Local Frame`) + overflow cover picker/remover.
- [x] **Phase 10 (Real S25 Feedback Fixes & Uni PC Handoff):**
  - Root-caused identical HBO-static episode thumbnails to NextLib's 1000× microsecond seek quirk; fixed `ThumbnailGenerator` + `PlayerViewModel` scrub preview (`ms * 1000L`), bumped cache to `v3` for automatic refresh, added luminance+contrast scene validation.
  - Added exact **last-stopped frame capture** (`_pos_<sec>.jpg`) for in-progress Continue Watching hero/row/episode/widget covers (live on pause/exit/background + retroactive on launch scan; cleanly reverts to `_v3.jpg` when watched/reset).
  - Upgraded theme & widgets from dull amber/yellow to **Cinema Crimson (`#E5223B`) + Obsidian Titanium (`#11131A` / `#252A38`)** with pure white CTAs and brighter hero frame framing.
  - Removed Skip Intro button/dialog and Sleep Timer button/sheet from the player to keep controls clutter-free.
  - Packaged portable uni-PC handoff documentation (`HANDOFF_UNI_PC.md`, `ANTIGRAVITY_PROMPT.txt`) and ZIP archive.

## Pending / Next Ideas for Uni PC
- Custom app logo redesign (user plans to iterate on the Kino icon later).
- Live on-device acceptance testing on the Samsung Galaxy S25 over USB ADB (`adb devices` + optional `@mobilenext/mobile-mcp`) for swipe-away resume, 4K HDR / DTS / ASS playback, and launcher widgets.

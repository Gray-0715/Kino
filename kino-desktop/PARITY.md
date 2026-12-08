# Kino Desktop — Android Parity Matrix

Source of truth: current Android Kino project (`../kino-player`, commit `be06348` + updated crimson black-cat play logo).

Status legend:
- **DONE** — 1:1 behavioral and visual parity planned/implemented.
- **ADAPTED** — Same user goal and visual identity, adapted ergonomically for Windows PC/laptop.
- **N/A** — Android-only platform concept with no Windows equivalent (reason stated).

---

## 1. Identity, Theme & Assets

| Android Feature | Desktop Status | Notes / Desktop Mapping |
|---|---|---|
| App name `Kino` | **DONE** | Window title, installer, Start Menu, Settings About, taskbar identity = `Kino`. |
| New crimson black-cat play logo | **DONE** | Single swappable source folder (`assets/logo/`) + Python script (`tools/build_logo.py`) regenerating `.ico` (16–256px) and `.png` app/window icons. |
| Cinema Crimson OLED Dark palette (`#06070A`, `#11131A`, `#191C26`, `#222634`, `#252A38`, `#E5223B`, `#FF6B7F`, `#2D0E17`, `#FFFFFF`) | **DONE** | Identical `VelaTheme` color scheme, typography (`tnum` tabular numerals), shapes (`8/12/16/22/28dp`), and `1dp` hairline borders. |
| Light theme (`#F6F7FA`, `#FFFFFF`, `#ECEEF4`, `#D11932`) & System theme | **DONE** | Identical Light palette + automatic Windows AppsUseLightTheme detection for `System`. |
| Material You dynamic color | **ADAPTED** | Adapts to Windows accent color (`DWM\AccentColor`) toggle + curated accent presets (Cinema Crimson default, Warm Gold, Ocean Blue, Emerald, Violet). |
| Reduced-motion support | **ADAPTED** | Respects Windows `SPI_GETCLIENTAREAANIMATION` setting in `LocalReducedMotion`. |
| Android 12+ Splash Screen | **ADAPTED** | Fast cold start (< 2s) with dark OLED window background `#06070A` and dark Win32 DWM title bar immediately on launch. |

---

## 2. Navigation & Desktop Layout

| Android Feature | Desktop Status | Notes / Desktop Mapping |
|---|---|---|
| Bottom `NavigationBar` (Home, Library, Settings) | **ADAPTED** | Persistent left `NavigationRail` with Kino logo mark at top, Home / Library / Settings destinations, same active pill styling (`primaryContainer` + `primary`). |
| 3-step Onboarding (All Files Access → Folder Picker → Ready) | **ADAPTED** | 2-step desktop Onboarding (Choose library folders with Videos/Downloads pre-selected + native Windows folder picker → Ready), skipped once completed. |
| Home Screen: Continue Watching Hero Card (1-tap Resume / Play next) | **DONE** | Larger widescreen desktop hero card with last-stopped frame backdrop, bottom-weighted cinematic scrim, progress bar, primary crimson CTA, right-click/overflow context actions (Mark watched, Remove from Continue Watching). |
| Home Screen: Continue Watching Row, Recently Added, Series, Movies shelves | **DONE** | Same shelf order, card design, `New` badge, progress bars, horizontal scroll + mouse-wheel/arrow scrolling, right-click context menus matching long-press sheets. |
| Library Screen: Search bar + `Series / Movies / Folders` segmented tabs | **DONE** | Wider adaptive poster grids (`GridCells.Adaptive(168.dp)` for 4–8 columns depending on window size), virtualized expandable Folders list, instant search. |
| Series Detail Screen: Strict cover banner (`Custom → TMDB → Local Frame`), Season chips, Ordered Episodes, Mark earlier watched prompt, Rename/Custom cover/Remove cover menu | **DONE** | Full parity including parallax collapsing header, primary Resume/Play CTA, overflow custom cover picker/remover, episode context menus (Play from start, Mark watched/unwatched, Reset progress, Edit episode / move series). |
| `EditMediaMetadataSheet` (Edit title, Mark as movie, Season/Episode/Title override) | **DONE** | Modal dialog/sheet with identical fields and live override re-application. |
| Resizable window, DPI scaling (100% / 150% / 200%), remembered size & position | **ADAPTED** | Persisted window x/y/width/height/maximized state, multi-monitor safe bounds clamping, Compose/Skiko crisp HiDPI rendering. |

---

## 3. Core Domain Logic, Scanning & Storage (Ported + Unit Tested)

| Android Feature | Desktop Status | Notes / Desktop Mapping |
|---|---|---|
| `FilenameParser` & `FolderSequenceResolver` (S01E03, 1x05, anime `[Group] Title - 12`, folder seasons, multi-ep `S01E01-E02`, specials/OVA, gibberish release grouping, anti-merge/sequel guards) | **DONE** | Direct Kotlin port + all existing unit tests ported (`FilenameParserTest`, `CoreLogicTest`, `RealMediaAndScaleTest`). |
| `VideoFingerprinter` (`fileSize + SHA-256(head 64KB + tail 64KB) + v2 3x8KB interior blocks`, legacy v1 ID preservation across renames/moves) | **DONE** | Direct Kotlin port + `FingerprintRegressionTest`. |
| `ResumePolicy` (rewind 0/3/5/10s, watched threshold 85–98% + 75s credits tail for >=5min videos, Continue/Up Next resolution, 30-day orphan retention) | **DONE** | Direct Kotlin port + `ResumeRegressionTest`, `CoreLogicTest`. |
| `SubtitleLocator` (same dir + `Subs`/`Subtitles` nested folders, language/role/regional tags, `juniversalchardet` auto-encoding → UTF-8 cache) | **DONE** | Direct Kotlin port using `juniversalchardet` + unit tests. |
| `TrackPreferences` (`TrackKey` JSON matching, `SubtitleOffsetHelper` ±100ms clamp/format/ASS shift) | **DONE** | Direct Kotlin port + `TrackPreferencesTest`. |
| `ThumbnailGenerator` (v3 mid-episode 28%–68% golden-ratio scene-scored frames + `_pos_<sec>.jpg` exact last-stopped resume covers + automatic revert on watched/reset) | **DONE** | Ported logic (`KinoPolishTest`) backed by `libmpv`/FFmpeg frame extraction on Windows. |
| SQLite Database (Room v1 tables: `media_items`, `series`, `watch_progress`, `series_preferences`, `media_overrides`, `watch_history`) | **DONE** | Identical SQLite schema via `sqlite-jdbc` (WAL mode, transactional ordered writes) stored in `%APPDATA%\Kino` (or `./data` when `portable.txt` sits next to `Kino.exe`). |
| `BackupManager` (manual Export/Import JSON + optional periodic auto-backup to `Documents/Kino` / `Documents/Vela`) | **DONE** | 100% compatible `VelaBackupPayload` JSON schema (`schemaVersion = 1`) — backups can move freely between Android Kino and PC Kino! |
| Optional TMDB metadata fetcher (OFF by default, user API key, disk-cached posters/backdrops/overview) | **DONE** | Direct Kotlin port using `java.net.HttpURLConnection`, strictly zero network calls unless enabled. |
| Background folder scan + new file detection (`MediaStoreScanObserver` / `WorkManager`) | **ADAPTED** | Native Java NIO `WatchService` recursive folder watcher + manual rescan button + startup background scan. |
| Android SAF (`OpenDocumentTree`) / All Files Access permission | **ADAPTED** | Native Windows folder picker dialog + drag-and-drop files or folders directly onto the Kino window. |

---

## 4. Video Player & Controls

| Android Feature | Desktop Status | Notes / Desktop Mapping |
|---|---|---|
| Full codec engine (MKV, MP4, AVI, WebM, HEVC 10-bit, 4K, HDR, AV1, DTS, TrueHD, AC-3, E-AC-3, FLAC, Opus, multi-audio) | **DONE** | Bundled `libmpv-2.dll` (FFmpeg + dav1d + libass + libplacebo HDR tone-mapping). |
| Hardware decoding first + software fallback ("Try software decoding") | **DONE** | `hwdec=auto-safe` / `d3d11va-copy` default with one-click toggle to `hwdec=no` software decoding. |
| Native styled ASS/SSA typesetting (`libass`) + "Use original ASS styling" toggle | **DONE** | Native `libass` built into `libmpv` (`sub-ass-override=no` vs `force` when toggling original styling). |
| Subtitle Tracks, Sync (±100ms hold-to-repeat + Apply to all episodes), Style editor (font size, vertical position, colors, bg box, bold/outline/shadow), Add/Remove external subtitle | **DONE** | Full parity with live `libmpv` property updates (`sub-delay`, `sub-font-size`, `sub-pos`, `sub-color`, `sub-back-color`, `sub-bold`, `sub-border-size`, `sub-shadow-offset`, `sub-add`). |
| Audio track switching + per-series audio/subtitle track memory | **DONE** | Instant `libmpv` `aid`/`sid` switching + `TrackKey` persistence per series. |
| Volume boost 100%–200% (soft-limited) + Audio delay (±50ms) | **DONE** | `libmpv` `volume` (0–200% with `volume-max=200` + `af=alimiter` soft-limiting above 100%) + `audio-delay`. |
| Playback speed (0.25×–3.0×, presets, `[` and `]` keys, hold-2×) | **DONE** | Full Speed sheet + keyboard `[` / `]` / `Backspace` reset. |
| Aspect ratio cycling (Fit, Fill, Zoom, 16:9, 4:3) + zoom | **DONE** | `libmpv` `video-aspect-override`, `panscan`, `video-zoom` + `A` shortcut. |
| Chapter ticks on seek bar + live scrub thumbnail preview | **DONE** | `libmpv` chapter list + throttled background frame preview on seek bar hover/drag. |
| Right-edge Episodes side drawer + 5s Netflix-style Up Next overlay | **DONE** | Exact same UI drawn cleanly over video with zero airspace flicker. |
| Video Info dialog (file, resolution, video codec, FPS, audio codec, decoder mode, path) | **DONE** | Populated live from `libmpv` properties (`video-params`, `audio-params`, `hwdec-current`, `container-fps`). |
| Phone touch gestures (double-tap ±10s, brightness/volume swipe, scrub, hold-2×, pinch-zoom) | **ADAPTED** | Desktop keyboard + mouse + touchpad controls (`Space`/`K` play/pause, `Left`/`Right` ±5s / `Shift+Arrows` ±30s, `Up`/`Down` & mouse wheel volume, `F`/double-click fullscreen, `M` mute, `S` subtitles, `A` aspect/audio, `N`/`P` next/prev episode, `[`/`]` speed, `Z`/`X` sub sync, `E` episodes drawer, `I` mini-player, `Esc` exit fullscreen/close sheet/back, hover-reveal HUD, drag-and-drop). Touch gestures remain supported on 2-in-1 touchscreens. |
| Picture-in-Picture (`PiP`) | **ADAPTED** | Compact frameless/minimal **Always-on-Top Mini Player** mode (`I` key or PiP button) resizable in any corner. |
| Orientation Lock / Touch Screen Lock | **ADAPTED** | Orientation Lock is **N/A** on desktop (PC monitors don't auto-rotate like phones); Touch Lock kept optional for 2-in-1 laptops or omitted from cluttered desktop top bar (replaced by Fullscreen & Mini-Player buttons). |
| Keep screen on while playing (`FLAG_KEEP_SCREEN_ON`) | **ADAPTED** | Win32 `SetThreadExecutionState(ES_CONTINUOUS | ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED)` while playing; cleared on pause/exit. |

---

## 5. Settings & Windows OS Integration

| Android Feature | Desktop Status | Notes / Desktop Mapping |
|---|---|---|
| Settings: Library folders, Resume & playback, Subtitles & audio, Appearance, Backup/History/TMDB, About & Licenses | **DONE** | Full parity, plus desktop-specific **Windows Integration** card (optional file associations / Open With, portable mode indicator, keyboard shortcuts cheat sheet). |
| Watch History sheet (deduplicated 10-min window, clickable resume, Clear) | **DONE** | Identical SQLite table and UI. |
| Glance Home Widgets (4×2, 2×2) & Dynamic Launcher Shortcut | **ADAPTED** | **Windows Taskbar Jump List** ("Continue Watching" tasks) + **Taskbar Playback Progress Bar** (`ITaskbarList3`). |
| Android `MediaSessionService` & Lock-screen controls | **ADAPTED** | **Windows Media Keys** (`VK_MEDIA_PLAY_PAUSE`, `NEXT`, `PREV`, `STOP`) + **Windows SMTC** (System Media Transport Controls overlay showing title, playback state, next/prev). |
| Android `ACTION_VIEW` ("Open with Kino") | **ADAPTED** | Command-line file argument handling, single-instance IPC handoff (opening a second file routes to the running Kino window), drag-and-drop, and optional HKCU "Open with Kino" registration (never forces default). |
| Android `adb install -r` APK | **ADAPTED** | Self-contained **Portable ZIP (`Kino-Windows-x64.zip`)** + **Windows Installer (`Kino-Setup-x64.exe`)** with bundled JRE + `libmpv-2.dll`, `README-FRIENDS.txt`, and `THIRD-PARTY-LICENSES.txt`. |

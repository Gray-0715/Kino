# Kino — Project Architecture & Agent Guide (`AGENTS.md`)

Kino is a personal, offline-first media player suite spanning **Windows Desktop** (`kino-desktop`, Compose Multiplatform + `libmpv`) and **Android** (`kino-player`, Jetpack Compose + Media3/NextLib + `libass`). It auto-detects series and movies, cleans ugly release filenames, presents a Netflix-style Cinema Red UI with frame-accurate resume, and includes a built-in neutral BitTorrent/magnet downloader with automatic library sorting.

> **WARNING — OneDrive Sync Hazard:** If this repository is located inside a OneDrive-synced folder (such as `C:\Users\...\OneDrive\Desktop\...`), OneDrive can lock or conflict `.git/` index/pack files and cause Gradle build lock contention. **Safest fix:** Move the working clone outside OneDrive (e.g. `C:\Dev\Kino`) and sync across devices via GitHub (`git push` / `git pull`).

---

## 1. Repository & Module Map

```text
Kino/
├── AGENTS.md                         # This guide (keep accurate across sessions)
├── README.md                         # Portfolio README covering both platforms
├── .gitignore                        # Strict root ignore rules (anchored for data/native/output)
├── .env.example                      # Safe env var template (keystore passwords + optional TMDB key)
├── kino-desktop/                     # Windows Compose Multiplatform Desktop app (Kotlin 2.3 + JDK 21)
│   ├── assets/logo/logo.png          # Untouched user logo source of truth (pure resize/pad only — NEVER redraw/recolor)
│   ├── build.gradle.kts              # Build output redirected to %LOCALAPPDATA%\kino-desktop-build
│   ├── packaging/                    # Inno Setup installer (.iss) + UTF-8 JNI C# launcher (KinoLauncher.cs)
│   ├── tools/                        # build_logo.py, package_windows.ps1 (ZIP + EXE + packaging gates)
│   └── src/main/kotlin/com/kino/desktop/
│       ├── Main.kt                   # Window lifecycle, borderless fullscreen, tray, navigation rail, IPC
│       ├── data/
│       │   ├── local/                # AppPaths, Entities, KinoDatabase (SQLite via sqlite-jdbc)
│       │   ├── preferences/          # UserPreferencesRepository (JSON settings + window bounds + torrent prefs)
│       │   ├── repository/           # LibraryRepository (reactive StateFlows, progress, covers)
│       │   ├── scanner/              # LibraryScanner, ThumbnailGenerator, VideoFingerprinter, SubtitleLocator, FolderWatcher, BackupManager
│       │   ├── tmdb/                 # Optional off-by-default TMDB metadata fetcher
│       │   └── torrent/              # DesktopTorrentEngine (libtorrent4j), TorrentAutoSorter, TorrentModels
│       ├── domain/                   # FilenameParser, FolderSequenceResolver, ResumePolicy, LibraryModels
│       ├── platform/                 # WindowsIntegration (DWM dark bar, Win32 borderless fullscreen, ITaskbarList3, JumpList, HKCU Open With & magnet:/.torrent capabilities, SystemTray, SingleInstanceBridge, media keys)
│       ├── playback/                 # LibMpvNative, MpvGlSurface, MpvPlayerController, SubtitleOffsetHelper, TrackPreferences
│       └── ui/                       # theme (KinoTheme), components (KinoComponents + async LRU image cache), home, library, series, player, downloads, settings, onboarding
└── kino-player/                      # Android app (Kotlin 2.3 + Jetpack Compose + AGP 9 + Android SDK 36)
    ├── gradle/libs.versions.toml     # Centralized dependency catalog
    ├── tools/                        # check_release.py (16 KB ELF + R8 + Baseline Profile gate), host/ Robolectric QA
    └── app/src/main/java/com/vela/player/
        ├── MainActivity.kt           # Single Activity, edge-to-edge, PiP, video + magnet/.torrent deep links
        ├── VelaApplication.kt        # Hilt + WorkManager + notification channels
        ├── data/
        │   ├── local/                # Room DB ("vela_database" v1 — DO NOT RENAME)
        │   ├── preferences/          # DataStore ("vela_settings" — DO NOT RENAME)
        │   ├── repository/           # LibraryRepository
        │   ├── scanner/              # LibraryScanner, ThumbnailGenerator (MICROSECOND seeks!), VideoFingerprinter, SubtitleLocator, BackupManager
        │   ├── tmdb/                 # Optional TMDB fetcher
        │   └── torrent/              # AndroidTorrentEngine (libtorrent4j), TorrentForegroundService, TorrentAutoSorter, TorrentModels
        ├── di/AppModule.kt           # Hilt DI bindings
        ├── domain/                   # FilenameParser, FolderSequenceResolver, ResumePolicy, LibraryModels
        ├── playback/                 # VelaPlaybackService (NextRenderersFactory + libass), SubtitleOffsetHelper, TrackPreferences, VolumeBoostAudioProcessor
        ├── ui/                       # theme (VelaTheme), navigation (VelaApp), components, home, library, series, player, downloads, settings, onboarding
        └── widget/                   # Glance 4x2 & 2x2 Continue Watching widgets
```

---

## 2. Build, Run & Test Commands

### Windows Desktop (`kino-desktop`)
Requires **JDK 21** and `libmpv-2.dll` cached at `%LOCALAPPDATA%\kino-desktop-cache\mpv-dev\libmpv-2.dll` for packaging.
```powershell
cd kino-desktop

# Run unit tests
.\gradlew.bat test --no-daemon

# Run app in dev mode
.\gradlew.bat run

# Build distributable app image
.\gradlew.bat createDistributable --no-daemon

# Build portable ZIP + Inno Setup installer + run automated Unicode/spaces smoke-test gates
powershell -ExecutionPolicy Bypass -File tools\package_windows.ps1
```

### Android (`kino-player`)
Requires **JDK 17/21**, **Android SDK 36**, and `kino-player/local.properties` (`sdk.dir=...`).
```powershell
cd kino-player

# Run JVM unit tests
.\gradlew.bat :app:testDebugUnitTest --no-daemon

# Build Debug & Signed Release APKs
.\gradlew.bat :app:assembleDebug :app:assembleRelease --no-daemon

# Verify Release APK (ARM64 16 KB ELF alignment, JNI/R8 keeps, ART Baseline Profile)
python tools/check_release.py app/build/outputs/apk/release/app-release.apk

# Install in-place upgrade over USB (preserves watch history & settings)
adb install -r output/kino-release.apk
```

---

## 3. Signing & Upgrade Identity (CRITICAL — DO NOT BREAK)

- **Android Application ID:** `com.vela.player` (display name `Kino`). **NEVER change `applicationId`, Room DB name (`vela_database`), or DataStore name (`vela_settings`)** so `adb install -r` upgrades preserve watch history, settings, and saved TMDB key.
- **Signing Keystore:** Stored locally at `kino-player/keystore/` (`vela-release.jks` + `keystore.properties`, strictly `.gitignore`d). Can also be supplied via `VELA_STORE_PASS`, `VELA_KEY_ALIAS`, `VELA_KEY_PASS` environment variables.
- **16 KB Page Size (Samsung Galaxy S25 / Android 15+):** All native `.so` libraries under `lib/arm64-v8a/` MUST have `>= 16384` ELF LOAD alignment. `org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39` is built with NDK r29 and satisfies 16 KB alignment.

---

## 4. Design System & Theme Tokens

Centralized in `KinoTheme.kt` (desktop) and `VelaTheme.kt` (Android):
- **Brand Red (Netflix Red):** `#E50914` (`Primary`)
- **Hover / Press Red:** `#F6121D` (`PrimaryHover`)
- **Deep Red:** `#B20710` (`PrimaryDeep`)
- **Active / Focus Red Glow:** `Color(0x59E50914)` (`rgba(229, 9, 20, 0.35)`)
- **Dark Background:** `#0A0A0D` (near-black OLED canvas)
- **Surfaces:** `#14141A` (`Surface`), `#1C1C24` (`SurfaceElevated`), `#252530` (`SurfaceHigh`)
- **Hairline Outline:** `#2A2A36`
- **Motion:** 200–250ms ease/spring transitions; desktop poster/shelf card hover scale `1.04f` with soft red glow (full-width episode rows use `InteractiveRowCard` with zero scaling + border/glow); primary buttons use `#F6121D -> #E50914` gradient + glow (`KinoPrimaryButton` / `VelaPrimaryButton`); Android press feedback (`0.965f`); animated skeleton shimmer while loading; lightened hero gradient scrim keeping artwork clearly visible.
- **Logo Policy (STRICT):** `kino-desktop/assets/logo/logo.png` is the untouched user logo source of truth. `kino-desktop/tools/build_logo.py` performs pure resize/pad only (never redraw, recolor, add glow, or stylize). Android adaptive icon uses `#000000` background + safe-zone foreground + white-on-transparent `ic_notification_kino.png`.
- **Scanner & Episode Row Policy:** `FilenameParser`, `FolderSequenceResolver`, and `LibraryScanner` match baseline `809bd0e` (enforced by `ScannerBaselineGoldenTest` + `scanner_baseline_809bd0e.json`). Episode rows display `"S1 · E1"` (via `LibraryRepository.formatSeasonEp`) matching Home without changing metadata/durations.
- **Corner Radii & Spacing:** `8dp` (chips/badges), `12dp` (controls/buttons), `16dp` (cards), `22dp` (hero/dialogs); 4dp/8dp/12dp/16dp/24dp spacing scale.

---

## 5. Torrent Architecture Plan & Conventions

- **Engine:** `org.libtorrent4j:libtorrent4j:2.1.0-39` on both platforms (`libtorrent4j-windows:2.1.0-39` on Windows with `libtorrent4j.dll` extracted beside `Kino.exe` and auto-extracted at runtime via `libtorrent4j.jni.path`; `libtorrent4j-android-arm64:2.1.0-39` + `android-arm` + `android-x86_64` on Android).
- **Current Release Version:** `1.1.2` (Android `versionCode = 4`, `applicationId = com.vela.player`; Windows `1.1.2`). Installers & APKs are published in GitHub Releases, never committed to Git. Settings About shows `Version 1.1.2 (build <gitSha>, <YYYY-MM-DD>)` on both apps.
- **Windows Upgrade & Launcher Integrity:** `KinoLauncher.cs` parses `app\Kino.cfg` as the authoritative classpath (never globs `*.jar`), `kino-installer.iss` force-closes running `Kino.exe` and purges `{app}\app`, `{app}\runtime`, and native DLLs via `[InstallDelete]` before installing (never touching `%APPDATA%\Kino`), and `SingleInstanceBridge` tracks build IDs so newer launches replace older tray instances via `QUIT_FOR_UPGRADE`.
- **Libtorrent4j Reliability & Diagnostics:** Both `DesktopTorrentEngine` and `AndroidTorrentEngine` use delta `SettingsPack()` (never `SettingsPack.defaultSettings()`, which wiped `alert_mask` on `applySettings` and dropped multi-node DHT bootstrap nodes), inject magnet `&tr=` trackers onto `TorrentHandle` after `fetchMagnet`/`download`, strip stale `UPLOAD_MODE`/`STOP_WHEN_READY`/`PAUSED` flags, and expose a per-torrent **Diagnostics** dialog with **Copy logs** and **Reannounce**. On Android, `resolveWritableSaveDir()` probes real POSIX writability and falls back to `getExternalFilesDir(DIRECTORY_DOWNLOADS)/kino_torrents` under Scoped Storage, `ConnectivityManager.NetworkCallback` reopens sockets on network transitions, and `TorrentForegroundService` holds WakeLock/WifiLock while active.
- **Neutral Client Safety:** Zero built-in torrent search/indexers. Never auto-execute downloaded files. Flag/warn on executable extensions (`.exe`, `.msi`, `.bat`, `.cmd`, `.ps1`, `.vbs`, `.scr`, `.apk`, `.sh`, `.jar`, `.com`, `.pif`, `.dll`) in the add-torrent preview dialog and download list.
- **Session Persistence:** Fastresume data (`.resume`) and `.torrent` metadata persisted in app data (`torrents/` directory) + JSON manifest (`torrents.json`), avoiding breaking changes to Android Room DB v1 schema.
- **Auto-Sort Pipeline:** Reuses `FilenameParser` + `FolderSequenceResolver`. On torrent completion, inspects video files, determines `Series/<Show>/Season XX/` or `Movies/`, handles season packs and filename collisions, sends low-confidence/ambiguous items to `_Unsorted` (flagged in UI), moves storage via `TorrentHandle.moveStorage(...)` so seeding continues seamlessly, and triggers `LibraryScanner`.
- **Platform Hooks:**
  - **Windows:** HKCU `magnet:` and `.torrent` registration + `Capabilities` (`URLAssociations` / `FileAssociations`) + `RegisteredApplications`, opens `ms-settings:defaultapps` (never hacks `UserChoice`), forwards via `SingleInstanceBridge`, close dialog with `SystemTray` option when downloads are active, UPnP/NAT-PMP enabled.
  - **Android:** `TorrentForegroundService` (`foregroundServiceType="dataSync"`) with progress notification + Pause/Resume actions, `POST_NOTIFICATIONS`, Wi-Fi only connectivity guard, `magnet:` and `.torrent` `<intent-filter>`s in `MainActivity`.
- **Engineering Gotchas:**
  - NextLib frame seeks on Android use **microseconds**, not milliseconds (`ThumbnailGenerator.toSeekTimeUs(ms)`).
  - Never combine `DecoderManager` with `AssRenderersFactory` on Android.
  - Never perform synchronous `File.isFile` / `File.lastModified()` I/O on the Compose UI thread in `kino-desktop`.

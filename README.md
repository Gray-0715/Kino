# Kino

**A Cinema Crimson offline-first media player suite for Windows Desktop and Android, featuring instant frame-accurate resume, smart series grouping, and hardware-accelerated playback.**

Download the signed Android APK, Windows x64 installer, or Windows x64 portable ZIP from [GitHub Releases](https://github.com/Gray-0715/Kino/releases/latest).

---

## Key Features

- **Cross-Device Offline Experience**: Built for both Windows (`kino-desktop`) and Android (`kino-player`) with a unified Cinema Crimson (`#E5223B`) & Obsidian Titanium (`#06070A` / `#11131A`) dark UI.
- **Never Lose Your Place**: Content fingerprinting (`fileSize + SHA-256(head + mid + tail)`) survives file renames and moves, saves progress automatically, and captures exact last-stopped frames as Continue Watching covers.
- **Smart Series & Sequence Grouping**: Automatically groups `S01E03`, `1x05`, anime `[Group] Title - 12`, folder seasons, multi-episode files, specials, and numbered releases.
- **Optional Cross-Device Sync**: Sync watch progress, watched status, and series preferences between Android and Windows using [your own HTTPS server](kino-sync-server/README.md). Sync starts off and sends playback metadata only. Each device needs a local copy of the video.
- **Pro Playback & Styled Subtitles**:
  - **Windows Desktop (`kino-desktop`)**: Compose Multiplatform + native `libmpv` OpenGL rendering, borderless multi-monitor-safe fullscreen, Win32 Taskbar progress & Jump Lists, global media keys, and drag-and-drop.
  - **Android (`kino-player`)**: Media3 + NextLib FFmpeg + native `libass` ASS/SSA subtitle rendering, 200% soft-limited volume boost, PiP, gesture controls, and Glance home screen widgets.
- **100% Private & Offline-First**: Zero analytics, zero ads, zero tracking. Optional TMDB metadata fetching is off by default and uses your own API key.

---

## Tech Stack

| Component | Technologies |
| :--- | :--- |
| **Desktop (`kino-desktop`)** | Kotlin 2.3, Compose Multiplatform Desktop, Skiko OpenGL, `libmpv` (JNA), SQLite (`sqlite-jdbc`), Win32 `User32` / `Dwmapi` / `ITaskbarList3` |
| **Android (`kino-player`)** | Kotlin, Jetpack Compose (Material 3), Media3 / ExoPlayer, NextLib FFmpeg, `libass`, Room, DataStore, Hilt, Glance Widgets |
| **Tooling & Testing** | Gradle (Kotlin DSL), JUnit 4, Robolectric, Inno Setup (Windows installer) |

---

## Setup & Run Instructions

### Prerequisites
- **JDK 21** (or JDK 17+)
- **Windows 10/11** (for `kino-desktop`)
- **Android SDK 36** (for `kino-player`)

### 1. Environment Configuration
Copy `.env.example` to `.env` if you are building signed Android release APKs:
```bash
cp .env.example .env
```
For Android builds, create `kino-player/local.properties` with your local Android SDK path:
```properties
sdk.dir=C\:\\Users\\YOUR_USER\\AppData\\Local\\Android\\Sdk
```

### 2. Run Kino Desktop (Windows)
```bash
cd kino-desktop
./gradlew run
```
Run desktop unit tests:
```bash
cd kino-desktop
./gradlew test
```

### 3. Build & Test Kino Android
```bash
cd kino-player
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

---

## Screenshots

> *Screenshots coming soon — placeholders for desktop and mobile views.*

| Desktop Home & Library | Desktop Player (Borderless Fullscreen) |
| :---: | :---: |
| ![Desktop Home Placeholder](docs/screenshots/desktop-home.png) | ![Desktop Player Placeholder](docs/screenshots/desktop-player.png) |

| Android Home | Android Player |
| :---: | :---: |
| ![Android Home Placeholder](docs/screenshots/android-home.png) | ![Android Player Placeholder](docs/screenshots/android-player.png) |

---

## License

Licensed under the **GNU General Public License v3.0 (GPLv3)** — see [LICENSE](kino-desktop/LICENSE).

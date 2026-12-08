# Vela independent review

## Phase 1 · Baseline

Clean tree checkpoint 0371c7f. Clean offline build without build cache assembled debug and minified release. Both lint reports had 0 errors and 28 warnings. Of 13 JVM tests in three classes, 12 passed during the build. Resolving 2,000 names took 5,611 ms against a 2,500 ms limit. All 13 passed when rerun alone. The media test reads file metadata and names. It does not play video.

Enabled fatal lint errors and pinned the existing Kotlin annotation target behavior. The active signing material was absent from all 159 reachable Git objects and 21 local logs checked. Removed an unused hard-coded password fallback and broadened ignore rules. That old literal remains in earlier commits. No history rewrite or key rotation.

ADB found no phone. Firmware virtualization is disabled and the hypervisor driver is unavailable. Software API 36 and 36.1 AVDs stalled before boot. No BIOS or Windows settings were changed.

## Phase 2 · Release risks

Checked merged R8 rules. NextLib and Media3 are kept. ass-kt supplies keeps for all six JNI callback classes. Hilt, Room, Glance and Coil supply consumer rules or generated code. UniversalDetector is called directly. Removed blanket warning suppression for playback libraries. Added a repeatable post-R8 check. The clean release has 12 ARM64 libraries including FFmpeg and libass, dav1d markers, 16 KB ELF alignment and eight JNI descriptors. The merged profile expands to 723 Vela lines. The packaged ART profile matches the DEX. Installation and compilation by ART remain unverified.

Retained mediaPlayback foreground permission/type, POST_NOTIFICATIONS, PiP, content/file video/* and All files access. Made the app-started service private, disabled cloud app backup and removed unused media permissions. Manual JSON backup remains. [Media session notifications are exempt](https://developer.android.com/develop/ui/views/notifications/notification-permission#exemptions). [Android restricts picking the Download root](https://developer.android.com/training/data-storage/shared/documents-files#grant-access-directory). Use a subfolder or All files access.

## Phase 3 · Playback, storage and library

27 JVM tests passed with no skips. They cover 12:34 → 12:31, completion boundaries, overlapping episodes, moved files, legacy IDs, mixed folders, ten shuffled Thrones episodes, track preferences and timing. The parser resolved 2,000 names in 288 ms. The final build will recheck the service registration, timer and mixed-season guards added during compilation.

Ordered bookmark writes and transactional updates protect progress from stale callbacks and track edits. Recents flush waits up to one second for Room. Process death can still lose the last unsaved interval. Saved route state tracks autoplay. Session rebinding, focus/noisy handling, PiP state and background countdown were reviewed. Shortcuts and widgets resolve the latest target on tap.

Automatic decoder mode allows fallback. Added an independent libass render clock, track identity and Off memory, external subtitle removal, local SAF sidecars and PCM timing corrections. Adding a file or changing renderer can rebuffer. Actual sync, output routes and codec support need playback tests.

Scans preserve overrides and legacy keys, avoid timestamp guessing and sample at most 152 KiB per new file. Ambiguous names may remain standalone. Identical titles without distinguishing metadata, unsampled differences and unchanged size/time replacements cannot always be distinguished. Failed or partial scans defer missing-file cleanup. Non-seekable providers and temporary Open-with permissions can limit reopening.

## Phase 4 · Design

Rendered production Compose screens at 360 × 800 on a Robolectric API 36 host, including 200% font scale. Found broken labels and a misleading Up next badge on the current episode. Adjusted wrapping, contrast, scrolling, button targets, the hero height and title placement. Kept the black and amber palette, restrained press and progress animations and shared transitions. Refresh reduced-motion preference on return. Static checks cannot verify physical touch, PiP, transitions or 120 Hz pacing.

## Phase 5 · Performance and host QA

Moved library mapping and search off main, shared Home snapshots, removed redundant writes and made expanded folder rows lazy. Thumbnails update in batches. Widget images are downsampled, widget content observes revisions and shortcut updates are deduplicated. Reduced idle player polling and avoided repeated subtitle styling. Prefer readable file URIs over temporary external grants.

Both optional API 36 host tests passed. The real scanner and disk-backed Room indexed 1,000 small synthetic files without thumbnails in 2,508 ms. Tested concurrent progress/offset updates, close and reopen, rename, missing/return, manual edits and Up next. Inspected normal and 200% screens, controls over black, subtitle sheet, empty and missing-file screens. Refined tab contrast and title wrapping after inspection. No S25 cold-start time, scrolling frame data, 120 Hz, battery, memory or leak measurements. Watch History and launcher widgets were not rendered on Android.

## Phase 6 · Core playback, grouping and R8 hardening

Fixed `RenderersFactory.createSecondaryRenderer` delegation, clamped `AssRenderer` overlay clock near `t = 0`, reset software-decoding fallback per new video without double-prepare, restored natural video aspect ratio when cycling back from 16:9/4:3, removed pinch-zoom `pointerInput` key resets, guarded player `onDispose` across deep-link swaps, and synced Light-theme system bar icons.
Suspended `homeLibraryFlow` widget/shortcut observation during active playback (deferred 800 ms past cold start and skipped unchanged widget writes) and stopped idle position ticker wakeups while paused; broadened dedicated-folder gibberish grouping and regional/role external subtitle matching (`pt-BR`, `zh-Hans`, `default`, trailing track index) while keeping anti-merge and sequel guards.
Added explicit R8 keep rules and post-R8 DEX assertions for `MatroskaExtractor` reflection fields (`extractorOutput`, `subtitleSample`), `AssRenderer`, and serialization models; 28/28 JVM unit tests and `qa.LibraryHostTest` passed (no ADB phone/emulator available).

## Phase 7 · Player crash fix, full visual audit and cold-start polish

Caught and fixed a critical `NextRenderersFactory` + `AssRenderersFactory` crash (`DecoderManager.attach` threw `IllegalStateException` on `AssRenderer` count mismatch and on second renderer-set creation); removed `DecoderManager` in favor of direct `EXTENSION_RENDERER_MODE_ON` / `PREFER` and verified ASS startup, software fallback, live ASS toggle, and full release/reopen in `qa.LibraryHostTest`.
Removed per-episode `navigationBarsPadding` gap in `SeriesDetailScreen`, added adaptive Light/Dark collapsing top-bar tint and `Resume`/`Up next` pill badge, cleared hero placeholder icon overlap, equalized/stacked 200% Settings and Player Error buttons, enforced ≥48 dp touch targets, fixed `SpeedSheet`/`MorePlayerOptionsSheet` overflow & expansion, and moved cold-start WorkManager scheduling off the main thread.
Rendered and visually verified 31 Robolectric API 36 screenshots (Onboarding, Home, Library Series/Folders, Series Detail, Settings, Watch History, Player portrait/landscape HUD, Subtitle Tracks/Sync/Style, Speed/More sheets, Empty/Error states, and real Glance Large/Small widgets) at 100% and 200% font scale.

## Phase 8 · Final clean build and delivery

Clean build assembled `output/vela-debug.apk` (139.90 MB) and signed `output/vela-release.apk` (68.21 MB, APK Signature Scheme v2 verified); 28/28 JVM unit tests, both Robolectric API 36 host QA classes (31 rendered screens/widgets + 1,000-file Room/move/restore + `ExoPlayer`/`NextRenderersFactory`/`AssRenderersFactory` lifecycle), and debug/release Lint (0 errors, 27 warnings each) all passed.
`tools/check_release.py` verified 12 ARM64 16 KB-aligned native libs, 8 JNI descriptors, 5 post-R8 reflection/serializer symbols (`extractorOutput`, `subtitleSample`, `AssRenderer`, `TrackKey$$serializer`, `WidgetContinueState$$serializer`), and the matching ART Baseline Profile (2,433 profiled classes, 32,736 hot-method bytes).
No physical Galaxy S25 or hypervisor-backed emulator was connected via ADB, so all on-device hardware playback, gesture, audio-routing, Samsung My Files, widget-pinning, ART compilation, and cold-start timing checks remain NOT VERIFIED until run on the phone.





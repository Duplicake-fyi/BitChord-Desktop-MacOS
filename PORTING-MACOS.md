# BitChord Desktop — macOS arm64 port

This repository contains the macOS (Apple Silicon) port of BitChord Desktop Revived.
The desktop build now targets **macOS 13+ on arm64** only; the old Windows/Linux desktop
CI workflows were removed. Upstream licensing and notices remain GPL-3.0.

## What changed for macOS

- **Platform detection**: `DesktopPlatform.isMac` identifies macOS (`Mac`/`Darwin`).
- **Build & packaging** (`desktopApp/build.gradle.kts`):
  - host defaults to `macos`; native classifiers use `macosx-arm64`,
    JavaFX `mac-aarch64`, Skiko `macos_arm64`, and ONNX Runtime `osx-aarch64`;
  - `TargetFormat.Dmg`, bundle ID `com.music.bitchord.desktop`, app category
    `public.app-category.music`, minimum system version `13.0`;
  - icon `desktopApp/packaging/icons/AppIcon.icns` (transparent corners, generated from
    the dark app icon at 16–1024 px);
  - the Automix analyser (`libbitchord_analysis.dylib`) is built with CMake on macOS.
- **Paths** (`DesktopPaths`):
  - app data: `~/Library/Application Support/BitChord`
  - caches: `~/Library/Caches/BitChord`
  - logs/updater diagnostics: `~/Library/Application Support/BitChord/logs`
  - XDG and `%APPDATA%`/`%LOCALAPPDATA%` paths are never used on macOS.
- **Credentials**:
  - YouTube Music / Spotify / Discord / Last.fm / ListenBrainz / custom scrobble tokens
    and Drive refresh tokens are stored as user-only (`0600`) files inside a `0700`
    directory under `~/Library/Application Support/BitChord/credentials`;
  - Connected-device secrets use the existing AES-256-GCM + 0600 file store in
    `~/Library/Application Support/BitChord/connect-secrets`;
  - no Keychain integration is included (would require native Security.framework /
    Keychain bindings).
- **Window chrome**:
  - the main window uses AppKit's real traffic lights and native fullscreen; AWT client
    properties (`apple.awt.fullWindowContent`, `apple.awt.transparentTitleBar`,
    `apple.awt.windowTitleVisible=false`) extend the app content under the title bar so
    there is no separate opaque macOS title-bar strip;
  - the sidebar/header band reserves a 28 dp title-bar band and a 78 dp leading inset so
    the sidebar brand mark and collapse toggle align with the traffic lights;
  - setting **Use system title bar** in Settings restores the standard opaque title bar;
  - `Cmd+Q` quits; `Cmd+W` triggers the normal close flow; the green button / fullscreen
    mode uses Compose's native `WindowPlacement.Fullscreen` handling.
- **Shortcuts**: `Ctrl`-based app shortcuts use `Command` on macOS; key hints show
  `Cmd` / `Option`.
- **System appearance**: dark mode is read from `defaults read -g AppleInterfaceStyle`.
- **App icons**: Settings → Appearance → App icon offers Dark, Light and Red. All three
  icons share the same 1024 × 1024 canvas, rounded-square geometry and mark placement,
  with transparent corners (no white border) and matching 256 × 256 PNG exports.
- **Audio**:
  - playback uses Java Sound `SourceDataLine` (`DesktopAudioSink`) with 48/44.1 kHz
    format negotiation and device selection from Java Sound mixers;
  - Windows-only WASAPI Exclusive, ASIO and bit-perfect/lock-volume paths are hidden and
    disabled; output mode is forced to `SHARED`;
  - PulseAudio/WASAPI native sinks are not used on macOS.

## Disabled / stubbed on macOS

- **Updater**: automatic updates are disabled on macOS (`DesktopUpdateManager.service`
  is `null`). The app never invokes the Windows/Linux updater flow; users update by
  downloading a new DMG from GitHub Releases.
- **Windows audio modes**: WASAPI Exclusive, ASIO, bit-perfect DSP bypass and volume
  locking.
- **Linux/Windows desktop integrations**: MPRIS, StatusNotifierItem, Windows SMTC media
  controls (`DesktopWindowsMedia`), Windows taskbar thumbar buttons, Windows Mica
  backdrop and Windows DPAPI encryption.
- **Native macOS Now Playing / media-key integration**: the app has no native
  MediaPlayer/`MPNowPlayingInfoCenter` binding. Media keys work when macOS delivers the
  media key events to the focused window (handled by Compose key events); lock-screen /
  Control Center Now Playing metadata is not published. Global media-key handling
  without native code is not available.
- **Keychain**: credentials use the 0600-file store described above rather than
  macOS Keychain.
- **Browser cookie import**: only Linux/Windows browser profile paths are implemented;
  embedded JavaFX WebView sign-in is the primary path on macOS. The interactive
  external-browser sign-in helper is Windows-only and returns `null` on macOS.

## Known limitations

- The DMG is ad-hoc signed (`codesign --force --deep --sign -`) and not notarized.
  On first launch macOS Gatekeeper may require right-click → Open, or
  `xattr -dr com.apple.quarantine /Applications/BitChord.app`.
- macOS minimum deployment target is 13.0 (Apple Silicon only).
- Build-time Last.fm / module / Drive keys remain optional `local.properties` values;
  without them those optional features stay unavailable.

## Local build and package

Requirements: macOS 13+ on Apple Silicon, JDK 21 (Temurin recommended), CMake and Ninja.

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
./gradlew :shared:jvmTest :desktopRuntime:test "-Pbitchord.version=1.8.0"
./gradlew :desktopApp:test "-Pbitchord.version=1.8.0"
./gradlew :desktopApp:packageDmg "-Pbitchord.version=1.8.0"
```

The DMG is written under `desktopApp/build/compose/binaries/main/dmg/`.
The CI workflow `.github/workflows/macos.yml` runs on `macos-15`, runs the shared,
runtime and selected desktop tests, packages the DMG, ad-hoc signs the app, rebuilds
the DMG and uploads the artifact `BitChord-macOS-arm64`.

## CI

Only `.github/workflows/macos.yml` remains. It runs on pushes to `main` and
`workflow_dispatch`.

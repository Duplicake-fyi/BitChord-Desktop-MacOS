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
  - BitChord's own credentials never use Keychain directly; the login Keychain is only
    read (via `/usr/bin/security`) when importing cookies from Chrome-family browsers.
- **Window chrome**:
  - the main window uses AppKit's real traffic lights and native fullscreen; AWT client
    properties (`apple.awt.fullWindowContent`, `apple.awt.transparentTitleBar`,
    `apple.awt.windowTitleVisible=false`) extend the app content under the title bar so
    there is no separate opaque macOS title-bar strip;
  - the sidebar/header band reserves a 28 dp title-bar band and a 78 dp leading inset so
    the sidebar collapse toggle aligns with the traffic lights; the BitChord wordmark is
    omitted in windowed mode (it returns in fullscreen where native controls are hidden);
  - AWT window sizes are logical points on macOS (not multiplied by the Retina 2x
    transform), and stored bounds larger than their monitor fall back to the centred
    1220×780 default so a window cannot reopen screen-sized;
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
- **Native Now Playing and media keys** (`native/macos-media/BitChordMedia.m`,
  `DesktopMacMedia`):
  - Gradle compiles a small Objective-C JNI library (`libbitchord_media.dylib`) with
    `clang` and bundles it in the jar;
  - `MPNowPlayingInfoCenter` publishes title, artist, album, artwork, duration,
    elapsed time and playback state to Control Center, the menu bar Now Playing widget,
    lock screen and headset controls;
  - `MPRemoteCommandCenter` receives play, pause, toggle play/pause, next, previous,
    stop and scrub-to-position commands and routes them to the player;
  - the library is loaded lazily; if `clang` was unavailable at build time the app falls
    back to in-window Compose media-key handling only.
- **Browser-based sign-in**:
  - **Open in my browser** (macOS): opens YouTube Music in the default browser, polls
    installed browser profiles every 2 seconds for up to 5 minutes and saves the first
    signed-in session automatically — no cookie pasting;
  - macOS profile import supports Firefox, Zen, LibreWolf and Waterfox
    (`~/Library/Application Support/<browser>/Profiles/.../cookies.sqlite`), plus
    Chrome, Chromium, Edge, Brave, Vivaldi and Opera
    (`~/Library/Application Support/...` cookie databases decrypted with the browser's
    login-Keychain "Safe Storage" key, AES-128-CBC/PBKDF2 1003 iterations; macOS may ask
    once to allow `security` access);
  - **Sign in with Chrome/Edge/Brave/Firefox/Zen/...**: opens a separate browser window
    with a dedicated BitChord profile, waits for the window to close, then captures the
    YouTube Music session (Chromium via a short headless DevTools pass, Firefox-family
    directly from its profile database);
  - Spotify accounts can also use a separate browser window to capture `sp_dc`; the
    embedded JavaFX sign-in and manual token paste remain available as fallbacks;
  - Safari's `Cookies.binarycookies` is not imported (it normally requires Full Disk
    Access); use another browser or the in-app sign-in if Safari is your only browser.
- **Updater (check / download / open DMG)**:
  - `DesktopUpdateManager.service` is enabled on macOS; it checks the port repository's
    GitHub Releases API (`Duplicake-fyi/BitChord-Desktop-MacOS`), never the upstream
    Windows/Linux updater flow;
  - it matches releases newer than the running version that contain an uploaded
    `BitChord-<version>-macos-arm64.dmg` asset, verifies the published size and SHA-256
    digest, and caches the download under `~/Library/Caches/BitChord/updates`;
  - the dialog then offers **Open downloaded DMG** so Finder mounts the verified image
    and the listener drags BitChord to Applications; BitChord does not replace its own
    running `.app` bundle or silently relaunch itself;
  - automatic checks run at startup (throttled to every 6 hours), and Settings →
    About/Updates exposes manual checks, logs and the release page. The repository must
    be public for unauthenticated GitHub API/release access to work.

## Disabled / stubbed on macOS

- **Windows audio modes**: WASAPI Exclusive, ASIO, bit-perfect DSP bypass and volume
  locking.
- **Linux/Windows desktop integrations**: MPRIS, StatusNotifierItem, Windows SMTC media
  controls (`DesktopWindowsMedia`), Windows taskbar thumbar buttons, Windows Mica
  backdrop and Windows DPAPI encryption.
- **Automatic self-replacement on macOS**: the updater verifies and opens the DMG but
  leaves replacing `/Applications/BitChord.app` to Finder (no privileged helper or
  silent relaunch).
- **Keychain for BitChord's own credentials**: tokens use the 0600-file store described
  above rather than macOS Keychain (the login Keychain is only read when importing
  browser cookies).
- **Safari cookie import** and any browser without a readable cookie database.

## Known limitations

- The CI DMG is ad-hoc signed (`codesign --force --deep --sign -`) and not notarized.
  On first launch macOS Gatekeeper may require right-click → Open, or
  `xattr -dr com.apple.quarantine /Applications/BitChord.app`.
- The upstream repository is private until made public; GitHub Releases downloads and
  update checks on a private repository need authentication and will fail for normal
  users until it is public.
- macOS minimum deployment target is 13.0 (Apple Silicon only).
- Build-time Last.fm / module / Drive keys remain optional `local.properties` values;
  without them those optional features stay unavailable.

## Local build and package

Requirements: macOS 13+ on Apple Silicon, JDK 21 (Temurin recommended), CMake, Ninja
and the Xcode Command Line Tools (`clang` is used for the MediaPlayer bridge).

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

## Notarizing the DMG with Apple

Notarization requires a paid Apple Developer Program membership and a
**Developer ID Application** certificate (not an App Store distribution certificate).

1. In Xcode → Settings → Accounts (or developer.apple.com → Certificates, IDs &
   Profiles), create a **Developer ID Application** certificate for your Team ID and
   export it with its private key as a `.p12` file (set a password).
2. Create an app-specific password for your Apple ID (or an App Store Connect API key)
   for `notarytool`.
3. Sign the packaged app with the hardened runtime and the JVM entitlements in
   `desktopApp/packaging/macos-entitlements.plist`:

   ```bash
   APP=desktopApp/build/compose/binaries/main/app/BitChord.app
   codesign --force --deep --options runtime --timestamp \
     --entitlements desktopApp/packaging/macos-entitlements.plist \
     --sign "Developer ID Application: Your Name (TEAMID)" "$APP"
   codesign --verify --deep --strict --verbose=2 "$APP"
   ```

4. Build the DMG from that signed app (or take the CI DMG, mount it, replace the app
   with the signed one, and rebuild with `hdiutil create -volname BitChord -srcfolder
   stage -ov -format UDZO BitChord-1.8.0-macos-arm64.dmg`), then sign the DMG too:

   ```bash
   codesign --force --timestamp --sign "Developer ID Application: Your Name (TEAMID)" \
     BitChord-1.8.0-macos-arm64.dmg
   ```

5. Store notarization credentials once in the login Keychain:

   ```bash
   xcrun notarytool store-credentials bitchord-notary \
     --apple-id "you@example.com" --team-id "TEAMID" --password "app-specific-password"
   ```

   (Or use `--key AuthKey_XXXX.p8 --key-id KEYID --issuer ISSUER` for an API key.)

6. Submit and wait, then staple the ticket to the DMG (and app):

   ```bash
   xcrun notarytool submit BitChord-1.8.0-macos-arm64.dmg \
     --keychain-profile bitchord-notary --wait
   xcrun stapler staple BitChord-1.8.0-macos-arm64.dmg
   xcrun stapler validate BitChord-1.8.0-macos-arm64.dmg
   spctl --assess --type open --context context:primary-signature -v BitChord-1.8.0-macos-arm64.dmg
   ```

   If the app inside needs stapling too, mount it or staple the `.app` before creating
   the DMG (`xcrun stapler staple "$APP"`). A notarized DMG opens without the Gatekeeper
   right-click workaround.

For automated CI notarization, add the `.p12` (base64), its password, Apple ID/team ID
and app-specific password as GitHub Actions secrets and replace the ad-hoc signing
step in `.github/workflows/macos.yml` with the Developer ID sign/notarytool/stapler
steps above. Never commit the certificate, password or key.

## CI

Only `.github/workflows/macos.yml` remains. It runs on pushes to `main` and
`workflow_dispatch`.

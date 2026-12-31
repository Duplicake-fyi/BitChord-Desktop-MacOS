# BitChord Desktop — macOS arm64 port

This repository contains the macOS (Apple Silicon) port of BitChord Desktop Revived.
The desktop build now targets **macOS 13+ on arm64** only; the old Windows/Linux desktop
CI workflows were removed. Upstream licensing and notices remain GPL-3.0.

The port is updated to **upstream BitChord Desktop Revived v1.11.1**. Imported upstream
features include Home Speed Dial and category chips, collapsible Library section pages,
Queue Undo/selection, the redesigned Liquid Glass square PiP mini-player, Audio DSP
(`PeakLimiter`, `MixStyles`, `LoudnessProcessor`, sleep fade-out, 2-stem karaoke),
global/per-source Proxy and YouTube address-family controls, `ScrobbleOutbox`,
WebDAV/SMB network libraries, LocalGroups/OfflinePlaylists, download removal options,
inline playlist menus, 13 upstream icon variants plus the port's Red icon, new locales
(`fa`, `sv`, `zh-HK`, `zh-TW`), InnerTubeX 403-stall/fallback fixes, and the upstream
startup/rendering/RAM optimizations. Mac-specific window, Dock, media-key, updater and
sign-in behavior is preserved.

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
  - the sidebar/header band reads the real AppKit traffic-light leading edge and anchors
    the native traffic lights to a 22 dp vertical centre (44 dp band), so traffic lights,
    sidebar toggle, page headings and player pills share one aligned row with enough
    breathing room from the rounded window corner; the BitChord wordmark is omitted in
    windowed mode and returns in fullscreen; AppKit title-bar reads and anchoring are
    marshalled asynchronously to the main queue (with a timeout for the one-off metric
    read) so resize/fullscreen transitions cannot deadlock the AWT event thread when the
    expanded player exits fullscreen or is minimised; traffic-light anchoring is skipped
    in native fullscreen Spaces; AppKit's separate `NSToolbarFullScreenWindow` (the source of
    the white strip) is ordered out while fullscreen and the traffic lights are hidden, then
    restored on exit; the fullscreen window is also forced to the full display frame with
    dock/menu-bar auto-hide presentation options so it is true fullscreen without the menu bar;
  - the expanded player's top controls use a compact 30 dp glass pill inside the same band
    (instead of a taller second bar), and fullscreen keeps its normal padded chrome;
  - **Liquid Glass is enabled by default** on macOS (Compose refractive glass for sidebar,
    player, menus, dialogs and panels), and the packaged launcher is linked against macOS
    SDK 26.0 via `vtool` so macOS 26+ also shows the native Liquid Glass window chrome and
    larger traffic lights;
  - closing the red window button hides the window and keeps playback running in the Dock;
    clicking the Dock icon reopens it, while Cmd+Q / Quit exits;
  - choosing an app icon in Settings → Appearance immediately updates the Dock/app-switcher
    icon (`NSApplication.applicationIconImage`, loaded via `NSWorkspace.iconForFile:` from the
    bundle so IconServices renders the running and quit Dock tiles identically) as well as the
    window, tray/PiP icon; icon
    exports use the standard macOS 824/1024 grid margin so the Dock icon matches other apps'
    size; the selected icon is also written as a multi-size `Contents/Resources/BitChord.icns`
    inside the running `.app` bundle (legacy root `Icon`/FinderInfo overrides removed) and the
    bundle is re-signed ad-hoc, so Finder, Launchpad and the Dock keep it after quitting and
    relaunching; the shipped default ICNS is cached and restored when Dark is selected again;
  - clicking the expanded player's cover art toggles the lyrics panel (or returns from
    lyrics/queue to the main player);
  - Liquid Glass backdrop shaders render at 33% resolution with rounded-control refraction
    only (never applied to rectangular chrome), modest extra vibrancy, stronger specular
    rims and a subtle top sheen; the material keeps clear legibility over bright album art
    and only gently adapts opacity/highlight to the macOS Liquid Glass slider;
  - AWT window sizes are logical points on macOS (not multiplied by the Retina 2x
    transform), and stored bounds larger than their monitor fall back to the centred
    1220×780 default so a window cannot reopen screen-sized;
  - setting **Use system title bar** in Settings restores the standard opaque title bar;
  - `Cmd+Q` quits; `Cmd+W` triggers the normal close flow; the green button / fullscreen
    mode uses Compose's native `WindowPlacement.Fullscreen` handling.
- **Shortcuts**: `Ctrl`-based app shortcuts use `Command` on macOS; key hints show
  `Cmd` / `Option`.
- **System appearance**: dark mode is read from `defaults read -g AppleInterfaceStyle`;
  the accent colour comes from AppKit's `NSColor.controlAccentColor` (with an
  `AppleAccentColor` fallback), system accent following is on by default, and sidebar
  icons are contrast-corrected against the sidebar surface so bright accents and artist
  backdrops stay legible.
- **App icons**: Settings → Appearance → App icon offers fourteen variants. They share the
  same 1024 × 1024 canvas, rounded-square geometry and mark placement, with transparent
  corners (no white border) and matching 256 × 256 PNG exports. Welcome onboarding is keyed
  to the stable install path (plus a migration check for legacy v2 markers), so replacing
  the app during an update does not show the welcome/account-connect screen again.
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
- **Sign-in**: YouTube Music and Spotify sign in only inside BitChord's own embedded JavaFX
  sign-in window (the same WebKit view used for BotGuard). If the embedded sign-in is
  blocked, the only fallback is manually pasting the `Cookie` header (YouTube Music) or
  `sp_dc` value (Spotify). BitChord no longer scans, decrypts, imports, launches or
  monitors other browsers, and no longer runs a headless Chromium Spotify token fallback.
- **Automatic update checks with one-click install + Relaunch**:
  - `DesktopUpdateManager.service` is enabled on macOS; it checks the port repository's
    GitHub Releases API (`futura-technologies/BitChord-Desktop-MacOS`), never the upstream
    Windows/Linux updater flow;
  - it matches releases newer than the running version that contain an uploaded
    `BitChord-<version>-macos-arm64.dmg` asset, verifies the published size and SHA-256
    digest, and caches the download under `~/Library/Caches/BitChord/updates`;
  - automatic checks are on by default and run at startup, when re-enabled, and every
    six hours while BitChord stays open. They only show the update popup; nothing is
    downloaded or installed until the user clicks **Update now**;
  - **Update now** downloads, verifies and prepares the bundled `macos-update.sh` helper
    while BitChord keeps running (a single action button and a simple progress/cancel
    state; failed staging keeps the verified download for retry). When preparation
    finishes the button changes to **Relaunch**; clicking it saves and exits BitChord so the helper waits for exit,
    mounts the DMG read-only at a private mountpoint, verifies bundle
    identifier/executable/version, copies the single `.app` beside the installed bundle,
    swaps atomically with a rollback copy, relaunches the new bundle through Launch
    Services (`/usr/bin/open`) with a readiness token, and removes the backup only after
    the updated window acknowledges startup. Any verification or mount failure leaves the
    installed app untouched; a missing acknowledgment keeps the backup and logs
    `gui-confirmation-pending`;
  - incompatible or non-writable installations fall back to the dialog with the verified
    DMG. Settings → About/Updates exposes the toggle, manual checks, logs and the release
    page. The repository must be public for unauthenticated GitHub API/release access.

## Disabled / stubbed on macOS

- **Windows audio modes**: WASAPI Exclusive, ASIO, bit-perfect DSP bypass and volume
  locking.
- **Linux/Windows desktop integrations**: MPRIS, StatusNotifierItem, Windows SMTC media
  controls (`DesktopWindowsMedia`), Windows taskbar thumbar buttons, Windows Mica
  backdrop and Windows DPAPI encryption.
- **Keychain for BitChord's own credentials**: tokens use the 0600-file store described
  above rather than macOS Keychain (the login Keychain is only read when importing
  browser cookies).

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
The CI workflow `.github/workflows/macos.yml` runs on `macos-26`, runs the shared,
runtime and selected desktop tests, packages the DMG, ad-hoc signs the app, rebuilds
the DMG and uploads the artifact `BitChord-macOS-arm64`.

## Liquid Glass notes

macOS 26+ (Tahoe) only enables the new window appearance and large Liquid Glass traffic
lights for apps whose launcher Mach-O is linked against the macOS 26 SDK
(`LC_BUILD_VERSION` SDK >= 26.0). The JDK 21 jpackage launcher stub is linked against an
older SDK (14.2 for Temurin), so this project patches the packaged launcher to macOS
`minos 13.0 / sdk 26.0` with `/usr/bin/vtool` in Gradle's `createDistributable` hook and
again before signing in CI. This keeps macOS 13 compatibility while opting into Liquid
Glass chrome on macOS 26+. Runtime AppKit measurement then aligns the Compose title-band
to the actual traffic-light geometry. Compose's own Liquid Glass surfaces are enabled by
default on macOS (still user-toggleable in Settings → Appearance). Rounded controls use
gentle refraction and rim highlights; rectangular chrome (sidebar, top bars, side panels)
uses a clearer tint with a subtle top sheen but no lens effect, so bright album artwork
cannot smear or wash out the UI. Opacity and highlight strength adapt moderately to
macOS's Liquid Glass tint setting, and Reduce Transparency restores solid surfaces.

Other options researched if a deeper native window migration is ever wanted: Nucleus 3
(`nucleusApplication`/`DecoratedWindow`, Tao backend), `compose-window-chrome`, VAqua 14,
or JavaFX 27 `StageStyle.EXTENDED` + `HeaderBar`.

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

# BitChord Desktop for macOS (Apple Silicon)

BitChord Desktop for macOS is an unofficial port of [BitChord Desktop Revived](https://github.com/Bntagaaa/BitChord-Desktop-Revived) to macOS 13+ on Apple Silicon. It is a YouTube Music desktop client with a Liquid Glass interface, synced lyrics, queue control and offline downloads.

[![Latest release](https://img.shields.io/github/v/release/futura-technologies/BitChord-Desktop-MacOS?style=for-the-badge&labelColor=0d1117)](https://github.com/futura-technologies/BitChord-Desktop-MacOS/releases)
[![Downloads](https://img.shields.io/github/downloads/futura-technologies/BitChord-Desktop-MacOS/total?style=for-the-badge&labelColor=0d1117)](https://github.com/futura-technologies/BitChord-Desktop-MacOS/releases)
[![License](https://img.shields.io/badge/license-GPLv3-blue?style=for-the-badge&labelColor=0d1117)](LICENSE)

<img width="1920" height="1080" alt="BitChord Desktop for macOS screenshot — YouTube Music desktop client with Liquid Glass interface" src="https://github.com/user-attachments/assets/24ecc1e7-9a61-4199-81e4-cee8422c1081" />

> [!IMPORTANT]
> **This is not the original BitChord Desktop Revived project.** This repository is an unofficial macOS port by [Duplicake-fyi](https://github.com/Duplicake-fyi). The upstream project is actively developed by Bntagaaa at [github.com/Bntagaaa/BitChord-Desktop-Revived](https://github.com/Bntagaaa/BitChord-Desktop-Revived); go there for Windows and Linux builds, Android, upstream features and official releases. This port was created with AI assistance (DeepSeek) from the upstream source code and has no human-written code. See [PORTING-MACOS.md](PORTING-MACOS.md) for details and limitations.

## Download BitChord for macOS

Download the latest macOS arm64 DMG from the [Releases page](https://github.com/futura-technologies/BitChord-Desktop-MacOS/releases).

The build is ad-hoc signed and not notarized. On first launch, right-click the app and choose **Open** if Gatekeeper blocks it, or run:

```bash
xattr -dr com.apple.quarantine /Applications/BitChord.app
```

## Features

- YouTube Music streaming with search, library, playlists, queue and local files.
- Liquid Glass interface with light and dark themes, animated artwork, fullscreen layouts and a floating mini-player.
- Synchronized lyrics with word-level animation, translation and romanization.
- Offline downloads with artwork caching and offline playlists.
- Equalizer, gapless playback, crossfade and AutoMix transitions.
- BitChord Replay listening statistics, Discord Rich Presence, ListenBrainz scrobbling, Spotify import and Google Drive backup.
- Cross Control with [BitChord Android Connect](https://github.com/Bntagaaa/BitChord-Android-Connect/releases), plus native macOS media keys and Dock behavior.

Windows and Linux targets are not maintained in this port. Android builds live in the upstream [BitChord Android Connect releases](https://github.com/Bntagaaa/BitChord-Android-Connect/releases).

## Build from source on macOS

Requirements: macOS 13+ on Apple Silicon, Java 21 (Temurin recommended), CMake, Ninja and Git.

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
./gradlew :desktopApp:run "-Pbitchord.version=1.11.2"
```

Package a DMG with `./gradlew :desktopApp:packageDmg "-Pbitchord.version=1.11.2"`. Full local build and signing steps are in [PORTING-MACOS.md](PORTING-MACOS.md).

## FAQ

**Is BitChord Desktop available for Intel Macs?**
No. This port targets Apple Silicon (arm64) on macOS 13 or newer only.

**Is there a Windows or Linux version?**
Yes, from the upstream [BitChord Desktop Revived releases](https://github.com/Bntagaaa/BitChord-Desktop-Revived/releases). This repository only maintains the macOS port.

**Why does macOS block the app or say it cannot be opened?**
The build is ad-hoc signed and not notarized. Right-click the app and choose **Open**, or run the `xattr` command above to remove the quarantine flag.

**Where should I report a bug?**
Open an issue here for macOS port problems; report upstream bugs to BitChord Desktop Revived.

## Credits and license

BitChord Desktop for macOS is distributed under the [GNU General Public License v3.0](LICENSE), matching the upstream project. Original copyright notices and license terms remain in effect.

- [BitChord](https://github.com/kushagrasinghx/BitChord) by [@kushagrasinghx](https://github.com/kushagrasinghx) is the original open-source project that provides the core playback engine and app architecture.
- [BitChord Desktop Revived](https://github.com/Bntagaaa/BitChord-Desktop-Revived) by Bntagaaa is the upstream desktop project this port is based on.
- [BitChord-PC-Continued](https://github.com/jackychan4891/BitChord-PC-Continued) by [@jackychan4891](https://github.com/jackychan4891) contributed Apple Music artist-motion and playback code adapted upstream.

Ported and maintained by [Duplicake-fyi](https://github.com/Duplicake-fyi).

## Disclaimer

BitChord is an independent, community-driven third-party client. It is not associated with Google LLC, YouTube Music, Deezer, Telegram or their parent companies. It does not host, upload or store copyrighted music; it streams from public or user-authenticated APIs. Usage is at your own risk and must comply with your local copyright laws and YouTube Terms of Service. See [CONTRIBUTING.md](CONTRIBUTING.md) for how to contribute.

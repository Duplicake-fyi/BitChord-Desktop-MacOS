# Contributing to BitChord

Thank you for contributing to BitChord. Follow these guidelines to ensure an efficient development and review process.

## Proposing Contributions
- Substantial features, refactors, or UI redesigns should normally be discussed before implementation. Open an issue on GitHub to outline your proposal.
- Straightforward bug fixes, documentation improvements, or minor corrections can be submitted directly as a Pull Request.

## Branch and Pull Request Workflow
Always check the repository for the current active version or development branch before starting work.

Base new work on `main` unless a maintainer asks for another branch. Keep pull requests focused on the macOS port; upstream Windows/Linux/Android features belong in [BitChord Desktop Revived](https://github.com/Bntagaaa/BitChord-Desktop-Revived).

When contributing:
- Fork the repository and create a descriptive branch (e.g., `fix/streaming-buffer`, `docs/translation-guide`).
- Keep pull requests focused on a single change or bug fix. Avoid mixing unrelated refactors, cosmetic tweaks, or mass reformatting with functional changes.
- Keep your branch reasonably synchronized with the target base branch.
- Provide a clear PR description explaining what was changed and why.
- Include relevant testing and validation details with your PR.
- Address review feedback promptly and keep discussions focused on technical merits.

## Development Setup
The macOS port targets **macOS 13+ on Apple Silicon (arm64)** and requires:
- **JDK**: Java 21 (Eclipse Temurin 21 recommended).
- **Build tools**: CMake, Ninja and Git (native Automix library and packaging).
- **Optional**: Android SDK and Go 1.22+ only if working on the shared Android module or the party `backend/`.

## Build and Test Commands
Run Gradle commands from the repository root with `JAVA_HOME` set to JDK 21.

Run the desktop app:
```bash
./gradlew :desktopApp:run "-Pbitchord.version=1.11.2"
```

Run unit tests:
```bash
./gradlew :shared:jvmTest :desktopRuntime:test :desktopApp:test "-Pbitchord.version=1.11.2"
```

Package a DMG:
```bash
./gradlew :desktopApp:packageDmg "-Pbitchord.version=1.11.2"
```

## Code Quality
- Follow idiomatic Kotlin and Jetpack Compose conventions.
- Maintain the project's existing architecture and separation of concerns (UI, domain logic, playback services, and data repositories).
- Write unit tests for new logic, fixes, and edge cases.
- Contributors should run relevant tests, must not introduce new failures, and should document known pre-existing failures when applicable.
- Keep diffs focused and minimal. Avoid unnecessary third-party dependencies.

## Audio Changes and Telemetry
For audio changes: application telemetry must not be presented as proof of physical hardware behavior unless that hardware behavior was actually verified.

Distinguish clearly between source metadata, decoder format, internal DSP format, AudioTrack output, AudioFlinger/HAL state, advertised device capability, and external physical endpoint behavior.

## Review Process
All pull requests require review and approval by repository maintainers before merging. Maintainers review changes for correctness, architecture fit, and maintainability.

## Dependencies and Licensing
BitChord is licensed under the **GNU General Public License v3.0 (GPLv3)**.

All contributed code and dependencies must be strictly compatible with GPLv3. Avoid introducing external dependencies unless strictly necessary; any new dependency must be evaluated for necessity, binary size, and license compliance.

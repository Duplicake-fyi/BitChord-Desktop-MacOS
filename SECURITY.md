# Security Policy

## Reporting a vulnerability

Please do not open a public issue for security vulnerabilities.

Report them privately through [GitHub private vulnerability reporting](https://github.com/futura-technologies/BitChord-Desktop-MacOS/security/advisories/new). Include a description of the issue, steps to reproduce, affected versions and any relevant logs. You can expect an initial response within 7 days.

If private vulnerability reporting is unavailable, contact the maintainer [@Duplicake-fyi](https://github.com/Duplicake-fyi) directly on GitHub.

## Scope

This repository covers the macOS port of BitChord Desktop. Vulnerabilities in the upstream [BitChord Desktop Revived](https://github.com/Bntagaaa/BitChord-Desktop-Revived) project should also be reported to its maintainers.

Credentials are stored as user-only (`0600`) files under `~/Library/Application Support/BitChord/`; see [PORTING-MACOS.md](PORTING-MACOS.md) for details.

# Contributing to BookedOS

Thank you for helping. BookedOS is maintained by a small team, so clear, focused changes get reviewed fastest.

## Before you start

- **Bugs:** open an issue with the device, the BookedOS build (Settings > About BookedOS Device), what you did, what you
  expected and what happened. Photos of the screen help: e-ink problems often do not show in screenshots.
- **Features:** open an issue first so we can agree on the approach before you write code.
- **Security problems:** do not open an issue. See SECURITY.md.

## Pull requests

1. Fork the repository and make a branch from `main`.
2. Keep one change per pull request. Explain what it changes and how you tested it on a device.
3. Run the tests for what you touched (each app: `./gradlew test`; the display engine: `sh
   tools/epdbridge/cleanbuild/test/run.sh`; Python tools: `python3 -m unittest`).
4. New source files start with `SPDX-License-Identifier: AGPL-3.0-only` in a comment.
5. Do not add third-party code, fonts, data or images without naming their source and licence in the pull request.

## Contributor Licence Agreement

Before your first pull request can be merged, you sign the BookedOS Contributor Licence Agreement (CLA.md). A bot
asks you on the pull request; it takes one click. You keep the copyright in your work. The agreement lets the
project offer BookedOS under other licences as well as the AGPL, while every accepted contribution stays available
as free software.

## Code of conduct

Everyone taking part follows CODE_OF_CONDUCT.md.

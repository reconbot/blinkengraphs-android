# 8. CI and releases

**Status:** accepted

The same shape as the other apps (win ADR 0051, ios ADR 0011 and 0028).

- **A pull request** runs the vectors, tests, lint and a minified release build in one Linux job, since Gradle shares the work between them. Screenshots only with the `screenshots` label. Docs-only changes run nothing.
- **Actions** are pinned by commit. The JDK and the Android SDK are the runner's own.
- **Releases** are release-please's, each with an APK and a zip of screenshots ([ADR 0007](0007-screenshots-without-an-emulator.md)). Every other push to `main` replaces the rolling `main-latest` prerelease.
- **The signing key is out of reach of repo code.** One job builds the APK unsigned and holds no secrets. The next signs it with `apksigner`, checks out nothing, and reads the key from the `publish` environment. Android refuses an update signed by another key, so losing it means every person has to uninstall first (`docs/signing.md`).
- **Without a key** the APK is published as `blinkengraphs-unsigned.apk`, which Android won't install as it is.
- `versionCode` comes from the version, 1.2.3 as 1002003, so it rises with each release.

# blinkengraphs for Android

Native Kotlin and Jetpack Compose, for phones and tablets. Scope is in `README.md`: network diagnosis only, the same four views as the iPhone app (reconbot/blinkengraphs-ios), which is the reference for a question the spec doesn't answer.

The spec repo, reconbot/blinkengraphs, is the authority. `spec/` is a submodule on a release tag, and CI runs its vectors:
- `CONTEXT.md`: vocabulary. Use its terms in code and UI.
- `rules/`, `vectors/`: an implementation conforms when every vector passes, except those an ADR here skips by name (`answer`, ADR 0003).
- `defaults.json`, `check-up.json`, `lookups/`, `tokens/`, `brand/icon.svg`: read or packaged at build time. Nothing here copies them.

| Module | Holds | Tested |
|---|---|---|
| `core/` | The spec's rules: Probes, stats, History, Verdict, target, Path, Hop Trace, Themes, report. No Android | spec vectors, any JVM |
| `lookups/` | What domain, email and service replies mean. No Android, no sockets | spec vectors, any JVM |
| `app/` | Sockets (`net/`), `Engine`, the stores, and the screens (`ui/`) | Robolectric, any JVM |

All that `lookups/` and `net/` read is a stranger's: bound its size and its time, match it only with RE2/J (ADR 0005), and draw its text through `printable` or `tidy`.

Local checks: `./gradlew :core:test :lookups:test :app:testDebugUnitTest :app:lintDebug`. Warnings are errors. `./gradlew :app:recordRoborazziDebug` draws every screen to `app/build/screenshots`; look at them after a change to `ui/`. They need JDK 21 and an Android SDK at `ANDROID_HOME`. How to try the sockets on a real Android kernel without a phone: `docs/emulator.md`.

A new default host, stored value or permission must be in `PRIVACY.md`.

Changes that touch more than one repo follow the spec's `docs/sync.md`: when the spec releases, bump `spec/` in a PR. A rule this app needs but the spec lacks is a spec PR first, with its vectors, unless it is a departure for Android's normal use ([spec ADR 0002](https://github.com/reconbot/blinkengraphs/blob/main/docs/adr/0002-platforms-may-depart-for-their-normal-use.md)): then it is an ADR here naming the rule it replaces.

Project memory lives in the repo: decisions `docs/adr/`. Record learnings there.

Skills (`mattpocock-skills`): `domain-modeling` when a term or decision changes, `codebase-design` when shaping a module interface, `tdd` for features and fixes, `writing-for-agents` for any doc or CLAUDE.md edit.

Comments carry only what code can't: the why, the platform gotcha, the source URL. Prose earns each sentence.

Commits follow Conventional Commits; release-please cuts releases from them and writes `version.txt`, which the app's version comes from. Commits, PRs and comments stay free of session links and personal or employer details; the repo is public.

Never force-push `main` once the repo has a release.

A PR that changes what the app draws gets the `screenshots` label; CI renders a PR only then (ADR 0008). Batch commits into one push: each push builds.

Release PRs (release-please) merge only after the owner has reviewed them and said so. Feature PRs merge when tests pass. Submitting the app to any store or review needs the owner's own yes each time.

# 6. Measures only while open, and keeps results in memory

**Status:** accepted

As the iPhone app ([its ADR 0004](https://github.com/reconbot/blinkengraphs-ios/blob/main/docs/adr/0004-foreground-only.md)): the app is opened with a question. No foreground service, notification or widget, so Android asks the person nothing for those.

- Measuring stops in `onStop` and starts again in `onStart`, with the spec's settle.
- Settings, the target and up to eight recent ones are kept in preferences, left out of backups and device transfers.
- `crash.txt` keeps the last crash's stack trace, because Android's own [exit reasons](https://developer.android.com/reference/android/app/ApplicationExitInfo) say that an app crashed and not where. Both leave the device only in a report the person shares.

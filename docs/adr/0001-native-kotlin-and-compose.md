# 1. Native Kotlin, with its own copy of the rules

**Status:** accepted

Every platform is native and shares the spec, not code ([spec, why](https://github.com/reconbot/blinkengraphs/blob/main/docs/cross-platform.md)). The two shared implementations don't fit here:

- **blinkengraphs-kit (Swift):** Swift on Android would put a second runtime and a JNI layer around code whose hard parts, sockets and screens, are Android's anyway.
- **blinkengraphs-rs (Rust):** it has the rules, but not the target rules or the lookups, and it would need a build per processor type and a JNI layer.

So `core/` and `lookups/` are plain Kotlin modules with no Android in them, held to the spec by its vectors. Screens are Jetpack Compose with Foundation parts; Material supplies the switch, the dialogs and the ripple, since colors, corners and type come from the spec's Themes.

- **Application ID `net.rbrtr.blinkengraphs`,** as the iPhone app's. A store fixes it at the first upload. The code's packages are `app.blinkengraphs`.
- **Phones and tablets first.** Android TV would need the TV's Answer screen (spec `rules/plain-words.md`) and remote-control focus.

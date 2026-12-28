# 7. Screenshots are drawn on the JVM

**Status:** accepted

CI draws every screen with [Robolectric](https://robolectric.org)'s native graphics and [Roborazzi](https://github.com/takahirom/roborazzi), from demo data put through the real rules (`Demo.kt`). It takes under a minute on a Linux runner, where an emulator takes several to start.

- A plain test run draws them too, so a screen that throws fails CI. Nothing compares pixels: a font or library bump would fail it for no reason a person sees. People look at them on the pull request.
- They can't show what Android itself draws: the status bar, the keyboard, a permission request.
- They don't prove the app starts. `AppTest` makes the live model for that, after the first emulator run crashed at launch where every screenshot had passed.

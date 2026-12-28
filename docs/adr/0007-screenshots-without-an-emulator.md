# 7. Screenshots are drawn on the JVM

**Status:** accepted

CI draws every screen with [Robolectric](https://robolectric.org)'s native graphics and [Roborazzi](https://github.com/takahirom/roborazzi), from demo data put through the real rules (`Demo.kt`). It takes under a minute on a Linux runner, where an emulator takes several to start.

- A plain test run draws them too, so a screen that throws fails CI. Nothing compares pixels: a font or library bump would fail it for no reason a person sees. People look at them on the pull request.
- They can't show what Android itself draws: the status bar, the keyboard, a permission request.
- They don't prove the app starts. `AppTest` makes the live model for that, after the first emulator run crashed at launch where every screenshot had passed.
- **Pictures stay out of a clone.** A clone downloads every branch, and in the other apps one that kept every render had grown to hundreds of megabytes.
  - **A pull request's** go to `screenshots-pr-<number>`, one commit that each render replaces, and a comment shows them. `clean-screenshots.yml` deletes the branch a day after the pull request closes, merged or not, and the comment's pictures break.
  - **`main`'s** are a workflow artifact, kept 30 days.
  - **A release** carries them all in `blinkengraphs-<version>-screenshots.zip`, from its nearest rendered ancestor. Its notes show none.
  - **The README's** are the files in `docs/screenshots/`. `readme-screenshots.yml` puts `main`'s newest on the release pull request, so they change with each release. The spec's README shows some of them too.

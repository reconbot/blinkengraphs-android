# 12. A crash report can be read

**Status:** accepted

- **Each release carries `blinkengraphs-mapping.txt.gz`**, R8's list of what it renamed. A stack trace in a report is in those short names, and only the same build's list turns it back. Prereleases don't carry it.

  ```bash
  gunzip blinkengraphs-mapping.txt.gz
  $ANDROID_HOME/cmdline-tools/latest/bin/retrace blinkengraphs-mapping.txt trace.txt
  ```

- **The report says when Android ended the app for its memory while it was on screen.** One ended out of sight is left out, because that is how Android works. Some devices [can't say that memory was why](https://developer.android.com/reference/android/app/ActivityManager#isLowMemoryKillReportSupported()): there, being killed while on screen is told as that.

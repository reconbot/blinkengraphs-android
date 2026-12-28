# The signing key

Android installs only signed apps, and updates one only with an APK signed by the same key. Keep a copy of the key and its password somewhere safe: if it is lost, everyone has to uninstall before they can update.

1. Make the key, with any JDK's `keytool`. It asks for a password; the names it asks for can stay empty.

   ```bash
   keytool -genkeypair -keystore blinkengraphs.jks -alias blinkengraphs -keyalg RSA -keysize 4096 -validity 10000
   ```

2. In the repository's [Settings → Environments](https://github.com/reconbot/blinkengraphs-android/settings/environments), open `publish` (make it if it isn't there) and limit its deployment branches to `main`.
3. Add two secrets to that environment:
   - `ANDROID_KEYSTORE_BASE64`: the output of `base64 -w0 blinkengraphs.jks`
   - `ANDROID_KEYSTORE_PASSWORD`: the password

The next push to `main` publishes a signed `blinkengraphs.apk`.

If the app goes to Google Play, [Play App Signing](https://support.google.com/googleplay/android-developer/answer/9842756) holds the key that signs what Play delivers. Give it this same key when setting it up, or copies from GitHub and from Play can't update each other.

# Trying it without a phone

An emulator shows what the tests can't: that the app starts, and what Android's kernel answers. On a machine with `/dev/kvm` or on a Mac, Android Studio's device manager is enough. This is for a Linux container without either, where the processor is emulated too and every step takes a minute.

```bash
sdkmanager "emulator" "platform-tools" "system-images;android-31;default;x86_64"
echo no | avdmanager create avd -n t -k "system-images;android-31;default;x86_64"
ANDROID_I_WANT_MY_TCG=yes emulator -avd t -accel off -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect &
adb wait-for-device && adb root
adb shell cmd wifi connect-network AndroidWifi open
```

- Install the release build signed with the debug key. The debug build is several times slower.
- If the app says there is no network, the emulated Wi-Fi may have come up without routes: compare `ip route show table wlan0`, and add `10.0.2.0/24 dev wlan0` and `default via 10.0.2.2 dev wlan0` to that table.
- `10.0.2.2` is the machine the emulator runs on, and answers ping. The emulator's network doesn't forward pings with a small TTL, so for a Hop Trace put routers inside Android with network namespaces: `ip netns add r1`, a `veth` pair into it, a second namespace behind it, `ip_forward` on, and a route to them in table `wlan0`.

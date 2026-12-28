# 4. The local network permission is asked for when a check needs it

**Status:** accepted

From Android 17, an app that targets it reaches the local network only with [`ACCESS_LOCAL_NETWORK`](https://developer.android.com/privacy-and-security/local-network-permission), a permission the person grants. Without it, packets to the router go missing, which reads as a Wi-Fi fault.

- A check of a private address that fails without the permission is `denied`, never loss (spec `rules/probe.md`). The Verdict then judges by the hosts past the router.
- The app asks from a button beside the checks that need it, not at launch, so the question comes with its reason.
- Below Android 17 the permission doesn't exist, and nothing is asked.
- Not yet seen on an Android 17 device.

The Wi-Fi network's name needs precise location, which is asked for only from "Show the network's name". The app never reads the location.

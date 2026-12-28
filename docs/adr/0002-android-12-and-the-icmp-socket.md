# 2. Android 12 or later, for the Hop Trace

**Status:** accepted

Android gives any app an unprivileged ICMP datagram socket (`net.ipv4.ping_group_range` covers every group). Ping needs nothing more. A Hop Trace also needs each router's "time exceeded", which Linux puts on the socket's error queue ([ip(7)](https://man7.org/linux/man-pages/man7/ip.7.html), `IP_RECVERR`), readable only with `recvmsg(MSG_ERRQUEUE)`. [`Os.recvmsg`](https://developer.android.com/reference/android/system/Os#recvmsg(java.io.FileDescriptor,%20android.system.StructMsghdr,%20int)) came with API 31.

So the app needs Android 12 and has no native code. Supporting older versions would take a C library per processor type for this one call.

- One socket sends every TTL of a sweep. An error queued for one packet is reported by the next `sendto`, which then sends nothing, so a send is tried again.
- `StructMsghdr` returns the control message without its type; its layout, `sock_extended_err` and the router's address after it, is checked by origin and length.
- Seen working on Android 12's kernel across two routers in the emulator, IPv4 only (`docs/emulator.md`).

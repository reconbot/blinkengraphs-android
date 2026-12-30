<p align="center"><img src="https://raw.githubusercontent.com/reconbot/blinkengraphs/main/brand/icon.svg" width="96" height="96" alt="blinkengraphs icon: three bars in blue, green and light blue"></p>

<h1 align="center">blinkengraphs for Android</h1>

<p align="center"><strong>Is it your Wi-Fi, your internet provider, or the site you're trying to reach?</strong></p>

<p align="center"><a href="https://github.com/reconbot/blinkengraphs-android/releases">Download</a> · <a href="#install">Install</a> · <a href="PRIVACY.md">Privacy</a> · <a href="https://github.com/reconbot/blinkengraphs#download">Other platforms</a></p>

Type a site or an address, or leave it on Cloudflare. blinkengraphs checks it every second, checks your router and provider beside it, and says in plain words where the connection is failing.

The same box looks up the site's domain and email: the companies that run its website, address, DNS and mail, what the website was made with, registration, name servers, DNS records with every TXT record, hostnames that public certificates name, SPF, DMARC, DKIM, the brand logo (BIMI) and its certificate, and whether its mail servers answer. **Services** tries common ports and names the software behind the open ones.

<p align="center">
  <img align="top" src="docs/screenshots/isp-loss-top.png" width="230" alt="A provider losing packets, with the path from the phone to Cloudflare colored by loss">
  &nbsp;
  <img align="top" src="docs/screenshots/captive.png" width="230" alt="This network wants you to sign in, with a Sign in button">
  &nbsp;
  <img align="top" src="docs/screenshots/services.png" width="230" alt="Services found on a host, with the software behind each port">
</p>

<p align="center"><sub>Left to right: a fault at the internet provider, Wi-Fi waiting for a sign-in, and what runs on a server.</sub></p>

Inspired by [gping](https://github.com/orf/gping) and [mtr](https://www.bitwizard.nl/mtr/).

## Install

It needs Android 12 or later, on a phone or tablet. It isn't on Google Play.

1. On the device, download `blinkengraphs.apk` from the [releases](https://github.com/reconbot/blinkengraphs-android/releases). The newest prerelease there carries the newest build.
2. Open it, and let your browser install apps when Android asks.

A file named `blinkengraphs-unsigned.apk` is a build made without the signing key, which Android refuses to install; [build it yourself](#building) instead.

On Android 17 or later, allow access to devices on your local network when the app asks, so it can check your router.

## What it shows

- **Target:** any host name, address, `host:port` or pasted link, in the box at the top. Recent targets, Cloudflare, Google and your router are one tap away, and so are a subdomain's own domain and the hostnames the lookups find.
- **Verdict:** names the fault, following the [spec's rules](https://github.com/reconbot/blinkengraphs/blob/main/rules/verdict.md): your router or Wi-Fi, your provider, somewhere on the way to the internet when your router ignores ping, IPv4 or IPv6 broken, DNS, blocked ping, a VPN, a sign-in page, or no network at all. When your network is fine and the target isn't, it says so. Tap it for every step it checked, in order, and what each one read.
- **Path:** your device, your router, your provider by name and the target, each with its latency and loss.
- **Checks:** ping and HTTPS over IPv4 and IPv6, DNS, and a TCP port if you give one, on one graph of the last minute that scrolls back through 15.
- **Hop Trace:** mtr-style, to the target, with router names and a latency graph per hop.
- **Public Address:** Wi-Fi or cellular, your provider, and the IPv4 and IPv6 addresses the internet sees.
- **Speed:** a test on a button, up to 200 MB down and 100 MB up.
- **Domain and Email:** who runs the site, its registration and public contacts, certificate, name servers and records, and whether its mail is set up to arrive and hard to forge.
- **Services:** a button tries 40 common ports on the target and names what answers.
- **Advanced:** which connection to use (automatic, Wi-Fi or cellular), how often to check, the IP version, and which checks run.
- **Themes:** blinkengraphs and eleven others, for light and for dark, or your own Theme file.
- **Reports:** Settings → Debug shares one plain-text report for a bug: what was measured, what each view shows, and every lookup with its reply ([ADR 0010](docs/adr/0010-the-report-holds-every-lookup.md)). If you choose, addresses and names are hidden and replies left out.

| | | |
|---|---|---|
| <img src="docs/screenshots/phone.png" width="220" alt="All clear on Wi-Fi"><br>All clear on Wi-Fi | <img src="docs/screenshots/offline.png" width="220" alt="Offline"><br>Offline | <img src="docs/screenshots/settings.png" width="220" alt="Settings"><br>Settings |

Screenshots are rendered by CI from demo data on every change to `main`.

## Limits

- Measures only while the app is open: no widget or notification ([ADR 0006](docs/adr/0006-foreground-only-and-kept-in-memory.md)). Results are gone when the app closes.
- HTTPS needs a certificate Android trusts. A router or NAS that signs its own reads "no answer yet"; check it with `http://` or a TCP port.
- No Android TV yet, and no system-wide CPU or memory, which Android doesn't show to apps.

## Network traffic

Besides your target, the app contacts only these hosts. The Diagnostics and Public Address ones come from the spec's [`defaults.json`](https://github.com/reconbot/blinkengraphs/blob/main/defaults.json), and the ones that show whether the internet works from its [`check-up.json`](https://github.com/reconbot/blinkengraphs/blob/main/check-up.json):

| Host | Why |
|---|---|
| `one.one.one.one` (Cloudflare) | The first target, until you choose another: ping, an HTTPS HEAD, a DNS query and a Hop Trace |
| `1.1.1.1`, `2606:4700:4700::1111` | Diagnostics: ping, an HTTPS HEAD, a DNS query and a Hop Trace |
| `8.8.8.8`, `2001:4860:4860::8888` (Google) | Whether the internet works, beside Cloudflare: ping and an HTTPS HEAD. The target is never one of the hosts that decide |
| `cp.cloudflare.com` | Captive portal check: a plain-HTTP GET that a sign-in page intercepts |
| `ns3.cloudflare.com` | Public Address: a TXT query for `whoami.cloudflare.com` |
| `ipv4.icanhazip.com`, `ipv6.icanhazip.com` | Public Address over HTTPS, to compare with the DNS answer |
| `speed.cloudflare.com` | The speed test, only when you press Test speed: up to 200 MB down and 100 MB up |
| `1.1.1.1` and `8.8.8.8` | Domain view: DNS queries for the target, to compare with its own name servers, and for DNSSEC |
| `data.iana.org`, and the registries it names for the domain and the address | Registration details, and who runs the target's address, over RDAP |
| The domain's registrar, where its registry names it | Domain view: the domain's public contacts, over RDAP, when the registry holds none, as for .com and .net |
| `data.iana.org`, and the registry it names for the number | Your provider's name, over RDAP, when its AS number isn't one the app knows |
| The target's web server, and where it redirects to | Domain view: a request for the front page's headers and one for the page, to tell who hosts the site and what it was made with |
| `d37sbxc5x7y74r.cloudfront.net` (this project's, on Amazon CloudFront) | Domain view: parts of the certificate index, to list the hostnames under the domain. The domain isn't sent |
| `mta-sts.` and the domain | Email view: its mail encryption policy, where it publishes one |
| The web servers a domain's BIMI record names, and the revocation lists of the certificate's issuer | Email view: the brand logo and its certificate, where the domain publishes them |
| The domain's name servers and mail servers, and Microsoft's or Google's sending server where the domain uses their mail | Domain and Email views: DNS queries, and a mail connection that ends before a password or message |
| `route1.mx.cloudflare.net` | Email view: a mail server known to be up, tried only when none of the domain's answers |
| Your DNS resolver | Name lookups for the target, the records the Domain and Email views show, System DNS (a random name under `microsoft.com`), and reverse DNS for Hop names |

There is no analytics or account. The [privacy policy](PRIVACY.md) covers all of it.

## Repositories

| Repo | Contents |
|---|---|
| [blinkengraphs](https://github.com/reconbot/blinkengraphs) | Start here: what it is, downloads, and the shared spec |
| [blinkengraphs-win](https://github.com/reconbot/blinkengraphs-win) | Windows 11 app and command line (Rust) |
| [blinkengraphs-linux](https://github.com/reconbot/blinkengraphs-linux) | Linux command line (Rust) |
| [blinkengraphs-mac](https://github.com/reconbot/blinkengraphs-mac) | macOS menu bar app and command line (Swift) |
| [blinkengraphs-ios](https://github.com/reconbot/blinkengraphs-ios) | iPhone, iPad and Apple TV app (Swift) |
| [blinkengraphs-android](https://github.com/reconbot/blinkengraphs-android) | Android app (Kotlin) |
| [blinkengraphs-kit](https://github.com/reconbot/blinkengraphs-kit) | Swift package the Apple apps share |
| [blinkengraphs-rs](https://github.com/reconbot/blinkengraphs-rs) | Rust crates the Windows and Linux programs share |

## Building

The vocabulary, rules, test vectors, lookup tables and design tokens come from the [spec](https://github.com/reconbot/blinkengraphs), a submodule. It needs JDK 21 and the [Android SDK](https://developer.android.com/studio), with `ANDROID_HOME` set.

```bash
git clone --recurse-submodules https://github.com/reconbot/blinkengraphs-android
cd blinkengraphs-android
./gradlew :app:installDebug        # to a device with USB debugging on
./gradlew test                     # vectors and tests, no device needed
./gradlew :app:recordRoborazziDebug # every screen, to app/build/screenshots
```

| Path | Contents |
|---|---|
| `spec/` | The spec, pinned to a release tag as a git submodule |
| `core/` | The spec's rules, in Kotlin with no Android in it |
| `lookups/` | What DNS, registration, mail and service replies mean |
| `app/` | The app: sockets, the engine that runs the checks, and the screens |
| `docs/adr/` | Decisions |

## License

[MIT](LICENSE). Service names come from [Recog](https://github.com/rapid7/recog), under its [BSD license](https://github.com/reconbot/blinkengraphs/blob/main/lookups/recog/LICENSE). Icons are Google's Material Icons and patterns are matched by [RE2/J](https://github.com/google/re2j), and the certificate index is unpacked by [Brotli](https://github.com/google/brotli); their licenses are in `licenses/` and in the app's Settings.

# Privacy Policy

Last updated: December 30, 2026

This policy covers the blinkengraphs app for Android, made by reconbot (https://github.com/reconbot).

## In short

blinkengraphs has no account, no ads, no analytics and no tracking. The developer runs one server, on Amazon CloudFront, which only hands out files; the app sends it none of your data. Your measurements stay on your device unless you share them. The checks that measure your connection do contact outside servers, and those servers see your IP address.

## What the app sends

blinkengraphs tests your network by sending small requests while it is open on the screen. They carry no name, account or device identifier. As with any internet connection, whoever receives one sees the IP address it came from. By default the app contacts:

- Your router, with pings.
- Cloudflare, with pings, web requests and DNS lookups that measure your connection, check for a Wi-Fi sign-in page, and find your public IP address. The hosts are 1.1.1.1, 2606:4700:4700::1111, cp.cloudflare.com, ns3.cloudflare.com, ipv4.icanhazip.com and ipv6.icanhazip.com.
- Google (8.8.8.8 and 2001:4860:4860::8888), with pings and web requests that show whether your internet works, unless Google is the host you are checking. The web requests ask for no page and carry no cookie.
- Your DNS resolver, usually run by your internet provider, with lookups of the hosts above, of random names under microsoft.com that test it, of the host you check, and of the names of routers on the way to it.
- The routers between you and the host you check, which answer the pings that trace the route.

To name your internet provider, the app looks up the network number that comes with your public IP address. It knows the common ones. For any other, it asks IANA (data.iana.org) which registry holds the number, and that registry (AFRINIC, APNIC, ARIN, LACNIC or RIPE NCC) whose it is.

You choose the host to check in the box at the top. The app sends it pings, web requests, DNS lookups and, if you give a port, a connection to that port. If you paste a link, only its host and port are used; the rest is dropped. Until you choose another, the host is Cloudflare's one.one.one.one. The app also offers your router and Google's dns.google. Google gets DNS lookups from this app only if you pick it, or when you open Domain.

When you check a host of your own, IANA (data.iana.org) is asked which regional registry holds its address, and that registry (AFRINIC, APNIC, ARIN, LACNIC or RIPE NCC) is asked who runs it. For Cloudflare and Google this happens only when you open Domain.

When you open Domain or Email, the app looks up the domain of the host you typed:

- Your DNS resolver gets lookups of the domain's records, and of the names its SPF record lists.
- IANA (data.iana.org) is asked for the list of domain registries, and the domain's registry for its registration. When the registry, as for .com and .net, holds no contacts and says where the registrar's own record is, the registrar is asked about the domain too, for the contacts it makes public. Where that registry offers no RDAP, the current standard for this, the app uses whois, the older one: IANA (whois.iana.org) is asked which server the registry has, by the ending of the domain only, such as .edu, and that server is asked about the domain. Whois is not encrypted, so the networks on the way can see the domain asked about.
- Cloudflare (1.1.1.1) and Google (8.8.8.8) get lookups of the host and its domain, to compare with what the domain's own name servers say.
- The domain's own name servers get DNS queries, as do those of the mail services its SPF record names.
- The domain's mail servers, and the server its people send mail through, get a connection that ends before any password or message. For a domain that uses Microsoft's or Google's mail, that server is Microsoft's or Google's.
- The host's web server gets a connection that ends once it has shown its certificate, and a request for its front page's headers, to tell who hosts it. When you open Domain it also gets a request for the front page itself, to tell what the site was made with. If the site sends the app on to another address, that address gets the request too. The page's scripts don't run, and nothing else it refers to is loaded.
- The developer's server (d37sbxc5x7y74r.cloudfront.net, on Amazon CloudFront) is asked, when you open Domain, for parts of an index of public certificates, to list the hostnames under the domain. The app doesn't send it the domain, but which parts it asks for tells roughly where in the alphabet the domain is. Like any server it sees your IP address. The developer keeps no log of requests. Amazon's firewall in front of it lets the developer see a sample of the last three hours' requests with their IP addresses, to stop abuse. Amazon handles the requests under its own policy: https://aws.amazon.com/privacy/
- If the domain publishes a mail encryption policy, the policy file is fetched from mta-sts. followed by the domain.
- If the domain publishes a brand logo for its mail (BIMI), the logo and its certificate are fetched from where the domain says they are, and the list of revoked certificates from the company that issued it.
- If none of the mail servers answers, a Cloudflare mail server (route1.mx.cloudflare.net) is tried, to tell whether your network blocks mail.

When you press Find services in the Services view, the app tries about 40 common ports on the host you typed and asks what answers to identify itself. It sends no name or password. The host's owner can see the attempts and the IP address they came from.

The results, and the latest requests and replies behind them, are held in memory only.

If you press Test speed, the app downloads up to 200 MB from Cloudflare (speed.cloudflare.com) and uploads up to 100 MB of zeros to it, to measure your connection. It sends no result anywhere.

Cloudflare handles what it receives under its own policies: https://www.cloudflare.com/privacypolicy/ and, for 1.1.1.1, https://developers.cloudflare.com/1.1.1.1/privacy/public-dns-resolver/ Google's policy for its DNS service at these addresses is https://developers.google.com/speed/public-dns/privacy and its general policy is https://policies.google.com/privacy

## What stays on your device

- Your settings, including the Themes you add.
- The host you check and up to eight recent ones, until you remove them or reset the app in Settings.
- Results, and the latest requests and replies behind them, are held in memory only and are gone when the app closes.
- Where the app was in its own code when it last crashed, with the time and its version. Android itself keeps a list of when and why the app last stopped, which the app can read.

The app shows your public IP address and does not save it. It can show your Wi-Fi network's name. Android allows that only with your permission for precise location, which the app asks for when you tap "Show the network's name"; it does not read your location, and the name is not saved, sent or put in a report. It does not ask for your contacts, photos, camera or microphone. The app keeps its data out of Android's backups and out of transfers to a new device.

## What you choose to share

Debug in Settings shares a report only when you tap it. A report can include the host you check, your public IP address, the names and addresses of routers near you, where the app last crashed, and when and why it last stopped where that was a fault or for lack of memory while on screen. It also includes your internet provider, what each view shows of that host, and the requests the app sent about it with the start of each reply. A reply can repeat your IP address, and a registry's can name the person who registered the domain. "Hide addresses and names" masks your public addresses, hides the router names and leaves the replies out, but still names the host you check and what the views show of it, public contacts included. Whoever you send one to receives what is in it. The developer uses reports sent to them only to fix and improve the app. GitHub issues are public, so read a report before you post it.

## Your choices

- Choose the host and which checks it gets under Advanced. The checks of Cloudflare and Google that judge your connection keep running while the app is open.
- On Android 17 and later, decline access to devices on your local network, or change it later in Android's settings for the app. The app still works, but checks of devices on your own network will not run.
- Uninstall the app, or clear its storage in Android's settings, to delete everything it stored on the device.
- To have a report you sent to the developer deleted, ask at the address below. Reports are otherwise kept only as long as they help fix the app.

## Changes

Changes to this policy are published on this page, and every earlier version is at https://github.com/reconbot/blinkengraphs-android/commits/main/PRIVACY.md

## Contact

Ask a question or make a request at https://github.com/reconbot/blinkengraphs-android/issues. Issues are public, so leave out anything private.

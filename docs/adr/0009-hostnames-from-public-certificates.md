# 9. Hostnames from public certificates

**Status:** accepted; adds a card to the Domain view, by the spec's `rules/certificate-names.md`.

The owner wants the hostnames that public certificates name under a domain in every app, each with its newest certificate's issuer and expiry.

- **The files are on the first server of ours the app contacts,** so `PRIVACY.md` and the README name it.
- **Read by `Web.kt`,** like a stranger's server (ADR 0005). It takes only a 206 for a range: a server that ignores the range would send the whole file, which can be gigabytes.
- **`org.brotli:dec` unpacks it.** Android's own Brotli isn't public API. The library is Google's, plain Java and MIT, and its last release was in 2017. It leaves some checks to array bounds, so any exception it throws reads as a damaged file.
- **`CertificateIndex` checks every count and length before using it,** and keeps only the pages, blocks and issuers a search needs, because a damaged file can list millions. A test reads thousands of damaged files.
- **Asked when Domain is opened,** for the domain and not the typed name.
- **The card says what the list isn't:** complete, or proof that a name is in use. It draws 40 names at a time.
- **A name can come without its certificate,** with 0 for the day created. The card then says the day it was seen, and never that it expired.

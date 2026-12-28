# 5. Strangers' replies are bounded, and matched in linear time

**Status:** accepted

The Domain, Email and Services views read what any server on the internet sends (spec `rules/lookups.md`).

- **RE2/J for every pattern met by a reply,** Recog's included. `java.util.regex` backtracks, so one crafted banner could hold a thread for hours; [RE2/J](https://github.com/google/re2j) runs in time linear in the input. It compiles all of Recog's today, and a test fails if a spec bump brings one it can't.
- **Own HTTP reader, not `HttpURLConnection`,** which has no limit on header size and follows redirects and authentication by its own rules. `Web.kt` bounds the headers, the body, each wait and the whole.
- **A BIMI logo is a stranger's SVG.** It is drawn in a WebView with JavaScript, network, file and content access off.
- `HostileTest` feeds the readers cut, endless and random input. The iPhone app's fuzzer has no counterpart here yet.

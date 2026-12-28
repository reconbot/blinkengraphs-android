# 10. The report holds every lookup

**Status:** accepted; the spec's `rules/network-view.md`, "Report".

A lookup that failed said only "didn't answer", and the report said nothing of it. The owner asked for the request, the reply and what was shown, from each tool. The design is the iPhone app's.

- **`LookupLog` keeps each request and its reply** in memory: the newest 800, 4096 code points of each. A failure says why. The socket that sends a request logs it, and an element of the coroutine's context names the view and the host it is for, so the readers in `lookups/` don't know of it and the checks that run all the time log nothing.
- **Only the current target's are in the report.**
- **`Outline` writes out what each view was drawn from** by reflection, so a new field is in the report without anyone adding it. R8 would rename or drop those fields, so `app/proguard-rules.pro` keeps them. They are sorted by name, because Android doesn't keep the order they were written in.
- **"Hide addresses and names" leaves replies out.** A mail server may greet the person by address, and a registry's reply can name whoever registered the domain.
- **A reply can't pass for part of the report:** it goes through `printable` (ADR 0005) and every line is indented.
- **The whole is at most 200,000 characters,** since a share is one Binder call. The requests come last and the oldest go first.

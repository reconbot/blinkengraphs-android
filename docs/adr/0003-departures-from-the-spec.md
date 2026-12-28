# 3. Where Android departs from the spec

**Status:** accepted

Under spec [ADR 0002](https://github.com/reconbot/blinkengraphs/blob/main/docs/adr/0002-platforms-may-depart-for-their-normal-use.md). The rules for Check-up Apps already cover what the iPhone app departed from.

| Departure | Spec rule | Vectors skipped | Why |
|---|---|---|---|
| No Answer screen | `plain-words.md`, the TV's Answer | `answer` | it is the TV's first screen, and this app isn't on TVs yet (ADR 0001) |
| The CRT Theme effect isn't drawn, and a Theme that needs it isn't offered | `tokens/README.md` | none | the look is the effect; without it the Theme is another green one |
| The report is shared as text, not a file | `network-view.md`, the report | none | every Android share target takes text, and a file needs a content provider |
| Cellular has no Gateway | `CONTEXT.md` Link | none | carriers' first hop doesn't answer as a router the person owns would |

Four more vector folders test what no Check-up App has, and so nothing here: `cli` (a command line), `episodes` (recent events), `meters` (taskbar and menu bar graphs) and `sketch` (History's Archives on disk).

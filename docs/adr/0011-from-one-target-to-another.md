# 11. From one target to another

**Status:** accepted; follows the spec's `rules/target.md` and the iPhone app's [ADR 0052](https://github.com/reconbot/blinkengraphs-ios/blob/main/docs/adr/0052-from-one-target-to-another.md), which has the reasons.

An arrow after a hostname the lookups found makes it the target, and a button under the target box leaves a subdomain, unless it is a preset, for its domain.

- **`ChosenTarget.hostname` decides what is offered.** The name is a stranger's, so it counts only where it reads as that same host: not a wildcard, and not `gateway`, which would lead to the person's router.
- **The arrow's touch area is 48 dp in a row of 20,** laid out by hand, because Compose clips nothing but would otherwise make every row as tall as the button.

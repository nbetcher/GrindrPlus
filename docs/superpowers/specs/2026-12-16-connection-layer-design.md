# Connection layer: design

Date: 2026-12-16. Status: approved in conversation with Nick (approach 3).

## Intent

Grindr with the mod should start and run as smoothly as stock Grindr. Nothing the mod adds may hold Grindr up, crash it, or quietly lose messages. Today the mod's link to the manager app waits for answers on Grindr's main thread, and a stuck "connecting" flag turns one failed attempt into a 10–20 s stall at launch. That explains the crash on first launch and the slow start. The mod's own calls to Grindr's servers are unpaced bursts, and several code paths pause threads with hard-coded sleeps.

## Goals

1. **Manager link never blocks Grindr.** The manager stays required (many features use it in real time). One background worker owns the connection. Grindr waits at most a fixed 1.5 s at launch, then runs on a saved copy of the settings and switches to live settings once connected.
2. **One ordered outbox to the manager**: block/unblock events, notifications, task results, settings saves, log lines.
   - Block events, notifications and task results are saved to disk so they survive Grindr being closed.
   - Log lines are memory-only, and the oldest are dropped first when full. Alerts are never dropped.
   - Settings saves are merged so only the newest copy is sent.
3. **Questions to the manager** (settings, forced location, new device ID, LSPosed or LSPatch) are answered from the saved copy when not connected. One-time instructions (forced location, new device ID) are applied as soon as it connects.
4. **Manager locked down.** It answers only its own app, `com.grindrapp.android`, and clones it made, and only when the caller's signing certificate is the manager's own key (patched installs and clones) or Grindr's official certificate (Play Store Grindr under LSPosed). The open "run task" broadcast receiver in Grindr and the exported `ForceStartActivity` go away. Task triggers travel over the locked link.
5. **Blend in.** All the mod's own calls to Grindr's servers go through one paced line:
   - one call at a time, off the main thread
   - held at launch until Grindr's first grid load or 15 s
   - spaced about 2.5 s apart with human-like randomness
   - two priorities: things the user triggered go first and are never dropped; background checks expire after 60 s, and duplicates merge
   - backs off on 429/5xx; stops on 401 until the session is rebuilt
6. **Human-like randomness** on every delay that shows up in account traffic: call spacing, retry waits, task intervals, bulk import/unfavorite pauses, chat command pauses. Each delay lands in roughly 0.8× to 1.3× its base, clustered near the base. Internal waits (manager timeouts, manager reconnect backoff) stay fixed. No delay blocks a thread.
7. **Outside sites.** The GitHub spline file is fetched at most once a day, in the background, with a saved copy used in between. Plausible analytics is removed from the manager entirely.
8. **Block alerts**, rebuilt on the new layer, because they're one of the main users of both connections:
   - no global on/off flag and no sleeps
   - the user's own deletes, blocks and unblocks are recorded for 60 s and excluded
   - a second detection path catches blocks that happened while Grindr was closed: a saved list of chat partners is compared on resume, and partners who vanished get a background profile lookup, with an alert only if the profile is no longer visible

## Non-goals

- Making the manager optional.
- Changing what any hook does to Grindr's UI or data, beyond moving it onto the new layer.
- Album behavior changes. The album hook only has its one server call moved onto the line.
- Media downloads in `MediaUtils` (direct CDN fetches the user triggers) stay as they are.

## Anti-goals

- Any new wait on Grindr's main thread beyond the single 1.5 s launch window.
- Any alert lost because the manager was down.
- A burst of mod traffic at launch.

## Constraints

- Kotlin 2.0, AGP 8.10, minSdk 26, compileSdk 35, JDK 17 target. Works under both LSPosed and LSPatch.
- Obfuscated class names stay as they are (target Grindr 26.0.1).
- No AI attribution in commits. Nothing pushed.
- No tests are run while building. All tests run once at the end, and only failures are rerun.

## Approaches considered

1. Patch in place: smallest diff, but leaves one tangled 650-line file.
2. New layer behind the existing front doors: low risk, callers unchanged.
3. **New layer, with every caller rewritten to use it (chosen by Nick)**: the cleanest end state, and it touches most features at once.
4. LSPosed shared preferences: rejected, because LSPatch doesn't have them.

## Left to the builder

Internal class layout beyond the interfaces in the plan, log wording, and the exact shape of the random-delay curve within the stated bounds.

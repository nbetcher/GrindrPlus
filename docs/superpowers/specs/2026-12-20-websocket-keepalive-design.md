# Keep Alive WebSocket — configurable, jittered background lifetime — design

Date: 2026-12-20. **Changed 2026-12-21:** the hook was redesigned. The parts marked "Changed 2026-12-21" below are
how it works now; where another part still speaks of SafeDK, `disconnect()` or reconnecting, those parts count.

## Intent

Bring back a **visible "Keep Alive WebSocket"** option and make it actually work on the supported Grindr
(26.0.1), with a **configurable duration** that says how long to hold Grindr's chat websocket open after the app
loses focus (default **30 minutes**), after which the socket is allowed to drop **gracefully**. The held-open
duration is **randomized per keep-alive** so it is never a fixed, fingerprintable value.

## Why / who

With an old client and telemetry disabled, the connection's own behaviour is essentially the *only* signal Grindr
has. Keeping the chat websocket alive while backgrounded means incoming messages arrive over the socket (so Grindr
persists the conversation and builds message notifications with a **real conversation id**), instead of arriving as
FCM pushes that carry an **empty** conversation id. That empty id is why native quick reply silently fails today
(see `QuickReplyWorker` → `getFullConversationById("")`), so a working keep-alive is the practical fix for the
user's day-to-day. Because socket lifetime is a behavioural signal, the duration must be jittered so every install
(and every keep-alive) does not stop at an identical, detectable value.

## Current state (what exists, what's wrong)

- The hook already exists: `app/src/main/java/com/grindrplus/hooks/WebSocketAlive.kt` ("Keep Alive WebSocket").
  It prevents background-triggered disconnects and auto-reconnects — but **indefinitely**: there is no duration
  concept at all.
- It is **not registered**: both the import and the `WebSocketAlive()` entry are commented out in
  `app/src/main/java/com/grindrplus/utils/HookManager.kt`. It was swept out by commit `b7a0519
  "disable unsupported modules"` (not for a named crash), and later cleanups kept it commented. Because a hook's
  settings toggle is created by `Config.initHookSettings(...)` *during registration*, a commented-out hook produces
  **no toggle** — which is why the option is missing from the user's settings.
- On 26.0.1 the name table (`149389.json`) **does** contain every WebSocket/SafeDK name the hook references
  (`K.NETWORK_WEB_SOCKET_*`, `K.THIRD_PARTY_SAFE_DK_*`), so "unsupported" almost certainly no longer holds on this
  version. `HookGate.canRun` already switches a hook off cleanly on versions whose table lacks required names.
- Grindr drops the chat socket via `WebSocketConnectionManagerImpl` (`j10.i/j`): it watches a combined flow of
  {app-started, session, banned, network, connection-status} and, when the app is not started, calls
  `WebSocketClientImpl.disconnect()`. That call is **edge-triggered** (`distinctUntilChanged`), and the hook keeps
  the socket alive by swallowing it. `WebSocketClientImpl` backs Grindr's main realtime (chat/presence) socket, not
  the ad SDK.
- The mod already has the right randomization machinery: `HumanDelay` (seeded by `DelaySeed`). `DelaySeed` is a
  per-install random value that **Grindr never sees** and is deliberately **never derived from the Android ID**
  (the seed doc says so explicitly). `HumanDelay` already does a per-install stable per-"place" factor plus a
  per-call **Gaussian** wobble.
- The settings UI has a reusable framework (`Setting`/`SettingGroup`/`SettingsViewModel`, rendered by
  `SettingsScreen.kt`): `SwitchSetting`, `TextSetting` with `KeyboardType.Number` + a `validator`, etc. It has **no
  help/tooltip affordance** today.

**Changed 2026-12-21:** the hook is registered, and it no longer touches SafeDK or any disconnect call. The remarks
above about both describe the old hook.

## Goals

- A working, registered **"Keep Alive WebSocket"** hook with its toggle visible in settings, off by default (it is
  battery-costly; opt-in), and auto-disabled on versions missing the names.
- A **duration** setting (minutes, default **30**) controlling how long the socket is held after focus loss.
- When the window expires, **stop intervening** and let Grindr's normal lifecycle drop the socket (no active
  close). Returning to the foreground resets the window.
- The actual held duration is **randomized within ±10%** of the configured value, using the existing
  `DelaySeed`/`HumanDelay` (hidden seed, Gaussian), computed **fresh each time the window opens** (each focus loss),
  with a **stable per-install lean** so the account's mean is also shifted.
- A **"?" help button** next to the duration field showing a tooltip:
  "Note: Actual value will differ by up to 10% for anti-block purposes."
- Determine and resolve whatever made it "unsupported" on the current version, and fix any underlying issues that
  stop it working correctly on 26.0.1.

## Non-goals / anti-goals

- Not the quick-reply / Android Auto / tap-reply feature — that is a separate design
  (`2026-12-19-notification-quick-reply-design.md`) done **after** this. This design does not change notifications.
- No forced raw-socket kill at expiry — the drop uses Grindr's own `disconnect()` path — and no reconnect storm.
- The jitter seed must **never** come from the Android ID or anything else Grindr can read — a value Grindr can
  re-derive is not jitter. Use `DelaySeed`.
- The default held duration must never leave the socket alive for a *predictable* fixed time; ±10% is the max
  advertised deviation and the hard clamp.
- No change to the behaviour of any other hook or to `HumanDelay`'s existing call sites.

## Constraints

- **Target: Grindr 26.0.1 and any future non-pairip version.** 26.28.0+ can't launch patched (see
  `docs/grindr-26.28.0-pairip.md`), so this is exercised on 26.0.1. On-device testing is manual (no adb available).
- All Grindr names go through the name table; nothing hand-set outside the catalog + scanner-recipe rule. The hook
  already guards each name with `GrindrNames.has(...)` and degrades per-piece.
- Runs inside Grindr's process (Xposed). `DelaySeed`/`HumanDelay` are already resolved in-process (the connection
  layer uses them), so the seed is available to the hook.
- Jitter math must stay JVM-unit-testable (no Android types), matching `HumanDelay`'s existing style.
- Honest scope note: jittering the value is necessary but not sufficient for anti-detection — holding a background
  socket *at all* for ~30 min is itself the louder signal. The default is the user's call; the design just makes
  the value non-fixed.

## Approaches considered

**Re-enable vs rewrite the hook** — *chosen: re-enable and extend.* The existing `WebSocketAlive` already does the
hard part (SafeDK background spoofing + disconnect prevention + reconnect) and is table-gated. We uncomment it,
confirm each hooked method still matches on 26.0.1, and add the time-box. Rejected: a rewrite — throws away working,
version-gated code for no benefit.

**Expiry behaviour** — *changed 2026-12-21; chosen: hold back Grindr's own "app went to the background" step, then let
it run.* Grindr's app observer (`network.webSocketAppObserver`) gets `onStop` when Grindr leaves the screen. The hook
holds that one step back, so Grindr still counts as in front for its connection. When the time is up the held step runs
once and Grindr disconnects its own way. Rejected: the first version of this design (swallowing `disconnect()`,
reconnecting from the mod, SafeDK hooks) — it worked against Grindr's own connection handling. Rejected: force-closing
the raw socket — fights Grindr and is un-graceful.

**Randomization** — *chosen: reuse `DelaySeed` + `HumanDelay` (hidden seed, Gaussian), clamped to ±10%.* Rejected:
the originally-proposed Android-ID seed + uniform band — Android ID is readable by Grindr (so the "random" value is
predictable to it), and a flat uniform band is itself an unnatural, detectable distribution. Gaussian around the
target, with a stable per-install lean and a per-event draw, mimics natural timing and shifts the account mean off
any universal constant.

## Design (the decided hows)

### 1. Register the hook
- Uncomment the import and the `WebSocketAlive()` entry in `HookManager.kt`. Default the toggle **off**
  (`initHookSettings(..., state = false)` for this one; it is battery-costly and opt-in), unlike the blanket `true`
  the loop uses — the builder adds a per-hook default or sets it explicitly.
- `HookGate` already leaves it off on versions whose table lacks the names; keep that path.

### 2. Time-boxed keep-alive (changed 2026-12-21)
- The only thing touched is Grindr's app observer (`network.webSocketAppObserver`): its `onStop` is held back when
  Grindr leaves the screen. Grindr then refreshes its login, waits for a network and reconnects by itself. Closing by
  the server, logout, ban, lost network and a new login are never blocked.
- The time is the chosen minutes (default 30), changed at random by at most 10% and measured with `elapsedRealtime`.
  A handler timer ends it while the phone is awake, an `AlarmManager` window alarm while it sleeps (then up to 10
  minutes late).
- At the end the held `onStop` runs once, and Grindr disconnects its own way.
- Back in front: the held step is dropped, nothing else happens.
- No SafeDK hooks, no disconnect or close hooks, no reconnecting by the mod.
- Off by default. An older saved "on" from before the redesign is reset once.
- Known limit: Android may freeze Grindr in the background, which ends the connection sooner. Needs a phone check.

### 3. Duration config
- A per-package setting, minutes, default **30**, e.g. `websocket_keep_alive_minutes`, read via `Config.get`.
- Validate to a sane range (e.g. 1–1440 minutes). A special **"Always"** choice may be offered later; v1 ships the
  numeric field with 30 as default (indefinite is not the default and is out of scope unless trivially free).

### 4. Randomized duration (anti-fingerprint)
- Add a parameterized jitter to `HumanDelay` (keeps all seeded timing in one place), e.g.
  `fun jitterWithin(place: String, baseMs: Long, maxFraction: Double): Long`, used as
  `jitterWithin("webSocket.keepAlive", minutes*60_000, 0.10)`:
  - Seeded by the install's `DelaySeed` (never Android ID).
  - A **stable per-install lean** for the place (so this account's mean sits off 30:00), plus a **per-event
    Gaussian** draw, with the **combined result hard-clamped to ±`maxFraction`** of `baseMs`.
  - The lean must sit **well inside** ±`maxFraction` (roughly ≤ half of it) and σ chosen so draws rarely reach the
    clamp — the distribution stays a smooth bell, never piling at the edges. Do **not** reuse `placeFactor` as-is:
    its [0.80, 1.25] range is wider than the whole clamp and would peg every value to the ±10% boundary, a bimodal
    spike that is *more* fingerprintable than a fixed value.
  - Computed **fresh each time the window opens** (each focus loss).
- Existing `HumanDelay` constants and call sites are untouched; this is an additional method.

### 5. Settings UI
- The **toggle** appears automatically once the hook is registered (generic hook list).
- Add the **duration field**: a `TextSetting` with `KeyboardType.Number` + a validator, wired in
  `SettingsViewModel` (a small dedicated "Keep Alive WebSocket" group, or attached under the hook), default "30".
- Add a **help affordance** to the setting framework: an optional `helpText` on `Setting` (or at least on
  `TextSetting`) and, in `SettingsScreen.kt`, a small **"?" / info `IconButton`** next to the field title that
  shows the tooltip (Material3 `TooltipBox` + `PlainTooltip`, or a tiny dialog) with exactly:
  "Note: Actual value will differ by up to 10% for anti-block purposes."

### 6. Why-it-was-hidden + underlying issues
- Record that it was disabled as part of a batch "unsupported modules" sweep, not a specific defect, and that on
  26.0.1 the required names are present.
- During implementation, confirm each hooked SafeDK/WebSocket method still resolves and behaves on 26.0.1 (the hook
  already logs and skips missing pieces), and that the time-boxed reconnect does not loop or drain beyond the
  window. Fix whatever is found.

## What's left to the builder

- Exact `SettingsViewModel` wiring for the duration field and its group placement, and the shape of the `helpText`
  addition + the tooltip component in `SettingsScreen.kt`.
- The precise internal split in `HumanDelay.jitterWithin` between stable per-install lean and per-event Gaussian,
  subject to the ±`maxFraction` clamp invariant and JVM-testability.
- The foreground/background detection mechanism (process lifecycle observer vs reusing the SafeDK hooks) and where
  the "window open + deadline" state lives in the hook.
- The per-hook default-off mechanism in `HookManager`/`Config`.
- Confirming (and, if needed, adding to the catalog + scanner recipes) that every name the hook requires is present
  for 26.0.1, and that `HookGate` gates it correctly.

## Review focus

- The jitter seed must be `DelaySeed` (never Android ID), and the result must be clamped to ±10% every time, with no
  path that yields the exact configured value on a fixed schedule.
- Foreground return must reliably cancel the window; a missed cancel must not leave reconnection armed forever.
- At expiry the socket must drop via Grindr's own `disconnect()` (never a forced raw-socket kill), reconnection
  must stop, and the SafeDK spoofing must be released — no reconnect storm, no battery runaway or constant
  foreground mask past the window.
- The stable jitter lean must sit well inside ±10% with a smooth (non-edge-piled) distribution; no value may land
  on a fixed schedule.
- The hook must stay cleanly disabled (toggle off, no crash) on versions missing the names.
- No behavioural change to any other hook or to existing `HumanDelay` call sites.

## Testing

- JVM unit tests (no device): `HumanDelay.jitterWithin` — result always within ±maxFraction; stable per-seed lean
  (same seed+place ⇒ same lean); fresh per-event variation; Gaussian-shaped; seed-independence from Android inputs.
  The window state machine (open on background, gated reconnect, close at deadline, reset on foreground) tested as
  pure logic where separable.
- On-device (manual, 26.0.1): toggle appears and is off by default; turning it on holds the socket after
  backgrounding; a message received while backgrounded arrives over the socket (notification carries a real
  conversation id and quick reply works); after the configured window the socket is allowed to drop; the duration
  field validates and the "?" tooltip shows the exact text.
- Cannot be tested on 26.28.0 (pairip).

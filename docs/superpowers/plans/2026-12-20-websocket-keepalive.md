# Keep Alive WebSocket (configurable, jittered) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Re-enable the dormant "Keep Alive WebSocket" hook with a visible toggle and a configurable, anti-fingerprint-jittered duration that holds Grindr's chat websocket open after the app loses focus, then drops it via Grindr's own disconnect.

**Architecture:** Two pure, JVM-testable pieces (a clamped jitter in `HumanDelay`; a `KeepAliveWindow` deadline gate) plus Android glue in the reworked `WebSocketAlive` hook, which counts started activities for foreground/background, gates every intervention on the open window, and at the deadline releases them and calls Grindr's own `WebSocketClientImpl.disconnect()` once. A per-hook default-off flag, a numeric settings field, and an optional help-tooltip round it out.

**Tech Stack:** Kotlin, Xposed (LSPosed/LSPatch), Jetpack Compose (manager settings UI), JUnit4 unit tests.

**Spec:** `docs/superpowers/specs/2026-12-20-websocket-keepalive-design.md`

## Global Constraints

- Target Grindr **26.0.1** and future non-pairip versions; cannot be exercised on 26.28.0+ (pairip). On-device testing is manual (no adb).
- All Grindr names resolve through the name table; the hook guards each with `GrindrNames.has(...)` and degrades per-piece. The catalog already assigns the WebSocket/SafeDK keys to owner **"Keep Alive WebSocket"** (`network.webSocketClientImpl` required; `thirdParty.safeDk*` optional), so `HookGate.canRun(table, "Keep Alive WebSocket")` gates it; no catalog change needed.
- Runs in Grindr's process. `HumanDelay`/`DelaySeed` are already wired at `GrindrPlus.kt:216`; the hook calls `HumanDelay` directly.
- The jitter seed is `DelaySeed` (a value Grindr never sees) — **never** the Android ID.
- Toggle **defaults OFF** (battery-costly, opt-in).
- Held duration is randomized **within ±10%** of the configured minutes, **fresh each time the window opens**, with the stable per-install lean bounded **well inside** ±10% (smooth distribution, never pegged to the edge, never a fixed schedule).
- At expiry: all interventions (SafeDK foreground-spoof + disconnect-block + reconnect) are released and Grindr's own `disconnect()` is invoked once — **never** a forced raw-socket kill.
- **No AI attribution** in any commit message (user mandate): no "Claude"/"Anthropic"/"Co-Authored-By" lines.
- **Tests run once at the end, not per task** (user's standing rule): write each task's tests with the task and commit them, but run the suite only in the final task, then rerun only failures.
- User-facing copy is plain and short.
- Android build/test command: `JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" PATH="${PATH//\"/}" ./gradlew --no-daemon "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" <tasks>`.

## Review Focus

- **Foreground return mid-window** must cancel the pending expiry so no stale disconnect fires after the user reopens Grindr — pinned by `KeepAliveWindow` tests (Task 2) + the hook cancelling its scheduled expiry on foreground.
- **Jitter must never peg to the ±10% edge** (smooth, bell-shaped) and never yield a fixed value — pinned by `HumanDelay.jitterWithin` tests (Task 1).
- **Expiry while still backgrounded** must let `disconnect()` through (window closed ⇒ the BEFORE-hook no longer blocks) — hook-level; verified on-device, gated by the window-open check (Task 5).
- **Hook off / names missing** ⇒ no window armed, no crash, socket behaves normally — `HookGate` + the toggle-off path (Task 5); verified on-device.
- **Process fully killed** ⇒ no window is possible and the message arrives via FCM with an empty conversation id (the known quick-reply failure) — out of scope here; the hook must not pretend otherwise, and this is not a regression of this feature.

---

### Task 1: Clamped, seeded jitter in `HumanDelay`

**Files:**
- Modify: `app/src/main/java/com/grindrplus/core/connections/HumanDelay.kt`
- Test: `app/src/test/java/com/grindrplus/core/connections/HumanDelayTest.kt`

**Interfaces:**
- Produces:
  - `fun jitterWithin(place: String, baseMs: Long, maxFraction: Double): Long` (uses the resolved install seed + `Random.Default`)
  - `fun jitterWithin(seed: Long, place: String, baseMs: Long, maxFraction: Double, random: Random): Long`
  - `fun leanFactor(seed: Long, place: String, maxFraction: Double): Double` returning a value in `[1 - maxFraction/2, 1 + maxFraction/2]`
  - `fun withinMs(baseMs: Long, lean: Double, gaussian: Double, maxFraction: Double): Long`

- [ ] **Step 1: Write the failing tests** in `HumanDelayTest.kt` (mirror the existing seeded/`resetForTest` style):

```kotlin
@Test fun within_alwaysInsideMaxFraction() {
    repeat(200) {
        val seed = random.nextLong()
        repeat(200) {
            val v = HumanDelay.jitterWithin(seed, "webSocket.keepAlive", 1_800_000, 0.10, random)
            assertTrue("$v outside ±10%", v in 1_620_000L..1_980_000L) // 30 min ±10%
        }
    }
}
@Test fun within_leanStablePerSeedAndPlace() {
    val a = HumanDelay.leanFactor(seedA, "webSocket.keepAlive", 0.10)
    repeat(10) { assertEquals(a, HumanDelay.leanFactor(seedA, "webSocket.keepAlive", 0.10), 0.0) }
    assertTrue(a in 0.95..1.05) // lean bounded to ±maxFraction/2
}
@Test fun within_notEdgePiled_andVaries() {
    val base = 1_800_000L
    val draws = List(10_000) { HumanDelay.jitterWithin(seedB, "webSocket.keepAlive", base, 0.10, random) }
    val atEdge = draws.count { it <= base * 0.9 + 1 || it >= base * 1.1 - 1 }
    assertTrue("too many at the clamp edge: $atEdge", atEdge < draws.size / 20) // < 5%
    assertTrue("too few distinct values", draws.toSet().size >= 50)
}
@Test fun within_clampsExtremeGaussian() {
    assertEquals(900L, HumanDelay.withinMs(1_000, 1.0, -100.0, 0.10)) // floor at base-10%
    assertEquals(1_100L, HumanDelay.withinMs(1_000, 1.0, 100.0, 0.10)) // ceil at base+10%
}
```

- [ ] **Step 2: Implement** `leanFactor`, `withinMs`, and the two `jitterWithin` overloads in `HumanDelay.kt`. Model on the existing `placeFactor`/`waitMs`/`gaussian`: `leanFactor` is `placeFactor`'s log-uniform hash but mapped into `[1 - maxFraction/2, 1 + maxFraction/2]`; `withinMs` computes `baseMs * lean * (1 + gaussian * (maxFraction/4))` then hard-clamps to `[baseMs*(1-maxFraction), baseMs*(1+maxFraction)]` (bounds rounded inward, as `waitMs` does); the no-seed `jitterWithin` delegates to the seeded one with `currentSeed()`. Do not touch existing constants or call sites.

- [ ] **Step 3: Commit**
```bash
git add app/src/main/java/com/grindrplus/core/connections/HumanDelay.kt app/src/test/java/com/grindrplus/core/connections/HumanDelayTest.kt
git commit -m "HumanDelay: clamped seeded jitter (jitterWithin)"
```

---

### Task 2: `KeepAliveWindow` deadline gate

**Files:**
- Create: `app/src/main/java/com/grindrplus/hooks/KeepAliveWindow.kt`
- Test: `app/src/test/java/com/grindrplus/hooks/KeepAliveWindowTest.kt`

**Interfaces:**
- Produces: `class KeepAliveWindow { fun openFor(nowMs: Long, durationMs: Long); fun close(); fun isOpen(nowMs: Long): Boolean }` — no Android types; `@Volatile` deadline so the hook can read it from any thread.

- [ ] **Step 1: Write the failing tests** in `KeepAliveWindowTest.kt`:

```kotlin
@Test fun openThenOpenUntilDeadline() {
    val w = KeepAliveWindow(); w.openFor(1_000, 500)
    assertTrue(w.isOpen(1_000)); assertTrue(w.isOpen(1_499))
    assertFalse(w.isOpen(1_500)); assertFalse(w.isOpen(2_000))
}
@Test fun closeEndsWindow() { val w = KeepAliveWindow(); w.openFor(0, 1_000); w.close(); assertFalse(w.isOpen(10)) }
@Test fun reopenResetsDeadline() { val w = KeepAliveWindow(); w.openFor(0, 100); w.openFor(1_000, 100); assertTrue(w.isOpen(1_050)); assertFalse(w.isOpen(150)) }
@Test fun closedByDefault() { assertFalse(KeepAliveWindow().isOpen(0)) }
```

- [ ] **Step 2: Implement** `KeepAliveWindow` (a nullable `@Volatile deadlineMs`; `isOpen` is `deadlineMs?.let { nowMs < it } ?: false`).

- [ ] **Step 3: Commit**
```bash
git add app/src/main/java/com/grindrplus/hooks/KeepAliveWindow.kt app/src/test/java/com/grindrplus/hooks/KeepAliveWindowTest.kt
git commit -m "Add KeepAliveWindow deadline gate"
```

---

### Task 3: Per-hook default-enabled flag

**Files:**
- Modify: `app/src/main/java/com/grindrplus/utils/Hook.kt`
- Modify: `app/src/main/java/com/grindrplus/utils/HookManager.kt`

**Interfaces:**
- Produces: `abstract class Hook(val hookName: String, val hookDesc: String = "", val defaultOn: Boolean = true)` — existing subclasses (two-arg `super(...)`) keep compiling; `defaultOn` defaults true.
- Consumes: `Config.initHookSettings(name, description, state)` (unchanged signature).

- [ ] **Step 1:** Add `val defaultOn: Boolean = true` as the third `Hook` constructor param.
- [ ] **Step 2:** In `HookManager.registerHooks`, change `Config.initHookSettings(hook.hookName, hook.hookDesc, true)` to pass `hook.defaultOn`.
- [ ] **Step 3: Commit**
```bash
git add app/src/main/java/com/grindrplus/utils/Hook.kt app/src/main/java/com/grindrplus/utils/HookManager.kt
git commit -m "Hooks: per-hook default-enabled flag"
```

(Deliverable verified by the final build + suite; no unit test — hook registration isn't unit-tested in this project.)

---

### Task 4: Optional help tooltip on `TextSetting`

**Files:**
- Modify: `app/src/main/java/com/grindrplus/manager/settings/SettingTypes.kt`
- Modify: `app/src/main/java/com/grindrplus/manager/ui/SettingsScreen.kt`

**Interfaces:**
- Produces: `TextSetting(..., val helpText: String? = null)` — added as a trailing optional field so existing `TextSetting(...)` call sites keep compiling.

- [ ] **Step 1:** Add `val helpText: String? = null` to `TextSetting`.
- [ ] **Step 2:** In `ImprovedTextSetting` (`SettingsScreen.kt`), when `setting.helpText != null`, render a small info/`?` `IconButton` next to the title that shows the text on tap — use Material3 `TooltipBox` + `PlainTooltip` (fall back to a tiny `Dialog`/`DropdownMenu` if `TooltipBox` isn't available in the project's Compose BOM). Title + button sit in a `Row`; the rest of the row is unchanged.
- [ ] **Step 3: Commit**
```bash
git add app/src/main/java/com/grindrplus/manager/settings/SettingTypes.kt app/src/main/java/com/grindrplus/manager/ui/SettingsScreen.kt
git commit -m "Settings: optional help tooltip on TextSetting"
```

(Deliverable verified by the final build; Compose UI isn't unit-tested here. Manual: the `?` shows the tooltip.)

---

### Task 5: Rework and register the `WebSocketAlive` hook

**Files:**
- Modify: `app/src/main/java/com/grindrplus/hooks/WebSocketAlive.kt`
- Modify: `app/src/main/java/com/grindrplus/utils/HookManager.kt`

**Interfaces:**
- Consumes: `HumanDelay.jitterWithin(place, baseMs, maxFraction)` (Task 1); `KeepAliveWindow` (Task 2); `Hook(..., defaultOn = false)` (Task 3).
- Produces (companion consts, referenced by Task 6):
  - `const val KEEP_ALIVE_MINUTES_KEY = "websocket_keep_alive_minutes"`
  - `const val DEFAULT_KEEP_ALIVE_MINUTES = 30`
  - `const val KEEP_ALIVE_MAX_FRACTION = 0.10`
  - `const val KEEP_ALIVE_PLACE = "webSocket.keepAlive"`

- [ ] **Step 1: Register it.** In `HookManager.kt`, uncomment the `import com.grindrplus.hooks.WebSocketAlive` and the `WebSocketAlive()` entry in `hookList`.
- [ ] **Step 2: Default off + consts.** Change the hook's `super(...)` to `super("Keep Alive WebSocket", "...", defaultOn = false)` and add the companion consts above. Keep the existing `hookName` string exactly ("Keep Alive WebSocket") so it matches the catalog owner and the toggle label.
- [ ] **Step 3: Add the window + lifecycle + expiry** in `init()`:
  - Hold a `KeepAliveWindow`, a `@Volatile` captured `WebSocketClientImpl` instance, and a scheduled-expiry handle (`Handler(Looper.getMainLooper())` + `Runnable`), plus a started-activity counter.
  - Register `Application.registerActivityLifecycleCallbacks` on `GrindrPlus.context as Application`, counting `onActivityStarted`/`onActivityStopped`: 1→0 ⇒ `openWindow()`; 0→1 ⇒ `closeWindow()`.
  - **Gate every existing intervention on `window.isOpen(now)`** (using `SystemClock.elapsedRealtime()` as the clock, matching `openFor`): the SafeDK foreground-spoofing (`isInBackground`/`setBackground`/`identifyBackground`/`onActivityStopped`/`onForeground`) returns its spoof only while the window is open, otherwise lets Grindr's real value through; the websocket `disconnect`/`close` BEFORE-block and the `onClosed`/`onFailure` reconnect scheduling run only while the window is open.
  - Capture the client: add an AFTER hook on the client's `onOpen` (or `connect`) that stashes `param.thisObject()`.
  - `openWindow()`: if `isHookEnabled()`, read `Config.get(KEEP_ALIVE_MINUTES_KEY, DEFAULT_KEEP_ALIVE_MINUTES)`, compute `durationMs = HumanDelay.jitterWithin(KEEP_ALIVE_PLACE, minutes * 60_000L, KEEP_ALIVE_MAX_FRACTION)`, `window.openFor(elapsedRealtime, durationMs)`, and schedule `expire()` after `durationMs`.
  - `closeWindow()`: `window.close()` and cancel the scheduled `expire()` (foreground returned — socket is wanted).
  - `expire()`: if still backgrounded, `window.close()`, stop reconnect scheduling, and invoke the captured client's `disconnect()` once via `XposedHelpers.callMethod(client, GrindrNames.name(K.NETWORK_WEB_SOCKET_CLIENT_IMPL_DISCONNECT))` — the window is now closed so the BEFORE-block no longer swallows it. No-op if no client was captured.
  - Keep all existing `GrindrNames.has(...)` guards; if the required names are absent the hook is already `HookGate`-disabled.
- [ ] **Step 4: Commit**
```bash
git add app/src/main/java/com/grindrplus/hooks/WebSocketAlive.kt app/src/main/java/com/grindrplus/utils/HookManager.kt
git commit -m "WebSocketAlive: time-boxed, jittered keep-alive with graceful expiry"
```

(No unit test — this is Xposed glue over Grindr classes; verified by the final build + on-device.)

---

### Task 6: Keep-alive duration setting

**Files:**
- Modify: `app/src/main/java/com/grindrplus/manager/settings/SettingsViewModel.kt`

**Interfaces:**
- Consumes: `TextSetting(..., helpText = ...)` (Task 4); `WebSocketAlive.KEEP_ALIVE_MINUTES_KEY` / `.DEFAULT_KEEP_ALIVE_MINUTES` (Task 5).

- [ ] **Step 1:** Add a `TextSetting` to the `otherSettings` list, modelled exactly on the existing `online_indicator` entry:
  - `id = WebSocketAlive.KEEP_ALIVE_MINUTES_KEY`
  - `title = "Keep Alive WebSocket duration (mins)"`
  - `description = "How long to keep the connection alive after Grindr loses focus (default: 30)"`
  - `value = (Config.get(WebSocketAlive.KEEP_ALIVE_MINUTES_KEY, WebSocketAlive.DEFAULT_KEEP_ALIVE_MINUTES) as Number).toString()`
  - `onValueChange` → `Config.put(key, it.toIntOrNull() ?: DEFAULT_KEEP_ALIVE_MINUTES)`
  - `keyboardType = KeyboardType.Number`
  - `validator` → positive integer ("Duration must be a positive number")
  - `helpText = "Note: Actual value will differ by up to 10% for anti-block purposes."`
- [ ] **Step 2: Commit**
```bash
git add app/src/main/java/com/grindrplus/manager/settings/SettingsViewModel.kt
git commit -m "Settings: Keep Alive WebSocket duration field"
```

---

### Final verification

- [ ] **Run the full unit-test suite once** (user's tests-at-the-end rule): `… ./gradlew --no-daemon "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" :app:testDebugUnitTest` (and the other modules' `testDebugUnitTest` as the project's full run does). Expected: all green, including the new `HumanDelayTest` and `KeepAliveWindowTest` cases. Rerun only failures until green.
- [ ] **Confirm names resolve for 26.0.1:** `HookGate.canRun(table, "Keep Alive WebSocket")` is true on the 149389 table (the required `network.webSocketClientImpl*` keys are present).
- [ ] **On-device (manual, 26.0.1 — no adb here):** the "Keep Alive WebSocket" toggle appears under Manage Hooks, off by default; the duration field appears with the `?` tooltip showing the exact text; with the hook on, backgrounding holds the socket and a message received while backgrounded arrives over the socket (notification carries a real conversation id and quick reply works); after the window the socket drops; returning to foreground before the deadline cancels the drop.
- [ ] **No-attribution check** before any push: `git log origin/master..HEAD --format=%B | grep -ci -E "claude|anthropic|co-authored-by"` → 0.

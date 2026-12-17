# Connection Layer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the mod's blocking manager link and unpaced server calls with a non-blocking, queued manager link, a paced "blend in" server-call line, human-like delays and a lock on the manager, then rewrite every caller (including block alerts) to use them.

**Architecture:** New package `com.grindrplus.core.connections` holds the pieces:
- `ManagerLink`, `ManagerOutbox` and `SettingsCache`, which handle the manager.
- `ServerCallLine`, `CallOutcome` and `CallPriority`, which handle Grindr's servers.
- `HumanDelay` and `DailyFile`, shared helpers.

The manager side gets `CallerGate` and a module-callback channel in AIDL. Block alerts move into `hooks/antiblock/`. Callers stop using `BridgeClient` (now manager-only) and the old fire-and-forget `Client` methods.

**Tech Stack:** Kotlin 2.0.0, AGP 8.10.1, kotlinx.coroutines, OkHttp 4.12, AIDL, Xposed API, JUnit 4 + kotlinx-coroutines-test for JVM unit tests.

**Spec:** `docs/superpowers/specs/2026-12-16-connection-layer-design.md`

## Global Constraints

- minSdk 26, compileSdk 35, Java/JVM target 17. Must work under LSPosed and LSPatch.
- Keep every obfuscated Grindr class/method name as it is today (target Grindr 26.0.1).
- The only allowed wait on Grindr's main thread: `ManagerLink.awaitConnected(1500)` once in `GrindrPlus.init`.
- Fixed internal timings: manager bind timeout 5000 ms; manager reconnect backoff 2000 ms doubling to 60000 ms, no randomness.
- Server line timings: startup hold 15000 ms or until the first `/cascade` response; spacing 2500 ms base; background shelf life 60000 ms; backoff 30000 ms doubling to 600000 ms; 401 stops the line until `resume()`.
- `HumanDelay.jitter(base)` returns a value in `[0.8*base, 1.3*base]`, median within 5% of `base`. Every delay in account traffic uses it. Nothing calls `Thread.sleep`.
- Own-action memory lasts 60000 ms.
- No tests run until all three tasks are merged. Then run everything once and rerun only failures.
- Commit messages: plain, with no `Co-Authored-By` or other AI attribution lines. Never push.
- New test dependencies (Task 1 adds them): `testImplementation("junit:junit:4.13.2")`, `testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")`, `testImplementation("org.json:json:20240303")`. Tests live in `app/src/test/java/...`.

## Review Focus

1. **Manager killed mid-session.** Block alerts queue up and are delivered exactly once, in order, after reconnect, even if Grindr was closed in between. Owner: Task 1, test `outbox_durableMessagesSurviveReloadAndKeepOrder`.
2. **First-ever launch with no saved settings and the manager unreachable.** Grindr starts on defaults without crashing or waiting more than 1.5 s, and doesn't send settings to the manager until it has live settings. Owner: Task 1, test `config_defaultsSourceNeverSendsToManager`.
3. **Logged out (401) mid-session.** Pending calls return `null`, nothing crashes, and calls flow again after `resume()`. Owner: Task 2, test `line_401StopsUntilResume`.
4. **A clone, or an impostor using a clone's name.** A clone signed with the manager key is allowed; the same package name with another signature is refused. Owner: Task 1, test `gate_rejectsKnownNameWithWrongCert`.
5. **Background block check with an empty chat list, unknown own ID, or a failed lookup.** No alert and no crash. A visible profile never produces an "unblocked" alert from this path. Owner: Task 3, tests `snapshot_unknownMyIdYieldsNothing` and `decide_unknownLookupNeverAlerts`.

---

### Execution layout

Run Tasks 1, 2 and 3 in parallel, each in its own git worktree branched from `connection-layer`, at **high** reasoning. Their files don't overlap. Code against the other tasks' Interfaces blocks below even before they exist, since nothing compiles until the merge. Task 4 (merge, build, test, fix) is done by the main session, not another subagent.

| Task | Owns these files (no one else edits them) |
|---|---|
| 1 Manager link | `GrindrPlus.kt`, `XposedLoader.kt`, `core/Config.kt`, `core/Logger.kt`, `bridge/*`, `aidl/**`, `hooks/StatusDialog.kt`, `manager/**`, `AndroidManifest.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml`, new `core/connections/{ManagerLink,ManagerOutbox,SettingsCache}.kt` |
| 2 Server line + delays | `core/http/Client.kt`, `core/Utils.kt`, `commands/*`, `hooks/{QuickBlock,AssignmentsInterceptor,UnlimitedAlbums}.kt`, `tasks/AlwaysOnline.kt`, `utils/{Task,TaskManager,TaskScheduler}.kt` (TaskScheduler at `core/TaskScheduler.kt`), new `core/connections/{HumanDelay,ServerCallLine,DailyFile}.kt` |
| 3 Block alerts | `hooks/AntiBlock.kt` (replaced), new `hooks/antiblock/*`, `docs/patches/anti_block.md` |

---

### Task 1: Manager link, settings copy, outbox, lock-down, analytics removal

**Files:**
- Create: `app/src/main/java/com/grindrplus/core/connections/ManagerLink.kt`, `ManagerOutbox.kt`, `SettingsCache.kt`; `app/src/main/java/com/grindrplus/bridge/CallerGate.kt`; `app/src/main/aidl/com/grindrplus/bridge/IModuleCallback.aidl`
- Modify: `GrindrPlus.kt`, `core/Config.kt`, `core/Logger.kt`, `bridge/BridgeService.kt`, `bridge/BridgeClient.kt` (manager-only from now on), `aidl/.../IBridgeService.aidl`, `hooks/StatusDialog.kt`, `manager/MainActivity.kt`, `manager/installation/Installation.kt`, `manager/settings/SettingsViewModel.kt`, `AndroidManifest.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml`
- Delete: `bridge/ForceStartActivity.kt`
- Test: `app/src/test/java/com/grindrplus/core/connections/ManagerOutboxTest.kt`, `SettingsCacheTest.kt`, `app/src/test/java/com/grindrplus/bridge/CallerGateTest.kt`, `app/src/test/java/com/grindrplus/core/ConfigSourceTest.kt`

**Interfaces:**
- Consumes (Task 2): `HumanDelay`, `DailyFile(url: String, cacheFile: File, maxAgeMs: Long = 86_400_000)` with `suspend fun get(): String?`, `ServerCallLine(scope: CoroutineScope)` with `markAppSettled()` and `resume()`, `Client(interceptor: Interceptor, line: ServerCallLine)` with `suspend fun getOwnProfileId(): String?`. Consumes (Task 3): `BlockAlerts.start()` (call once from init, after hooks).
- Produces:
  - `sealed class OutboxMessage` with `durable: Boolean`:
    - `BlockEvent(profileId: String, displayName: String, isBlock: Boolean, packageName: String)` (durable)
    - `TaskRun(taskId: String, success: Boolean, error: String?, durationMs: Long)` (durable)
    - `Notification(title: String, message: String, notificationId: Int, channelId: String, channelName: String, channelDescription: String, actionLabels: List<String> = emptyList(), actionIntents: List<String> = emptyList(), actionData: List<String> = emptyList())` (durable)
    - `SettingsSave(json: String)` (not durable, merged)
    - `LogLine(level: String, source: String, message: String, hookName: String?)` and `RawLog(content: String)` (not durable, droppable)
  - `class ManagerOutbox(durableFile: File, maxLogLines: Int = 500)`: `fun add(message: OutboxMessage)`, `fun drainTo(send: (OutboxMessage) -> Boolean)` (stops at the first `false` and keeps that message and the rest), `fun pendingCount(): Int`. Durable entries are stored as JSON lines.
  - `class SettingsCache(file: File)`: `fun read(): JSONObject?`, `fun write(json: JSONObject)` (temp file + rename).
  - `class ManagerLink(context: Context, scope: CoroutineScope, cache: SettingsCache, outbox: ManagerOutbox)`:
    - `fun start()`, `fun awaitConnected(timeoutMs: Long): Boolean`, `val isConnected: Boolean`
    - `fun onConnected(listener: () -> Unit)`
    - `fun settings(): JSONObject?` (live from the manager, which also refreshes the cache; otherwise the cache; never waits on the main thread)
    - `fun saveSettings(json: JSONObject)`, `fun send(message: OutboxMessage)`
    - `fun isLSPosed(): Boolean` (cached last answer, default `false`)
    - `fun oneTimeInstructions(packageName: String): OneTimeInstructions?` (`data class OneTimeInstructions(val regenAndroidId: Boolean, val forcedLocation: String)`; null when not connected)
    - `fun deleteForcedLocation(packageName: String)` (queued)
  - `GrindrPlus.managerLink: ManagerLink` (module only); `GrindrPlus.serverLine: ServerCallLine`. `GrindrPlus.bridgeClient` stays for the manager process only.
  - `enum class SettingsSource { LIVE, SAVED_COPY, DEFAULTS }`; `interface SettingsBackend { fun load(): Pair<JSONObject?, SettingsSource>; fun save(json: JSONObject) }`; `Config.initialize(packageName: String?, backend: SettingsBackend)`; `Config.source: SettingsSource`; `Config.reloadFromManager()`.
  - `object CallerGate`: `fun isAllowed(isOwnUid: Boolean, callerPackages: List<String>, callerCertSha1s: Set<String>, allowedPackages: Set<String>, trustedCertSha1s: Set<String>): Boolean` (pure), `fun enforce(context: Context)` (throws `SecurityException`). Lowercase hex, no colons.
  - AIDL additions to `IBridgeService`: `void registerModuleCallback(String packageName, IModuleCallback callback); void requestTaskRun(String packageName, String taskId);`. New `oneway interface IModuleCallback { void runTask(String taskId); }`.

- [ ] **Step 1: Write the tests (don't run them)**

```kotlin
// ManagerOutboxTest
@Test fun outbox_durableMessagesSurviveReloadAndKeepOrder()  // add BlockEvent A, TaskRun B, LogLine C; new ManagerOutbox(sameFile) drains [A, B] in order; C is gone
@Test fun outbox_failedSendKeepsMessageAndRest()             // drainTo returns false on 2nd → pendingCount()==2; next drain starts at that message
@Test fun outbox_settingsSavesMerge()                        // add SettingsSave("1"), SettingsSave("2") → drained once with json=="2"
@Test fun outbox_dropsOldestLogLinesNeverAlerts()            // maxLogLines=3, add 5 LogLines + 1 BlockEvent → drains BlockEvent + last 3 LogLines
// SettingsCacheTest
@Test fun cache_roundTrip()                                  // write {"a":1} → read().getInt("a")==1
@Test fun cache_corruptFileReadsNull()                       // file holds "{oops" → read()==null
// CallerGateTest  (trusted = {"aa11"}, allowed = {"com.grindrapp.android","com.grindrapp.android.clone1"})
@Test fun gate_allowsOwnUid()                                // isOwnUid=true, no packages → true
@Test fun gate_allowsCloneWithManagerCert()                  // ["com.grindrapp.android.clone1"], {"aa11"} → true
@Test fun gate_rejectsKnownNameWithWrongCert()               // ["com.grindrapp.android"], {"bb22"} → false
@Test fun gate_rejectsUnknownPackage()                       // ["com.evil"], {"aa11"} → false
// ConfigSourceTest (fake SettingsBackend recording save calls)
@Test fun config_defaultsSourceNeverSendsToManager()         // backend.load()=(null,DEFAULTS); Config.put("x",1) → backend.save never called
@Test fun config_savedCopyServesReadsButDoesNotSend()        // load=({"clones":{"pkg":{"x":5}}},SAVED_COPY) → get("x",0)==5; put → no save
@Test fun config_liveSourceSends()                           // load=(…,LIVE); put → save called once
```

- [ ] **Step 2: Build the manager-side lock.** Write `CallerGate.isAllowed`/`enforce`:
  - `enforce` gets the caller from `Binder.getCallingUid()` and passes `Process.myUid() == uid`, `packageManager.getPackagesForUid(uid)`, and each package's signing cert SHA-1s (`GET_SIGNING_CERTIFICATES` on API 28+, `GET_SIGNATURES` below that).
  - `allowedPackages` is `com.grindrapp.android` plus `AppCloneUtils.getExistingClones(context)`.
  - `trustedCertSha1s` is the SHA-1 of the manager keystore's certificate (via `KeyStoreUtils`) plus Grindr's official `823f5a17c33b16b4775480b31607e7df35d67af8`.
  - Call `CallerGate.enforce(this)` first in every `IBridgeService.Stub` method. `requestTaskRun` additionally requires `isOwnUid`.
  - Keep a `RemoteCallbackList<IModuleCallback>` keyed by package. `requestTaskRun` calls `runTask` on that package's callback.
  - In the manifest, delete `ForceStartActivity` and the service's `GET_CONTENT` intent-filter. Delete `ForceStartActivity.kt`.
  - `SettingsViewModel` uses `GrindrPlus.bridgeClient.requestTaskRun(packageName, taskId)` instead of the broadcast. Add that method to `BridgeClient`, which is now used only by the manager app.
- [ ] **Step 3: Remove analytics.** Delete the Plausible setup and all `plausible?.` calls (`MainActivity`, `Installation`). Remove `libs.plausible.android.sdk` from `build.gradle.kts` and its entries in `libs.versions.toml`. Add the three test dependencies listed under Global Constraints.
- [ ] **Step 4: Write `SettingsCache`, `ManagerOutbox`, `ManagerLink`.**
  - `ManagerLink` keeps a single connection state (disconnected, connecting or connected) on one background worker.
  - Binds with an `Executor`-based `bindService` on API 29+ and a `HandlerThread` below that. Callbacks never land on the main looper.
  - Bind timeout 5000 ms; on timeout it unbinds and resets. Reconnect backoff 2000 ms doubling to 60000 ms.
  - Tries `startForegroundService` once inside `try`. There is no activity fallback.
  - On connect: refresh the cache from `getConfig`, cache `isLSPosed`, register the `IModuleCallback`, run `onConnected` listeners, then drain the outbox. Send failures (`RemoteException`/`DeadObjectException`) trigger a reconnect.
  - `awaitConnected` waits on a latch and is safe on the main thread.
- [ ] **Step 5: Rewire `Config` and `Logger`.**
  - `Config` gets the `SettingsBackend` seam. The module backend wraps `ManagerLink` (LIVE when connected, SAVED_COPY from the cache, DEFAULTS otherwise). The manager-process backend wraps `BridgeClient` as today.
  - Sends happen only when `source == LIVE`. `reloadFromManager()` replaces local settings with live ones, then calls `hookManager.registerHooks(init = false)` to re-add missing hook entries.
  - In the module, `Logger` sends `LogLine`/`RawLog` through `managerLink.send`.
- [ ] **Step 6: Rewrite `GrindrPlus.init` and `StatusDialog`.** In order:
  1. Create the cache (`filesDir/grindrplus_settings.json`) and outbox (`filesDir/grindrplus_outbox.jsonl`).
  2. `managerLink.start()`, then `awaitConnected(1500)`.
  3. `Config.initialize(packageName, moduleBackend)`.
  4. Register `managerLink.onConnected`:
     - `Config.reloadFromManager()`
     - apply `oneTimeInstructions` the same way the old regen-ID/forced-location code did
  5. Hooks.
  6. `serverLine = ServerCallLine(ioScope)` and `httpClient = Client(Interceptor(...), serverLine)` inside the instance callbacks. Call `serverLine.resume()` each time the user-session callback fires again.
  7. `fetchOwnUserId` → `httpClient.getOwnProfileId()`.
  8. Spline through `DailyFile(splineDataEndpoint, filesDir/"spline.json")` on `ioScope`.
  9. `BlockAlerts.start()`.

  Also:
  - Delete `setupTaskTriggerReceiver`. Module callback `runTask` → `taskManager.triggerTask`.
  - Replace `bridgeClient.isLSPosed()`/`isConnected()` in `GrindrPlus.kt` and `StatusDialog` with `managerLink.isLSPosed()`/`isConnected`.
  - Remove `shouldTriggerAntiblock` and `blockCaller` from `GrindrPlus` (Task 3 replaces them).
  - `commands/Location.kt` uses `managerLink.deleteForcedLocation` (Task 2 owns that file and makes that one-line change).
- [ ] **Step 7: Commit**

```bash
git add -A && git commit -m "Manager link: non-blocking connection, saved settings, outbox, caller lock; remove analytics"
```

---

### Task 2: Paced server-call line, human-like delays, caller rewrite

**Files:**
- Create: `app/src/main/java/com/grindrplus/core/connections/HumanDelay.kt`, `ServerCallLine.kt`, `DailyFile.kt`
- Modify: `core/http/Client.kt`, `core/Utils.kt`, `commands/Profile.kt`, `commands/Location.kt`, `commands/*` (any other `httpClient`/`Thread.sleep` use), `hooks/QuickBlock.kt`, `hooks/AssignmentsInterceptor.kt`, `hooks/UnlimitedAlbums.kt` (its single `httpClient.sendRequest` only), `tasks/AlwaysOnline.kt`, `utils/Task.kt`, `utils/TaskManager.kt`
- Test: `app/src/test/java/com/grindrplus/core/connections/HumanDelayTest.kt`, `ServerCallLineTest.kt`, `DailyFileTest.kt`

**Interfaces:**
- Consumes (Task 1): `GrindrPlus.managerLink.send(OutboxMessage.TaskRun(...))`, `GrindrPlus.managerLink.deleteForcedLocation(pkg)`, `GrindrPlus.serverLine`. Consumes (Task 3): `OwnActions.noteBlockChange(profileId: String)`.
- Produces:
  - `object HumanDelay`: `fun jitter(baseMs: Long, random: Random = Random.Default): Long`, `suspend fun pause(baseMs: Long)`.
  - `enum class CallPriority { USER, BACKGROUND }`; `data class CallOutcome<T>(val status: Int, val value: T?)`.
  - `data class LineTimings(val startupHoldMs: Long = 15_000, val spacingMs: Long = 2_500, val backgroundShelfLifeMs: Long = 60_000, val backoffStartMs: Long = 30_000, val backoffMaxMs: Long = 600_000)`.
  - `class ServerCallLine(scope: CoroutineScope, timings: LineTimings = LineTimings(), clock: () -> Long = System::currentTimeMillis, random: Random = Random.Default)`:
    - `suspend fun <T> call(priority: CallPriority, dedupeKey: String? = null, request: suspend () -> CallOutcome<T>): T?` (`null` when dropped or stopped)
    - `fun markAppSettled()`, `fun resume()`
  - `class DailyFile(url: String, cacheFile: File, maxAgeMs: Long = 86_400_000, fetch: (String) -> String? = ::okHttpGet)` with `suspend fun get(): String?` (fresh cache, else fetch and save, else stale cache).
  - `Client(interceptor: Interceptor, line: ServerCallLine)`, all `suspend`, no toasts inside (callers toast), DB reflection kept inside:
    - `blockUser(profileId: String, reflectInDb: Boolean = true): Boolean`, `unblockUser(...): Boolean` (both call `OwnActions.noteBlockChange` before sending)
    - `favorite(profileId: String, reflectInDb: Boolean = true): Boolean`, `unfavorite(...): Boolean`
    - `updateLocation(geohash: String): Boolean`, `reportUser(profileId: String, reason: String): Boolean`
    - `addProfileNote(profileId: String, notes: String, phoneNumber: String): Boolean`
    - `fetchCascade(...)` (same return as today)
    - `getBlocks(): List<String>`, `getFavorites(): List<Triple<String, String, String>>`
    - `getOwnProfileId(): String?`
    - `getProfile(profileId: String, priority: CallPriority): ProfileLookup`
    - `sealed class ProfileLookup { data class Visible(val displayName: String); object NotVisible; object Unknown }`. NotVisible means 200 with an empty `profiles` array, or 403/404. Unknown covers everything else, including a dropped call.
    - User actions use `USER`; `getProfile` from block alerts and `fetchCascade` from AlwaysOnline use `BACKGROUND`, with dedupe key `"profile:$id"` or `"cascade"`.
    - `sendRequest` stays as the raw OkHttp call used inside line requests.

- [ ] **Step 1: Write the tests (don't run them)**

```kotlin
// HumanDelayTest
@Test fun jitter_staysWithinBounds()        // 10_000 draws of jitter(10_000) all in 8_000..13_000
@Test fun jitter_medianNearBase()           // median of 10_000 draws within 9_500..10_500
@Test fun jitter_variesBetweenCalls()       // ≥ 50 distinct values in 100 draws
// ServerCallLineTest (runTest, StandardTestDispatcher, clock = testScheduler.currentTime)
@Test fun line_holdsUntilSettledOrTimeout()  // call issued at t=0 runs at t>=15_000; with markAppSettled() at t=1_000 it runs at ~1_000
@Test fun line_spacesCalls()                 // 3 USER calls after settle: consecutive start gaps each in 2_000..3_250
@Test fun line_userBeforeBackground()        // queue BG then USER while busy → USER runs first
@Test fun line_dropsStaleBackground()        // BG queued behind 429 backoff of 30_000 → returns null; USER still runs
@Test fun line_mergesDuplicates()            // two BG calls dedupeKey "profile:1" → request lambda invoked once, both callers get same value
@Test fun line_backsOffOn429()               // first call outcome 429 → next call starts ≥ 24_000 later
@Test fun line_401StopsUntilResume()         // outcome 401 → pending call returns null; new call returns null; after resume() a call runs
// DailyFileTest (fake fetch counting calls, temp dir, controllable clock via file mtime)
@Test fun daily_usesFreshCacheWithoutFetching()
@Test fun daily_fetchesWhenStaleAndSaves()
@Test fun daily_fallsBackToStaleCacheWhenFetchFails()
```

- [ ] **Step 2: Write `HumanDelay`** as a clamped log-normal around `base` (sigma ≈ 0.12), clamped to `[0.8*base, 1.3*base]`.
- [ ] **Step 3: Write `ServerCallLine` and `DailyFile`.**
  - The line runs one coroutine worker over a priority queue.
  - Every gap between calls uses `HumanDelay.jitter`, and so do backoff waits.
  - Merged duplicates share one `CompletableDeferred`.
- [ ] **Step 4: Rewrite `Client`** to the interface above. Delete both `Thread.sleep(500)` blocks and every `shouldTriggerAntiblock` use.
- [ ] **Step 5: Rewrite callers** to launch on `GrindrPlus.executeAsync` (or an existing coroutine) and toast on the result:
  - `commands/Profile.kt`: `block`, `unblock`, `favorite`, `unfavorite` (unfavorite-all pauses with `HumanDelay.pause(1000)` between items), `blocks`, `clear` (its three 200 ms pauses become `HumanDelay.pause(200)`), `report`.
  - `commands/Location.kt`: `updateLocation`, `deleteForcedLocation`.
  - `core/Utils.kt` favorites and blocks import: `HumanDelay.pause(threshold)` in place of `Thread.sleep(threshold)`.
  - `QuickBlock`.
  - `UnlimitedAlbums.handleGetAlbum`: wrap its call in `serverLine.call(USER, "album:$albumId")` via `runBlocking`, as the surrounding code already does. No other album changes.
- [ ] **Step 6: Tasks, intervals and the live connection.**
  - `Task.start`/`TaskManager.startPeriodicTask` wait `HumanDelay.jitter(initialDelayMillis)` first, then `HumanDelay.jitter(intervalMillis)` before each run. Change the `TaskScheduler.periodic` call site, or add a jittered variant, to do that.
  - Task results go through `managerLink.send(OutboxMessage.TaskRun(...))`.
  - `AlwaysOnline` uses `fetchCascade` at `BACKGROUND` priority.
  - `AssignmentsInterceptor`: delete the `Thread.sleep(15_000)` block and the unused backoff-field code. Call `GrindrPlus.serverLine.markAppSettled()` the first time a `/cascade` response passes through, behind an initialized check.
- [ ] **Step 7: Commit**

```bash
git add -A && git commit -m "Paced server-call line with human-like delays; rewrite server callers"
```

---

### Task 3: Block alerts on the new layer

**Files:**
- Replace: `app/src/main/java/com/grindrplus/hooks/AntiBlock.kt` (the hook class stays named `AntiBlock`, same hook name and description)
- Create: `app/src/main/java/com/grindrplus/hooks/antiblock/OwnActions.kt`, `ConversationSnapshot.kt`, `BlockAlerts.kt`
- Modify: `docs/patches/anti_block.md`
- Test: `app/src/test/java/com/grindrplus/hooks/antiblock/OwnActionsTest.kt`, `ConversationSnapshotTest.kt`, `BlockDecisionTest.kt`

**Interfaces:**
- Consumes (Task 1): `GrindrPlus.managerLink.send(OutboxMessage.BlockEvent(...))`, `OutboxMessage.Notification(...)` (same ids, channels and texts as today's `AntiBlock`), `GrindrPlus.myProfileId`, `GrindrPlus.serverNotifications`. Consumes (Task 2): `GrindrPlus.httpClient.getProfile(id, CallPriority.BACKGROUND)` returning `ProfileLookup`.
- Produces:
  - `object OwnActions { var clock: () -> Long }` (tests replace `clock`), with:
    - `fun noteConversationsDeleted(ids: Collection<String>)`
    - `fun noteBlockChange(profileId: String)`
    - `fun noteBulkDelete()` (explains everything for 60000 ms; used when the delete call's argument isn't a list of strings)
    - `fun explains(profileId: Long, conversationId: String?): Boolean`
  - `object ConversationSnapshot`: `fun partners(conversationIds: List<String>, myId: Long?): Set<Long>` (1:1 ids `"a:b"` only; empty when `myId` is null), `fun vanished(previous: Set<Long>, current: Set<Long>): Set<Long>`.
  - `class SnapshotStore(file: File)`: `fun read(): Snapshot?`, `fun write(s: Snapshot)`, with `data class Snapshot(val partners: Set<Long>, val alerted: Set<Long>)`.
  - `enum class BlockDecision { ALERT_BLOCKED, ALERT_UNBLOCKED, NOTHING }`; `fun decide(lookup: ProfileLookup, fromLiveEvent: Boolean, alreadyAlerted: Boolean): BlockDecision`:
    - `NotVisible` → ALERT_BLOCKED unless already alerted
    - `Visible` → ALERT_UNBLOCKED only when `fromLiveEvent`
    - `Unknown` → NOTHING
  - `object BlockAlerts`: `fun start()`. It collects `chat.v1.conversation.delete` live events and runs the background check on activity resume, at most once per 120000 ms, plus once 20000 ms after start. It reads `SELECT conversation_id FROM chat_conversations` and the `blocks` table through `DatabaseHelper`, on IO.

- [ ] **Step 1: Write the tests (don't run them)**

```kotlin
// OwnActionsTest (clock controllable)
@Test fun own_explainsDeletedConversationFor60s()   // noteConversationsDeleted(["1:2"]) → explains(2,"1:2") true at +59_000, false at +61_000
@Test fun own_explainsOwnBlockChange()              // noteBlockChange("5") → explains(5,null) true
@Test fun own_bulkDeleteExplainsAnything()          // noteBulkDelete() → explains(9,"1:9") true
@Test fun own_unrelatedNotExplained()               // nothing noted → explains(3,"1:3") false
// ConversationSnapshotTest
@Test fun snapshot_extractsOneToOnePartners()       // ["1:2","3:1","group-abc","4:5"], myId=1 → {2,3}
@Test fun snapshot_unknownMyIdYieldsNothing()       // myId=null → emptySet
@Test fun snapshot_vanished()                       // prev {2,3,4}, cur {3} → {2,4}
@Test fun store_roundTrip()                         // write Snapshot({2},{4}) → read equals
// BlockDecisionTest
@Test fun decide_notVisibleAlertsBlocked()          // (NotVisible, false, false) → ALERT_BLOCKED
@Test fun decide_alreadyAlertedIsNothing()          // (NotVisible, true, true) → NOTHING
@Test fun decide_visibleFromBackgroundIsNothing()   // (Visible("x"), false, false) → NOTHING
@Test fun decide_visibleFromLiveEventUnblocked()    // (Visible("x"), true, false) → ALERT_UNBLOCKED
@Test fun decide_unknownLookupNeverAlerts()         // (Unknown, true, false) → NOTHING
```

- [ ] **Step 2: Write `OwnActions`, `ConversationSnapshot`/`SnapshotStore` (file `filesDir/grindrplus_chat_partners.json`) and `decide`.**
- [ ] **Step 3: Rewrite the `AntiBlock` hook.**
  - Keep the same obfuscated targets and `force_old_anti_block_behavior` branch.
  - Delete the global flag, `blockCaller`, and every `Thread.sleep`.
  - Unblock view model `T` (BEFORE) → `OwnActions.noteBulkDelete()`.
  - `yx.c#b` (BEFORE): if `args[0]` is a `List` of `String`, call `noteConversationsDeleted`; otherwise `noteBulkDelete()`.
  - `tn.c#b` no longer blocks deletes on a flag. It only lets the app's own delete proceed.
  - The `ConversationDeleteNotification` constructor still empties the list for deletes `OwnActions` can't explain, so the chat stays visible as today.
  - `init()` calls nothing network-related. `BlockAlerts.start()` is called by Task 1 from `GrindrPlus.init`, and does nothing if the hook is disabled.
- [ ] **Step 4: Write `BlockAlerts`.**
  - **Live path:** partner id from the event → skip if `OwnActions.explains`, or if the partner is in `blocks` → `getProfile` → `decide(fromLiveEvent = true)`.
  - **Background path:** current partners → `vanished(previous, current)` → for each, apply the same skips → `decide(fromLiveEvent = false)`. Write the new snapshot. Remove a partner from `alerted` when it reappears.
  - **Alerts:** a `BlockEvent` plus a `Notification` (or a toast when `anti_block_use_toasts`), with the same texts, ids and channels as today. Add the id to `alerted`.
- [ ] **Step 5: Update `docs/patches/anti_block.md`** with the two paths and the 60 s own-action rule.
- [ ] **Step 6: Commit**

```bash
git add -A && git commit -m "Block alerts: own-action tracking, background detection, no sleeps"
```

---

### Task 4: Merge, build, test (main session)

- [ ] **Step 1:** Merge the three worktree branches into `connection-layer`; resolve conflicts, if any, in favor of each task's owned files.
- [ ] **Step 2:** Ensure `local.properties` has `sdk.dir` (Android SDK at `%LOCALAPPDATA%\Android\Sdk`). Run `./gradlew assembleDebug`. Expected: BUILD SUCCESSFUL. Fix compile errors where tasks met.
- [ ] **Step 3:** Run `./gradlew testDebugUnitTest` once. Expected: all tests listed above pass. Fix failures, then rerun only the failed test classes.
- [ ] **Step 4:** Check `grep -rn "Thread.sleep\|shouldTriggerAntiblock\|plausible\|TRIGGER_TASK\|ForceStartActivity" app/src/main`. Expected: no matches.
- [ ] **Step 5:** Commit the fixes with no attribution lines. Don't push.

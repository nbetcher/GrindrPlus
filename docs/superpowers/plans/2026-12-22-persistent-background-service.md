# Persistent Background Service Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The manager's background service starts with the phone and after an update, comes back when Android stops it, and logs why it ended.

**Architecture:** All decisions are pure functions in `ServiceRules.kt`. `ServiceKeeper` carries them out in the manager (start, exact alarm, exit records) for two new receivers, `BridgeService`, `MainActivity` and the settings switch. On Grindr's side `ManagerLink` repeats its existing start command when Grindr comes to the front.

**Tech Stack:** Kotlin, Android (min 26, target 34, compile 35), JUnit 4, org.json. No new libraries.

**Spec:** `docs/superpowers/specs/2026-12-22-persistent-background-service-design.md` (approved 2026-12-22)

## Global Constraints

- Never ask for or use the "Unrestricted" battery mode. No wakeup alarms: `ELAPSED_REALTIME` only.
- The check runs about every 15 minutes, only looks and starts, uses no network and writes no settings.
- Force Stop is respected; "Stop" in the active apps list keeps the service off until Grindr or GrindrPlus is opened or the phone restarts.
- `keep_service_running` defaults to `true`; an unreadable settings file counts as on.
- No new AIDL call; it must work with an older manager and an older patched Grindr.
- User texts are plain English, exactly as written here. No AI attribution anywhere. Nothing is pushed.
- **Tests at the end (owner's rule, replaces the usual run-it-now steps):** write each test with its task, run nothing until "Final verification", then rerun only failures. Do not build or test before the owner has said so.

## Review Focus

1. **"Stop" is forgotten after a few hours.** Every check starts the process, and each of those processes leaves its own exit record, pushing the "Stop" record out of Android's short list. Expected: it stays off. Test in Task 1 (`stopStaysKnownWhenItsRecordIsGone`).
2. **Settings file missing, damaged, or storage not ready right after boot.** Expected: the service starts. Test in Task 1 (`keepRunningDefaultsToOn`).
3. **The phone's clock jumps back.** Expected: exit records are neither logged forever nor lost for good. Test in Task 1 (`clockSetBackLogsAgainFromNow`).
4. **Android refuses the exact alarm or the start.** Expected: a log line, an ordinary alarm instead, no crash. Test in Task 1 for the choice of alarm (`alarmKindFollowsThePermission`); Task 2 catches the calls.
5. **The disguise is switched while the service runs.** Expected: the permanent notification changes at once. Test in Task 1 for the text (`notificationHidesTheNameWhileDisguised`); Task 2 re-posts it.

## Setup

- [ ] **Step 1: Branch** `git switch -c 2026-12-22-persistent-background-service` from `master`.
- [ ] **Step 2: Commit the finished status bar icon first,** because it touches the same files: `AndroidManifest.xml`, `BridgeService.kt`, `PushNotifs.kt`, `InstallPrompt.kt`, `StatusBarIcon.kt`, `ic_stat_grindrplus.xml`. Message: `Status bar icon made from the GrindrPlus logo, set in the manifest`. Leave out `CLAUDE.md`, `build-*.log` and `docs/releases/`.

---

### Task 1: The rules

**Files:**
- Create: `app/src/main/java/com/grindrplus/bridge/ServiceRules.kt`
- Test: `app/src/test/java/com/grindrplus/bridge/ServiceRulesTest.kt`

**Interfaces:**
- Consumes: nothing. No Android types in this file.
- Produces (all `internal`, package `com.grindrplus.bridge`):

```kotlin
enum class StartTrigger { BOOT, UPDATE, CHECK, MANAGER_OPENED }
data class ExitRecord(val time: Long, val reason: Int, val importance: Int, val text: String)
enum class AlarmKind { EXACT, ORDINARY }

object ServiceRules {
    const val CHECK_EVERY_MS = 15 * 60_000L
    const val SWITCH_KEY = "keep_service_running"
    fun shouldStart(trigger: StartTrigger, keepRunning: Boolean, inForeground: Boolean, stoppedByUser: Boolean): Boolean
    fun foregroundOnBind(keepRunning: Boolean, stoppedByUser: Boolean): Boolean
    fun keepRunning(settingsText: String?): Boolean
    fun isUserStop(record: ExitRecord): Boolean
    fun stoppedByUser(alreadyMarked: Boolean, clearedAt: Long, records: List<ExitRecord>): Boolean
    fun toLog(records: List<ExitRecord>, lastLogged: Long, now: Long): List<ExitRecord>
    fun exitLine(record: ExitRecord, time: String): String
    fun alarmKind(mayBeExact: Boolean): AlarmKind
    fun notificationText(disguised: Boolean): Pair<String, String>
}
```

- [ ] **Step 1: Write the tests**

```kotlin
class ServiceRulesTest {
    private fun stop(time: Long) = ExitRecord(time, 10, 125, "fully stop com.grindrplus/0 by user request")
    private fun killed(time: Long, reason: Int = 13) = ExitRecord(time, reason, 400, "too many cached")

    @Test fun startsForEveryTriggerWhenItIsMissing() =
        StartTrigger.values().forEach { assertTrue(ServiceRules.shouldStart(it, true, false, false)) }

    @Test fun neverStartsWithTheSwitchOffOrWhenItAlreadyRuns() = StartTrigger.values().forEach {
        assertFalse(ServiceRules.shouldStart(it, false, false, false))
        assertFalse(ServiceRules.shouldStart(it, true, true, false))
    }

    @Test fun afterStopOnlyABootOrOpeningTheAppStartsIt() {
        val started = StartTrigger.values().filter { ServiceRules.shouldStart(it, true, false, true) }
        assertEquals(listOf(StartTrigger.BOOT, StartTrigger.MANAGER_OPENED), started)
    }

    @Test fun aBindEntersTheForegroundUnlessTheUserStoppedIt() {
        assertTrue(ServiceRules.foregroundOnBind(true, false))
        assertFalse(ServiceRules.foregroundOnBind(true, true))
        assertTrue(ServiceRules.foregroundOnBind(false, true)) // switch off: as before
    }

    @Test fun keepRunningDefaultsToOn() {
        for (text in listOf(null, "", "{}", "{\"keep_ser", "{\"keep_service_running\":null}")) assertTrue(ServiceRules.keepRunning(text))
        assertTrue(ServiceRules.keepRunning("{\"keep_service_running\":true}"))
        assertFalse(ServiceRules.keepRunning("{\"keep_service_running\":false}"))
    }

    @Test fun onlyTheStopButtonCountsAsStop() {
        assertTrue(ServiceRules.isUserStop(stop(1)))
        assertFalse(ServiceRules.isUserStop(ExitRecord(1, 10, 125, "remove task")))
        assertFalse(ServiceRules.isUserStop(ExitRecord(1, 10, 125, "a text from a newer Android")))
        assertFalse(ServiceRules.isUserStop(ExitRecord(1, 13, 125, "fully stop com.grindrplus/0 by user request")))
    }

    @Test fun stopCountsUntilItIsCleared() {
        assertTrue(ServiceRules.stoppedByUser(false, 100, listOf(killed(300), stop(200))))
        assertFalse(ServiceRules.stoppedByUser(false, 250, listOf(killed(300), stop(200))))
    }

    @Test fun stopStaysKnownWhenItsRecordIsGone() =
        assertTrue(ServiceRules.stoppedByUser(true, 100, listOf(killed(900), killed(800))))

    @Test fun logsNewExitsOldestFirstFiveAtMost() {
        val records = (1L..9L).map { killed(it * 10) }.reversed()
        assertEquals(listOf(50L, 60L, 70L, 80L, 90L), ServiceRules.toLog(records, 20, 1000).map { it.time })
        assertEquals(emptyList<ExitRecord>(), ServiceRules.toLog(records, 90, 1000))
    }

    /** A "last logged" time in the future means the clock was wrong then: it doesn't count. */
    @Test fun clockSetBackLogsAgainFromNow() =
        assertEquals(listOf(10L), ServiceRules.toLog(listOf(killed(10)), 5000, 100).map { it.time })

    @Test fun exitLinesUsePlainWords() {
        assertEquals("Service ended 03:12: Android needed memory (reason 3, importance 400)", ServiceRules.exitLine(killed(1, 3), "03:12"))
        assertEquals("Service ended 03:12: stopped by the user (reason 10, importance 125)", ServiceRules.exitLine(stop(1), "03:12"))
        assertEquals("Service ended 03:12: unknown (reason 99, importance 400)", ServiceRules.exitLine(killed(1, 99), "03:12"))
    }

    @Test fun alarmKindFollowsThePermission() {
        assertEquals(AlarmKind.EXACT, ServiceRules.alarmKind(true))
        assertEquals(AlarmKind.ORDINARY, ServiceRules.alarmKind(false))
    }

    @Test fun notificationHidesTheNameWhileDisguised() {
        assertEquals("GrindrPlus" to "Background service active", ServiceRules.notificationText(false))
        assertEquals("CalculatorPlus" to "Running in the background", ServiceRules.notificationText(true))
    }
}
```

- [ ] **Step 2: Implement `ServiceRules.kt`** with the signatures above.
  - `isUserStop`: reason 10 (`REASON_USER_REQUESTED`) and the text contains `fully stop`, ignoring case.
  - `exitLine` words by reason number: 1 `it closed itself`, 2 `Android or the phone maker ended it`, 3 `Android needed memory`, 4 and 5 `it crashed`, 6 `it stopped responding`, 7 `it failed to start`, 8 `a permission was changed`, 9 `it used too much battery or processor time`, 10 `stopped by the user` for a user stop and otherwise `closed on request`, 11 `the phone's user was switched off`, 12 `something it needs ended`, 13 `Android ended it`, 14 `it was frozen`, 16 `the app was updated`, all others `unknown`.
- [ ] **Step 3: Commit** `Background service: rules for starting it and explaining why it ended`

---

### Task 2: The manager keeps the service running

**Files:**
- Create: `app/src/main/java/com/grindrplus/bridge/ServiceKeeper.kt`, `app/src/main/java/com/grindrplus/bridge/ServiceReceivers.kt`
- Modify: `app/src/main/AndroidManifest.xml`, `bridge/BridgeService.kt`, `core/Config.kt` (`GLOBAL_SETTINGS`), `manager/MainActivity.kt`, `manager/settings/SettingsViewModel.kt`, `manager/utils/AppIconManager.kt`
- Test: `app/src/test/java/com/grindrplus/core/ConfigSourceTest.kt` (one test added)

**Interfaces:**
- Consumes: everything Task 1 produces.
- Produces:

```kotlin
internal object ServiceKeeper {
    fun react(context: Context, trigger: StartTrigger)   // reads the state, asks shouldStart, starts, sets the next check
    fun switchChanged(context: Context, on: Boolean)     // on: react(MANAGER_OPENED); off: cancels the check
    fun foregroundOnBind(context: Context): Boolean
    fun startCommandReceived(context: Context)           // clears "stopped", sets the next check
    fun logExits(context: Context)
}
class ServiceStartReceiver : BroadcastReceiver()          // BOOT_COMPLETED, MY_PACKAGE_REPLACED
class ServiceCheckReceiver : BroadcastReceiver()          // the alarm
// BridgeService.Companion:
@Volatile internal var isInForeground: Boolean            // private set
internal fun settingsText(context: Context): String?      // null when it can't be read
```

- [ ] **Step 1: Write the test** in `ConfigSourceTest`, using that class's existing helpers: `keepServiceRunningIsOneSettingForAllApps` - after `Config.put("keep_service_running", false)` the patch sent has the path `["keep_service_running"]`, not one under `clones`.
- [ ] **Step 2: `Config.kt`:** add `"keep_service_running"` to `GLOBAL_SETTINGS`.
- [ ] **Step 3: `ServiceKeeper.kt`.**
  - State in private preferences `service_keeper`: `stopped` (Boolean), `cleared_at` and `last_logged` (Long, wall clock). Exit records come from `ActivityManager.getHistoricalProcessExitReasons(null, 0, 0)` on Android 11+, an empty list below that or on any error; `text` is `description.orEmpty()`.
  - A stop found by `stoppedByUser` is written to `stopped` at once. BOOT clears it before deciding.
  - Starting is `ContextCompat.startForegroundService`; any exception is logged as `Background service not started: <class name>` and swallowed.
  - The check: one `PendingIntent` broadcast to `ServiceCheckReceiver`, `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`; `setExact` or, by `alarmKind`, `set`; type `ELAPSED_REALTIME`; `CHECK_EVERY_MS` from now. `mayBeExact` is `canScheduleExactAlarms()` on Android 12+, `true` below. A `SecurityException` falls back to `set`. Log the fallback once per process: `Exact alarms not allowed: the service may not come back by itself`.
  - No check is set while the switch is off.
- [ ] **Step 4: `ServiceReceivers.kt`.** Both use `goAsync()` with a background thread and `finish()` in `finally`, inside the 10 seconds Android allows. The start receiver ignores any action other than its two and maps them to BOOT and UPDATE; the check receiver calls `react(CHECK)`.
- [ ] **Step 5: Manifest.** Permissions `USE_EXACT_ALARM` and `SCHEDULE_EXACT_ALARM` with `android:maxSdkVersion="32"` (`tools:ignore="ExactAlarm"`). Both receivers `android:exported="false"`; system broadcasts still reach them.
- [ ] **Step 6: `BridgeService.kt`.**
  - `onCreate`: `ServiceKeeper.logExits` on `ioExecutor`.
  - `onStartCommand`: with a non-null intent call `startCommandReceived`; then always post the foreground notification again, so a changed disguise shows. The 15-minute news check must still be scheduled only once.
  - `onBind`: enter the foreground only when `foregroundOnBind` says so and it isn't there yet.
  - Set `isInForeground` after a successful start; clear it in `onDestroy`.
  - Title and text from `ServiceRules.notificationText(AppIconManager(this).isDisguised())`.
- [ ] **Step 7: Opening and settings.**
  - `MainActivity.onStart` (new override, after `super`): `ServiceKeeper.react(applicationContext, MANAGER_OPENED)` off the main thread.
  - `SettingsViewModel`, first in `managerSettings`: `SwitchSetting` with id `keep_service_running`, title `Keep GrindrPlus running`, description `Starts with the phone and comes back if Android stops it. Off: it only runs while Grindr or GrindrPlus needs it.` On change: `Config.put`, then `ServiceKeeper.switchChanged`.
  - `AppIconManager.changeAppIcon`: after a successful change, when `BridgeService.isInForeground`, start the service once more so its notification is re-posted.
- [ ] **Step 8: Commit** `Background service: start with the phone, come back by itself, say why it ended`

---

### Task 3: Grindr repairs the service, and the documents

**Files:**
- Modify: `app/src/main/java/com/grindrplus/core/connections/ManagerLink.kt`, `app/src/main/java/com/grindrplus/GrindrPlus.kt` (`onActivityResumed`), `docs/architecture.md`, `README.md`

**Interfaces:**
- Consumes: the existing `ManagerLink.tryStartService()` and `utils/Throttle(everyMs, clock)`.
- Produces: `fun grindrInFront()` on `ManagerLink`.

- [ ] **Step 1: `ManagerLink.grindrInFront()`.** Returns at once; on the link's worker, when `started` and `Throttle(60_000L) { SystemClock.elapsedRealtime() }` allows it, calls `tryStartService()`. The connection state is left alone: this only repeats the start command an older manager already understands. `Throttle` has its own tests, so no new one.
- [ ] **Step 2: `GrindrPlus.kt`:** call it in `onActivityResumed`, after `currentActivityRef` is set.
- [ ] **Step 3: Documents.** `docs/architecture.md`: a short part on what starts the service, the check, the "Stop" rule and the `service_keeper` preferences. `README.md`: one line for the new switch, and that phone makers' own app killers can still stop it.
- [ ] **Step 4: Commit** `Grindr repairs the background service when it comes to the front; documents`

---

## Final verification (only after the owner says to build and test)

- [ ] **Step 1: Everything once.**
  `JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" PATH="${PATH//\"/}" ./gradlew "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" :app:testDebugUnitTest :tools:scanner:test :tools:common:test :tools:bundler:test :app:assembleDebug :app:compileReleaseKotlin`
  Expected: `BUILD SUCCESSFUL`, 0 failed. Rerun only what failed after a fix.
- [ ] **Step 2: The built manifest.** `aapt2 dump xmltree <debug apk> --file AndroidManifest.xml` shows both receivers with `exported=false`, both alarm permissions and `com.grindrplus.status_bar_icon`; no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
- [ ] **Step 3: One independent review of the whole branch** (strongest model) with this plan, the spec and the Review Focus list; then one pass of fixes and the affected tests again.
- [ ] **Step 4: Hand over** the spec's "On the phone" table to the owner. Say plainly that Android 14 to 17 are unproven until then, above all the start from an exact alarm and the "Stop" text. No merge and no push without the owner's word.

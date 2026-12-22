# Keeping the GrindrPlus background service running: requirements and design

Date: 2026-12-22. Status: approved by the owner on 2026-12-22, on the branch
`2026-12-22-persistent-background-service`; built and tested on the PC, not tried on a phone yet.

"The service" is `BridgeService` in the manager app: the one with the permanent "Background service active"
notification. Grindr's side of the connection is `ManagerLink`.

Marks used below: **[owner]** the owner decided it, **[call]** a proposal made while writing this, open to correction.

## Why

The service should be there whenever the phone is on, not only after Grindr was opened, and it should come back when
Android or a phone maker's battery saver stops it. **[owner]** The exact alarm is the way to bring it back, and the
"Unrestricted" battery mode is not used or asked for. Force Stop is respected (R7).

The owner hasn't named a problem they noticed. One thing to keep in mind when judging the result: **block alerts are
spotted inside Grindr**, so they still need Grindr itself to be running. What the service adds is that news and
version checks run on time, and that Grindr finds the manager at once.

## How it works today

- Grindr starts and binds the service when it connects (`ManagerLink.connect`). The manager's own screens only bind it
  (`BridgeClient.connect`), so opening GrindrPlus alone doesn't leave it running.
- It returns `START_STICKY`, so Android restarts it after a kill. In Android 13's source the permission to run in the
  foreground survives that restart (`ActiveServices.setFgsRestrictionLocked`). Newer versions weren't checked.
- **After a reboot** nothing starts it. The manifest asks for `RECEIVE_BOOT_COMPLETED`, but there is no receiver.
- **After a manager update** it stays off until a running Grindr reconnects, or Grindr is opened.
- **The weaker mode:** when Grindr connects from the background, Android can refuse the foreground start.
  `startForegroundSafely` then carries on as a plain bound service. Nothing tries again while the link stays connected.
- Nothing records why the service was stopped.

## Requirements

| # | Requirement |
|---|---|
| R1 | After a reboot (once the phone is unlocked) the service starts without opening any app. |
| R2 | After a manager update the service starts again by itself. |
| R3 | Opening GrindrPlus or Grindr starts the service, and it stays when the app is left. |
| R4 | When the service runs without its foreground status, coming back to Grindr or GrindrPlus repairs that. |
| R5 | When the service is gone, it is back within about 15 minutes of the phone being in use, with no action by the user. |
| R6 | R5 never wakes a sleeping phone, and never asks for the "Unrestricted" battery mode. |
| R7 | Force Stop is respected: nothing starts by itself until the user opens Grindr or GrindrPlus. A Grindr that is still running can connect again, but the service then stays without its notification and the check doesn't bring it back, as after "Stop". Exceptions: `docs/architecture.md`. |
| R8 | "Stop" in Android's list of active apps keeps the service off until Grindr or GrindrPlus is opened, or the phone restarts. **[call]** |
| R9 | The log says when and why the service's process ended. |
| R10 | A switch turns R1, R2 and R5 off. It is on by default. **[call]** |
| R11 | While the calculator disguise is on, the permanent notification doesn't name GrindrPlus. **[call]** |

**Not goals:** alerts while Grindr is closed; surviving every phone maker's app killer; anything about Grindr's own
process or its connection.

**It has failed, even if it works, when** it drains the battery, nags the user with permission prompts, brings itself
back after the user clearly stopped it, or crashes the manager in a loop.

## Approaches for bringing it back (R5)

| Approach | Trade-off |
|---|---|
| **Exact alarm - chosen [owner]** | Android allows a foreground service to be started from one. On Android 13+ its permission is given without a prompt. |
| `JobScheduler` / WorkManager | Simplest, but since Android 12 a job may not start a foreground service, so it could only notice the problem. |
| No regular check | Least to build; a killed service stays off until the next opening or reboot. |

Left out for good: the "Unrestricted" battery mode **[owner]**; silent audio, invisible windows, posing as an
accessibility service, VPN or notification reader (battery drain or far too much access); running the service in its own
process (settings are shared inside the app, so it would risk new bugs).

## Design

### 1. One place that starts the service: `bridge/ServiceKeeper.kt`
A small object that everything below uses:
- `start(context)`: `startForegroundService`, catching and logging a refusal. Never throws.
- `scheduleCheck(context)` and `cancelCheck(context)`: the alarm (part 3).
- `shouldStart(...)`: a pure function with no Android types, so it can be unit-tested. Inputs: switch on or off, running in
  the foreground or not, stopped by the user or not, and what triggered it (boot, update, alarm, app opened).

`BridgeService` gets a process-wide `isInForeground` flag, set after a successful `startForeground` and cleared in
`onDestroy`. A killed process loses the flag, which is the right answer.

### 2. After a reboot and an update (R1, R2)
A new receiver, `bridge/ServiceStartReceiver`, listens for `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`. Android allows a
foreground start from both. It isn't exported beyond what these system messages need, and ignores any other action. It calls
`ServiceKeeper.start` and schedules the check. A reboot clears R8's "stopped" state. After an update the service starts
again unless the user had stopped it.

### 3. The regular check (R5, R6)
- An exact, one-time alarm, `ELAPSED_REALTIME` (not the "wakeup" kind), about 15 minutes ahead, delivered to a second, not
  exported receiver, `bridge/ServiceCheckReceiver`. Each check sets the next one. A sleeping phone isn't woken; the check
  runs when it is next awake. In deep sleep Android may hold it back longer.
- The check does nothing but look at `shouldStart` and call `start`. No network, no settings writes.
- Permissions: `USE_EXACT_ALARM` (Android 13+, given at install, no prompt) and `SCHEDULE_EXACT_ALARM` with
  `maxSdkVersion="32"` (Android 12). Before setting an alarm, ask `canScheduleExactAlarms()`. If the answer is no, set an
  ordinary alarm instead and log it once: the check then still runs, but may not be able to start the service.
- Google Play limits `USE_EXACT_ALARM` to alarm and calendar apps. GrindrPlus isn't on Play, so that doesn't apply.
- The alarm is set when the service enters the foreground, after boot, and after an update. It is cancelled when the switch is
  turned off, and while a "Stop" or Force Stop holds.

### 4. Opening an app (R3, R4)
- **Grindr:** when its first screen comes to the front, `ManagerLink` sends the same `startForegroundService` it already uses
  when connecting, at most once a minute. `onStartCommand` calls `startForegroundSafely`, which does nothing when all is
  well. This uses no new call, so it works with an older manager too.
- **GrindrPlus:** `MainActivity` calls `ServiceKeeper.start` when it comes to the front. With the switch off it only binds, as today.

### 5. The user's stops (R7, R8)
- **Force Stop:** Android cancels the alarms and holds back every message until an app is opened. A Grindr that is still
  running can connect again. The service then stays without its notification and isn't brought back by the check, as after
  "Stop". The exceptions are in `docs/architecture.md`.
- **"Stop" in the active apps list** (Android 13+): Android ends the process but leaves alarms in place. So the next check
  reads the newest `ApplicationExitInfo` of our process. `REASON_USER_REQUESTED` also covers other cases, so the check looks
  for the text Android writes for this button ("fully stop" in Android 13). If it recognises it, the service stays off until
  an app is opened or the phone restarts. If the text is different on a newer Android, it is treated as an ordinary kill and
  the service comes back.
- **A limit:** if Grindr is still running in the background, it reconnects and the service exists again for as long as Grindr
  does, because Grindr needs it. It then stays without the permanent notification: `onBind` doesn't enter the
  foreground while "stopped" holds; only a start from an opened app does.

### 6. Why it ended (R9)
When the service is created (Android 11+), it logs each `ApplicationExitInfo` newer than the last one logged, five at most:
time, reason in plain words, importance, and whether the service was in the foreground. The time of the last one logged is
kept in the app's private preferences, not in the settings file. Example:
`Service ended 03:12: Android needed memory (low memory)`.

### 7. The switch (R10)
In the manager's settings, next to the news interval:

> **Keep GrindrPlus running** (on)
> Starts with the phone and comes back if Android stops it. Off: it starts when you open Grindr or GrindrPlus,
> and stays until Android ends it.

Stored as `keep_service_running`, default `true`. The receivers read it from the settings file through the service's own
store, without loading the app's screens. An unreadable file counts as "on".

### 8. The disguise (R11)
The service will now show its notification right after a reboot, so while the disguise is on its title is "CalculatorPlus" and
its text "Running in the background". The icon already changes (`StatusBarIcon`). The other notifications are a separate,
still open decision.

## Limits, stated openly
- Some phone makers stop apps in ways no app can prevent. The log (part 6) shows when that happens.
- Android's behaviour was read in the Android 13 source and Google's current documents. Android 14 to 17 must be checked on
  the phone, above all: starting from an exact alarm, and the text for the "Stop" button.
- An alarm starts the manager's process briefly if it isn't running. That is the whole cost of a check.

## Testing
**Unit tests:** every combination in `shouldStart`; recognising the "Stop" text, including an unknown one; which exit records are
new; the plain words for each reason; the notification text with and without the disguise.

**On the phone:**

| Check | Expected |
|---|---|
| Restart the phone, unlock, open nothing | The notification appears |
| Install a newer GrindrPlus over it | The notification comes back by itself |
| Open GrindrPlus, leave it | The notification stays |
| End the process (`adb shell am crash com.grindrplus`), use the phone for 20 minutes | The service is back, and the log says why it ended |
| Tap "Stop" in the active apps list, wait 20 minutes | It stays off; opening Grindr brings it back |
| Force Stop, wait 20 minutes | It stays off; opening Grindr brings it back |
| Turn the switch off, restart the phone | Nothing starts until Grindr or GrindrPlus is opened |
| Disguise on, restart the phone | The notification's title, text and icon don't name GrindrPlus; Android still shows the app's name in its header |

Opening Grindr after "Stop" or Force Stop only works with a Grindr patched with this version; with an older one, open GrindrPlus.

## Left to the builder
Exact names, the wording of log lines, how the once-a-minute limit is kept, and where in `ManagerLink` the "came to the front"
signal arrives (`GrindrPlus.kt` already watches Grindr's screens).

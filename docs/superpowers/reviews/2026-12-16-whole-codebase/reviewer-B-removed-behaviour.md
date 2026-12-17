# Reviewer B: removed-behaviour audit (branch `connection-layer` vs `master`)

Status: finder output, NOT yet verified. 18 candidates. `new_on_branch` = added or made worse by this branch.

## B1
- file: `app/src/main/AndroidManifest.xml`, line 39
- summary: On Android 11+ Grindr can only find the manager app if the manager installed that Grindr itself. The deleted `GET_CONTENT`/`OPENABLE` filter on `BridgeService` was what made `com.grindrplus` visible to stock Grindr (LSPosed) and to patched installs the manager didn't install, so the bind is now refused and the link retries forever. Fix: put the intent-filter back on the service (or on a do-nothing exported service); `CallerGate` still checks every call, so the lock is not weakened.
- failure_scenario: Android 11+, LSPosed, Play Store Grindr → `ManagerLink.connect()` → `bindService` returns false → "bind refused" → reconnect every 2–60 s forever. No saved copy is ever written, so every launch runs on defaults: manager settings (spoofed device ID, teleport / forced location, switched-off hooks) are ignored, block alerts and logs never arrive, and the "manager not reachable" dialog shows each launch with advice that can't help. Same for a manager-patched Grindr after the manager is uninstalled and reinstalled (installer link gone).
- new_on_branch: yes
- confidence: medium (Grindr's own `<queries>` can't be seen from here; repo history says the filter was required)
- evidence: Deleted from master inside `<service android:name=".bridge.BridgeService" android:exported="true">`: `<intent-filter><action android:name="android.intent.action.GET_CONTENT" /><category android:name="android.intent.category.OPENABLE" /></intent-filter>`. Origin, commit b7361ce `core/DummyService.kt`: "Required for the original Grindr app to be able to query the module APK."; moved onto BridgeService in 119499f. New manifest lines 39–46 have no filter and nothing replaces it; `ManagerLink.kt:289-290` `if (!bound) { linkLost(conn, "bind refused")`.

## B2
- file: `app/src/main/java/com/grindrplus/core/connections/ServerCallLine.kt`, line 201
- summary: A dropped internet connection is treated as "Grindr's server answered 503". The mod's own HTTP interceptor (unchanged) turns every connection failure into a made-up 503 (or 500) reply, and the new line backs off 30 s, doubling to 10 min, on any 5xx: background calls are refused and user actions wait in silence. Fix: let connection failures throw instead of faking a reply (drop the IOException→503 / Exception→500 conversion in `Interceptor.intercept`, or mark faked replies) so the line counts them as one failed call with no backoff.
- failure_scenario: Phone offline for a moment (lift, Wi-Fi to mobile, doze). A mod call fails with `UnknownHostException` → reply code 503 → "Server answered 503: backing off 30s". For 24–39 s (then 60 s, 120 s … up to ~10 min after repeated failures, e.g. Always Online failing every 15 min overnight) every background call returns null at once (a block-alert lookup becomes "unknown": an "Unblocked by" alert is lost for good, a "Blocked by" one waits for the next background check) and every user action is held: tap Block and nothing happens until the backoff ends.
- new_on_branch: yes
- confidence: high
- evidence: Master `Client.blockUser`: `val response = sendRequest(...); if (response.isSuccessful) {...} else { ... "Failed to block user: $errorBody" }` — one failed call, no backoff anywhere. Unchanged `core/http/Interceptor.kt:130-133`: `catch (e: IOException) { ... createErrorResponse(request, 503, "Network Error") }` (`:134-137` → 500). New `Client.kt:106-107`: `val reply = exchange(url, method, headers, body); CallOutcome(reply.code, reply)`; `ServerCallLine.kt:201-213`: `status == 429 || status in 500..599 -> { currentBackoffMs = ...; nextAllowedAt = now + HumanDelay.jitter(currentBackoffMs, random); backoffUntil = nextAllowedAt; ... }`; `:77` `if (priority == CallPriority.BACKGROUND && clock() < backoffUntil) return null`. Device log: 7 × `http: Network error: Unable to resolve host "grindr.mobi"`.

## B3
- file: `app/src/main/java/com/grindrplus/core/Config.kt`, line 276
- summary: Every settings save, from Grindr or from the manager, replaces the manager's whole settings file with the copy that side loaded earlier, silently undoing whatever the other side changed since. A teleport or new device ID set inside Grindr is wiped the next time the manager saves anything (including its own background "last news fetch" time every few hours); a switch flipped in the manager is undone by the next save from a running Grindr. Fix: send only the changed key (a per-key bridge call), or re-read and merge the live file before each write.
- failure_scenario: User opened the manager yesterday (its copy: no teleport). Today in Grindr they teleport to another city → file updated. Within 6 hours the manager's service runs its news check → `Config.put("last_news_fetch_ms", …)` → whole file rewritten from yesterday's copy → `current_location` empty again. Next Grindr launch shows the real location, no warning. Reverse: a hook turned off in the manager while Grindr runs comes back on after Grindr's next save.
- new_on_branch: no
- confidence: high
- evidence: `Config.kt:267-277` `put(...) { ...; writeRemoteConfig(localConfig) }`, `:252` `backend.save(json)`; `ManagerLink.kt:491` `svc.setConfig(message.json)`; `BridgeClient.kt:151` `service.setConfig(config.toString(4))`; `BridgeService.kt:211` `configFile.writeText(config ?: "{}")`; `PushNotifs.kt:87,131` periodic `Config.put(...)` from the manager's service; the module never re-reads once live (`Config.kt:114` `if (source == SettingsSource.LIVE) return`). Same in master (`GrindrPlus.bridgeClient.setConfig(json)`).

## B4
- file: `app/src/main/java/com/grindrplus/bridge/CallerGate.kt`, line 89
- summary: The manager now refuses any Grindr whose signing key it can't find any more, and that key is kept in the manager's cache folder. A Grindr patched before the cache was cleared (Android does this when storage is low), or before the manager's storage was cleared or the manager reinstalled, is locked out for good, and Grindr only retries in silence. Fix: also trust (and record) a Grindr/clone whose installer of record is the manager itself, keep the keystore out of `cacheDir`, and show a clear "reinstall needed" message when the manager refuses the app.
- failure_scenario: Grindr patched months ago; `cacheDir/keystore.jks` wiped since; user updates the manager to this build (or later taps "Clear storage" on it). The old key isn't in `known_signing_keys.txt` → `decide()` false → every bridge call throws `SecurityException` → "manager refused this app" → reconnect loop forever. Grindr runs on defaults or a stale saved copy: settings changes ignored, block alerts never shown. Only uninstalling and reinstalling Grindr fixes it. (An older embedded module just gets defaults from the refused `getConfig`: real device ID and location, no dialog.)
- new_on_branch: yes
- confidence: medium
- evidence: Master `BridgeService` had no caller check (`override fun getConfig(): String { Logger.d("getConfig() called") ...`). New: `CallerGate.enforce(this@BridgeService)` first in every method; `CallerGate.kt:89-92` `add(GRINDR_OFFICIAL_CERT_SHA1); addAll(KeyStoreUtils(context).knownCertificateSha1s())`; `KeyStoreUtils.kt:26` `File(context.cacheDir, "keystore.jks")`, `:47-48,92-93` a key is recorded only while that file still exists; `ManagerLink.kt:348-349` `catch (e: SecurityException) { linkLost(conn, "manager refused this app: ...") }`.

## B5
- file: `app/src/main/java/com/grindrplus/GrindrPlus.kt`, line 388
- summary: Turning on "Reset database" stops GrindrPlus from loading at all. The reset runs on Grindr's main thread and Room refuses that ("Cannot access database on the main thread"); start-up stops before the hooks are set up and before the switch is turned back off, so it fails the same way on every launch. Fix: run `clearAllTables()` off the main thread (e.g. on `ioScope`) and clear the flag even if the reset fails.
- failure_scenario: Manager → "Reset database" on → open Grindr → toast "Failed to initialize: Cannot access database on the main thread…"; no hooks active (no spoofing, no features); the flag stays on, so every launch repeats until the user turns the switch off by hand.
- new_on_branch: no
- confidence: high (checked in the Room 2.7.0 class file: `performClear` → `assertNotMainThread()` → `IllegalStateException`)
- evidence: `GrindrPlus.kt:386-390` `if ((Config.get("reset_database", false) as Boolean)) { ...; database.clearAllTables(); Config.put("reset_database", false) }` in `initializeCore()`, called from `init` on the main thread (`:215`), caught at `:218-223` (`showToast("Failed to initialize: ...")`, `return`) before `hookManager.init()` (`:392`); `GPDatabase.kt:37-40` builder has no `allowMainThreadQueries()`; generated `GPDatabase_Impl.clearAllTables()` → `super.performClear(true, ...)`. Identical in master (`GrindrPlus.kt:346-350`).

## B6
- file: `app/src/main/java/com/grindrplus/hooks/antiblock/BlockAlerts.kt`, line 204
- summary: Deleting a chat yourself can now produce a "Blocked by …" alert. The new background check compares saved chat partners at most every 2 minutes, but your own deletes are only remembered for 60 seconds (and not at all across a restart) and the saved list isn't updated when you delete, so the partner looks "vanished" and gets a profile lookup; if that profile is gone (banned or deleted account) you get a block alert and a block-log entry. Fix: when the user deletes chats (`yx.c#b`) or blocks/unblocks through the mod, remove those partners from the saved snapshot right away (or keep the own-action record until the next background check has used it).
- failure_scenario: Check runs 20 s after launch and saves partner X. At 0:40 the user deletes the dead chat with X (a banned spam account). The next check can't run before 2:20 (or runs after the next launch); `OwnActions.explains(X, null)` is false by then → `getProfile(X)` → NotVisible → `ALERT_BLOCKED` → notification "You have been blocked by user X" + block event. Even when X is still visible, every self-deleted chat costs one extra profile request.
- new_on_branch: yes
- confidence: medium (code path certain; "profile not visible" for banned accounts is server behaviour)
- evidence: Master `AntiBlock.kt:101-104`: alerts only from the live event, `if (!GrindrPlus.shouldTriggerAntiblock) return@collect`, flag held false for the whole of the user's own delete (`:55-74`); no chat-list comparison existed. New `BlockAlerts.kt:204-205` `vanished(previous.partners, current).filterNot { OwnActions.explains(it, null) || it in blockedByMe }`; `OwnActions.kt:9` `MEMORY_MS = 60_000L` vs `BlockAlerts.kt:43` `CHECK_INTERVAL_MS = 120_000L`; `AntiBlock.kt:45-56` records own deletes only in `OwnActions`; `store.write` is called only by the check itself and `setAlerted`.

## B7
- file: `app/src/main/java/com/grindrplus/core/Config.kt`, line 124
- summary: Settings changed inside Grindr before the manager link connects are thrown away when it connects. `reloadFromManager()` replaces the whole local config with the manager's copy and never re-sends what was changed locally (it wasn't sent earlier either, because the settings weren't live), although the log says "changes stay local until it connects". Fix: remember keys changed while not live and re-apply and send them after loading the live settings.
- failure_scenario: Manager slow to start (bind timeout, then retry): Grindr runs on the saved copy for 10–20 s. In that time the user teleports (`Config.put("current_location", …)`). Link connects → local config replaced → location silently jumps back to the previous one, or to the real one, and the change is in neither place. Same for "Generate New Device ID" in the ban dialog while not live: Grindr restarts 1.5 s later with the old banned ID. Task entries registered while not live are also dropped (only hook entries are re-added).
- new_on_branch: yes
- confidence: medium (needs a launch where the manager answers after the 1.5 s window)
- evidence: Master `Config.initialize`: one load, then "Falling back to defaults and blocking saves for this session" — no mid-session swap. New `Config.kt:247-250` `if (source != SettingsSource.LIVE) { ...; return }`; `Config.kt:124-125` `localConfig = loaded; source = SettingsSource.LIVE`; `:94` log text; `BanManagement.kt:226-227` `Config.put("android_device_id", newDeviceId); restartGrindr(1500, ...)`; settings saves are memory-only (`ManagerOutbox.kt:42`).

## B8
- file: `app/src/main/java/com/grindrplus/commands/Profile.kt`, line 55
- summary: `/clear` can leave the other person blocked without telling you. It now blocks, waits for the paced line (at least ~2 s, or a whole backoff), then unblocks, and ignores both results; if the unblock isn't sent or fails nothing retries it and no message appears. Fix: check the results — skip the unblock if the block failed, and if the unblock isn't confirmed retry it and warn "still blocked".
- failure_scenario: User types `/clear` in a chat. Block succeeds. Before the unblock runs the user closes Grindr (the queue is memory-only), or the network drops (fake 503 → 30 s backoff → false), or the line is stopped → the person stays blocked on Grindr's servers; locally nothing shows it (`reflectInDb = false`, both calls silent) and the chat reopens as if all went well.
- new_on_branch: yes (made worse: master had the same blind spot but fired both requests ~200 ms apart with no queue)
- confidence: medium
- evidence: Master `Profile.kt`: `block(listOf(profileId, "silent", "no-reflect")); Thread.sleep(200); unblock(listOf(profileId, "silent", "no-reflect"))`. New `Profile.kt:53-57`: `GrindrPlus.httpClient.blockUser(profileId, reflectInDb = false); HumanDelay.pause(200); GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false); ...; openChat(...)` — both Boolean results unused; 2.5 s spacing / backoff sits between the two calls.

## B9
- file: `app/src/main/java/com/grindrplus/hooks/QuickBlock.kt`, line 44
- summary: Tapping Block can now do nothing for a long time, or never. QuickBlock cancels Grindr's own block and replaces it with the mod's call, which used to go out at once but now waits in the paced line (startup hold, spacing, 30 s–10 min backoff) with no "queued" message, and is lost if Grindr is closed first. Fix: show a toast as soon as the block is queued, and if the call can't be sent (line stopped or backing off) let Grindr's own block run instead of cancelling it.
- failure_scenario: Line is backing off. User opens a harasser's profile and taps Block: `gc0.b#R` is cancelled (`param.setResult(null)`), the mod's call sits in the queue, no toast. User leaves the app; the process is killed → the block was never sent. With the line stopped, the tap only gives "Failed to block user" while Grindr's own block stays disabled.
- new_on_branch: yes
- confidence: medium
- evidence: Master `QuickBlock.kt`: `GrindrPlus.httpClient.blockUser(profileId as String); param.setResult(null)`, where `blockUser` did `GrindrPlus.executeAsync { val response = sendRequest(".../v3/me/blocks/$profileId", "POST") ... }` (sent immediately). New `QuickBlock.kt:44-45,49-56` → `Client.simpleCall` → `line.call(CallPriority.USER)`; `ServerCallLine.kt:122-126` every priority waits for `nextAllowedAt`; `:76` `if (stopped) return null`.

## B10
- file: `app/src/main/java/com/grindrplus/hooks/albums/AlbumBackup.kt`, line 145
- summary: Album backup downloads run inside the one-at-a-time server line. While a photo or video (up to 60 MB) is downloading no other mod call can run, and the CDN's status code is fed into the line's rules: a CDN 429/5xx starts the 30 s–10 min backoff and a 401 stops the line. Fix: download backups outside `ServerCallLine` (their own slow queue), or at least never pass the CDN's status to the line.
- failure_scenario: User opens an untimed album with a 50 MB video on a slow connection → the backup download holds the line for minutes → a Block, favourite or teleport tapped meanwhile just waits. One CDN 503 → every mod call backs off 30 s.
- new_on_branch: yes
- confidence: medium
- evidence: `AlbumBackup.kt:145-156` `GrindrPlus.serverLine.call(CallPriority.BACKGROUND, dedupeKey = ...) { downloader.newCall(...).execute().use { response -> ... store.write(albumId, contentId, part, body.byteStream()) ...; CallOutcome(response.code, saved) } }`; `ServerCallLine.kt:128-129` one `execute(entry)` at a time; `AlbumMediaStore.kt:14` `maxFileBytes = 60L * 1024 * 1024`. Master had no backup downloads.

## B11
- file: `app/src/main/java/com/grindrplus/GrindrPlus.kt`, line 172
- summary: When the manager can't be reached but an old saved copy of the settings exists, Grindr now says nothing. Before, a "Bridge Connection Failed" dialog appeared on every such launch; now it only appears when there is no saved copy at all, and nothing is shown later if the link stays down. Fix: if the link is still down some seconds after start (or the manager refused the app), show a notice once per launch whatever the settings source.
- failure_scenario: Manager uninstalled, blocked from auto-starting by the phone's battery manager, or refusing the app (B4). Launch: saved copy → no dialog. Settings changed in the manager don't apply, block alerts pile up unseen, logs stop — for days — with no hint why.
- new_on_branch: yes
- confidence: high
- evidence: Master `GrindrPlus.kt:156-159` `if (!connected) { Logger.e("Failed to connect to the bridge service", ...); shouldShowBridgeConnectionError = true }` and `:272-275` always showed it. New `:172` `shouldShowBridgeConnectionError = Config.source == SettingsSource.DEFAULTS`, `:305-310`.

## B12
- file: `app/src/main/java/com/grindrplus/GrindrPlus.kt`, line 317
- summary: The favourites/blocks import can never start. `handleImports` is only called when `isImportingSomething` is true, but it only does anything when that flag is false, and nothing ever sets it to true; the branch rewrote the import loops (pauses, paced calls) without noticing they can't be reached. Fix: call `handleImports(activity)` unconditionally (it already guards itself) and set the flag when an import starts; then also stop removing an entry from the import file when its call returned false.
- failure_scenario: `favorites_to_import.txt` or `blocks_to_import.txt` present in Grindr's files folder → open Grindr → nothing happens, ever.
- new_on_branch: no
- confidence: high
- evidence: `GrindrPlus.kt:317-319` `if (isImportingSomething) { handleImports(activity) }`; `Utils.kt:255` `if (activity.javaClass.name == homeActivity && !isImportingSomething)`; flag (`GrindrPlus.kt:81`) is only ever assigned `false`. Came in with commit aecf820, which replaced an unconditional `handleImports(activity)`. Follow-on: `Utils.kt:357-368, 424-428` drop each entry from the file whatever `favorite()` / `blockUser()` returned.

## B13
- file: `app/src/main/java/com/grindrplus/hooks/antiblock/BlockAlerts.kt`, line 192
- summary: The saved chat-partner list isn't tied to an account. After logging out and into another account in the same Grindr install, the first account's partners all look "vanished" and get profile lookups (10 per check until done), which can raise block alerts unrelated to any new block; the "already alerted" list is shared too. Fix: store the owner's profile id in the snapshot file (or one file per profile id) and start fresh when it changes.
- failure_scenario: Account A has 200 chats saved in `grindrplus_chat_partners.json`. User switches to account B. Next check: current = B's partners, saved = A's → 200 "vanished" → 10 lookups per check for about 40 min of use; any profile not visible to B → "Blocked by …" alert and block-log entry.
- new_on_branch: yes
- confidence: low (also depends on which Grindr database file `DatabaseHelper` picks — known issue K2)
- evidence: Nothing like it in master (alerts came only from live events). New `BlockAlerts.kt:45,70` one file per install; `ConversationSnapshot.kt:41-45` `data class Snapshot(val partners, val alerted, val names)` has no owner id; `BlockAlerts.kt:192-205` compares against whatever was saved.

## B14
- file: `app/src/main/java/com/grindrplus/core/Config.kt`, line 117
- summary: When the link connects late, Grindr's main thread can freeze while the settings are fetched. `reloadFromManager()` holds the settings lock while it calls the manager and writes the saved copy; every `Config.get` on the main thread (hooks, and every debug-log call) waits on that lock. Fix: fetch outside the lock, then take the lock only to swap `localConfig`.
- failure_scenario: Manager is slow or stuck at the moment the link connects (busy phone, manager being killed) → worker sits in `svc.config` with the lock held → main thread blocks at its next `Config.get` → UI freeze, ANR if the manager doesn't answer.
- new_on_branch: yes
- confidence: low
- evidence: `Config.kt:113-117` `synchronized(lock) { ...; backend.load() }` → `ManagerLink.kt:159-165` `svc.config` + `cache.write(json)`; `Logger.kt:155-156` `Config.get("debug_mode", false)` on every `Logger.d`. Plan: "The only allowed wait on Grindr's main thread: `ManagerLink.awaitConnected(1500)`". Master had no worker-side reload.

## B15
- file: `app/src/main/java/com/grindrplus/core/connections/ManagerOutbox.kt`, line 100
- summary: The saved (durable) part of the outbox has no size limit or expiry. While the manager stays unreachable, task results and alerts keep piling up in `grindrplus_outbox.jsonl`; the whole file is read and parsed on Grindr's main thread at every launch, and when the manager finally answers the file is rewritten in full after each delivered message while holding the lock the logger needs. Fix: cap or expire durable entries (e.g. newest N task results), load the file off the main thread, and rewrite it once per drain instead of once per message.
- failure_scenario: Manager unreachable for weeks with Always Online on (about 100 task results a day) → thousands of lines → slower launches; on reconnect thousands of full-file rewrites with the lock held → log calls on the main thread stall.
- new_on_branch: yes
- confidence: low
- evidence: `ManagerOutbox.kt:98-101` `queue.add(Entry(message)); if (message.durable) appendDurable(message)` (only log lines are capped, `:90-95`); `:129` `if (head.message.durable) rewriteDurable()`; `:75-77` / `:140-158` `loadDurable()` in `init`, constructed at `GrindrPlus.kt:152` in `init` (main thread). Master dropped these messages when not connected.

## B16
- file: `app/src/main/java/com/grindrplus/core/connections/ManagerLink.kt`, line 447
- summary: One message the manager can never accept blocks everything behind it. If a send throws a `RemoteException` that isn't about a dead connection — e.g. a log line too large for one binder call, which the `dump_raw_assignments` raw dumps can produce — the link is dropped and reconnected and the same message is tried first again, forever. Fix: treat `TransactionTooLargeException` (or the same head message failing N times) as "drop this message", and cut oversized log lines before queuing.
- failure_scenario: Raw-dump mode on; a ~600 KB response is logged with `Logger.writeRaw` (strings travel as UTF-16, so over 1 MB) → "send failed" → link lost → reconnect in 2 s → same message first → fails again … Alerts, settings saves and logs queued behind it never arrive this session; the link flaps every couple of seconds.
- new_on_branch: yes
- confidence: low
- evidence: Master `Logger`: `try { bridge.getService()?.writeRawLog(content) } catch (e: Exception) { ... }` (message dropped, next one goes). New `ManagerLink.kt:443-460` `catch (e: RemoteException) { failure = "send failed: ${e.message}"; false }` → `failure?.let { linkLost(conn, it) }`; `ManagerOutbox.kt:113-120` keeps the failed head; `AssignmentsInterceptor.kt:155` `Logger.writeRaw(originalJson)`.

## B17
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, line 211
- summary: The manager's settings file is written in place with no lock. Two saves at once (Grindr's queued save and the manager's own) can interleave into broken JSON, and a read that lands between "truncate" and "write" — or a manager killed at that instant — sees an empty file, which is reported as `{}` and then saved back as fresh defaults by whoever read it. A broken file can't be repaired from the app either, because saves (including "Reset settings") are refused unless the settings loaded. Fix: write to a temp file and rename under one lock (the module already has `writeFileAtomically`), and let "Reset settings" write even when loading failed.
- failure_scenario: Manager process is killed, or Grindr connects, in the instant `setConfig` has emptied `grindrplus.json` → next `getConfig()` returns `{}` → accepted as live settings → `migrateToMultiCloneFormat()` writes a near-empty config back → every setting for every clone is gone.
- new_on_branch: no
- confidence: low (tiny window, high cost)
- evidence: `BridgeService.kt:194` `configFile.readText().ifBlank { "{}" }`, `:211` `configFile.writeText(config ?: "{}")` (no lock, unlike the log / block-event / task-run files); `Config.kt:83-85,170-195` accept `{}` and write it back; `Config.kt:247-250` + `SettingsScreen.kt:144` reset is skipped when not live. Same in master.

## B18
- file: `app/src/main/java/com/grindrplus/tasks/AlwaysOnline.kt`, line 82
- summary: "Trigger Always Online Now" in the manager is sent as a droppable background call. A run the user asked for is refused during any backoff and merged with a waiting periodic run. Fix: let `triggerTask` run the task at `CallPriority.USER` (pass the priority into `execute`).
- failure_scenario: Line is backing off (B2) → user taps the trigger button → `fetchCascade(..., BACKGROUND)` returns null at once → toast "Task Always Online failed. Check logs." and a failed run in the task log.
- new_on_branch: yes
- confidence: medium (low impact)
- evidence: `AlwaysOnline.kt:82` `GrindrPlus.httpClient.fetchCascade(geoHash, priority = CallPriority.BACKGROUND)` used by both the periodic run and `TaskManager.triggerTask` (`TaskManager.kt:111-146`); `ServerCallLine.kt:77`. Master: `fetchCascade(geoHash)` went out directly.

Reviewer's note: to confirm B5 it unpacked one Room class from the Gradle cache into the session scratch folder and disassembled it; nothing in the repo was changed.

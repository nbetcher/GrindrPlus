# Reviewer C: cross-file tracer (callers vs callees, both ends of the process boundary)

Status: finder output, NOT yet verified. 25 candidates, most severe first. Paths are repo-relative; `…/` = `app/src/main/java/com/grindrplus/`. Log counts come from the uploaded device log (old build), counts only.

## C1
- file: `app/src/main/AndroidManifest.xml`, line 39 (service block 39–46)
- summary: Under LSPosed with Play Store Grindr on Android 11+, Grindr can no longer find the manager, so the link never connects: default settings only, no alerts, no logs. This branch deleted the service's `GET_CONTENT`/`OPENABLE` intent filter, whose only job is to make `com.grindrplus` visible to stock Grindr. Manager-installed Grindr stays visible only through the installer link, which is cleared when the manager is reinstalled. Fix: put the intent filter back on `BridgeService` (CallerGate already limits who may call it).
- failure_scenario: LSPosed + Play Store Grindr. `bindService(cmp=com.grindrplus/.bridge.BridgeService)` returns false on every retry (2 s … 60 s). Config stays on DEFAULTS (device-ID spoof and stored teleport off), the saved queue grows, block alerts never show. Same for a patched Grindr after the manager was uninstalled and reinstalled.
- new_on_branch: yes
- confidence: medium. Grindr's manifest `<queries>` can't be read; the repo history states the purpose. The uploaded log looks like a manager-patched install, which keeps working until the manager is reinstalled.
- evidence:
  - removed (`git diff master...HEAD -- app/src/main/AndroidManifest.xml`): `- <intent-filter> <action android:name="android.intent.action.GET_CONTENT" /> <category android:name="android.intent.category.OPENABLE" /> </intent-filter>`
  - origin, commit b7361ce `core/DummyService.kt`: "Required for the original Grindr app to be able to query the module APK. This service does nothing ;)" (same filter, re-added on BridgeService in 119499f)
  - plan line 113: "delete `ForceStartActivity` and the service's `GET_CONTENT` intent-filter"
  - caller `…/core/connections/ManagerLink.kt:282-290`: `val bound = try { bindServiceOffMainThread(context, intent, conn, workerExecutor, callbackHandler) } …  if (!bound) { linkLost(conn, "bind refused")`
  - `…/manager/utils/ManifestPatcher.kt` adds no `<queries>` to patched Grindr.

## C2
- file: `…/bridge/CallerGate.kt`, line 89
- summary: An already-patched Grindr is refused for good when the manager no longer has the key it was signed with. The keystore lives in the cache folder, and reinstalling the manager wipes it too; before this branch any caller was served. Grindr only sees "refused", retries forever and shows the generic "not reachable" dialog. Fix: keep the keystore in `filesDir`, seed the known-keys list on first run from installed Grindr/clones this manager installed, and tell the user to re-patch when a caller is refused.
- failure_scenario: Grindr patched months ago; the manager's cache was cleared since (low storage or "Clear cache"). After updating to this build `known_signing_keys.txt` doesn't exist and `certificateSha1()` is null, so only Grindr's official certificate is trusted. Every call throws SecurityException → `linkLost("manager refused this app")` → endless reconnects on default settings. Also after uninstall/reinstall of the manager (release builds are debug-signed, so a build from another machine forces that).
- new_on_branch: yes
- confidence: medium
- evidence: `CallerGate.kt:89-92` `val trusted = buildSet { add(GRINDR_OFFICIAL_CERT_SHA1); addAll(KeyStoreUtils(context).knownCertificateSha1s()) }`; `…/manager/utils/KeyStoreUtils.kt:26` `File(context.cacheDir, "keystore.jks")`; `KeyStoreUtils.kt:47-48` `val current = certificateSha1()` / `if (current != null && known.add(current))`; `ManagerLink.kt:348-349` `catch (e: SecurityException) { linkLost(conn, "manager refused this app: …")`.

## C3
- file: `…/core/Config.kt`, line 246
- summary: The manager and Grindr each keep a full copy of the settings and each write the whole file back, so whoever writes last silently undoes the other's changes. The manager's background news/version check does this with a copy that can be hours old. Fix: send single-key changes (an AIDL `putValue(package, key, value)` applied by the service under a lock) or merge in the service; at least reload before each write.
- failure_scenario: (a) User teleports in Grindr at 10:00. The manager UI was last opened yesterday; at 12:00 its periodic check runs `Config.put("last_news_fetch_ms", …)` and writes yesterday's copy. Next Grindr start has no teleport location → real GPS is sent. (b) "Reset settings" in the manager while Grindr runs: Grindr's next `Config.put` writes all old settings back. (c) "Reset local database": Grindr resets and writes `false`; the manager, still holding `true`, saves another setting → database wiped again.
- new_on_branch: no
- confidence: high
- evidence: module `Config.kt:267-277` `put(…) { … writeRemoteConfig(localConfig) }` → `ManagerLink.kt:490-491` `is OutboxMessage.SettingsSave -> { svc.setConfig(message.json)`; manager `…/bridge/BridgeService.kt:211` `configFile.writeText(config ?: "{}")`; module never re-reads once live: `Config.kt:114` `if (source == SettingsSource.LIVE) return`; background writer `…/manager/PushNotifs.kt:87` `Config.put("last_news_fetch_ms", …)`, `:131`; reset `…/manager/ui/SettingsScreen.kt:144` `Config.writeRemoteConfig(JSONObject())`. Log: "Applied remote spoofed version" ×9, so the background job does write.

## C4
- file: `…/utils/HookManager.kt`, line 85
- summary: If "Spoofed Version Name" is not plain dotted numbers ("v26.24.0", a trailing space, "26.25.0-rc1"), Grindr starts with most of the mod off, including Location spoofer, and only shows a "Failed to initialize" toast. `DisableUpdates.init` throws while parsing it and `HookManager` has no per-hook try/catch, so every later hook is skipped and block alerts never start. The value comes from a free-text field with no check and from the remote `version_spoof.json`. Fix: wrap each `hook.init()` in try/catch and parse with `toIntOrNull`.
- failure_scenario: value `26.24.0 ` → `"0 ".toInt()` throws out of `DisableUpdates.init` → the `forEach` stops: EmptyCalls … LocationSpoofer … StatusDialog never load, `BlockAlerts.start()` is not reached. Real location is sent although teleport is set.
- new_on_branch: no
- confidence: high (mechanism), medium (how often such input occurs)
- evidence: `HookManager.kt:83-85` `hooks.values.forEach { hook -> if (Config.isHookEnabled(hook.hookName)) { hook.init()`; `…/hooks/DisableUpdates.kt:64-65` `v1.split(".").map { it.toInt() }`, `:52`; writers `…/manager/settings/SettingsViewModel.kt:161-170` (no `validator`), `PushNotifs.kt:128,133` (name only checked non-empty). Same pattern, smaller damage: `…/ui/Utils.kt:37` `DateTimeFormatter.ofPattern(Config.get("date_format", …) as String)` is outside the try; `…/hooks/OnlineIndicator.kt:17` `.toString().toInt()`.

## C5
- file: `…/core/connections/ServerCallLine.kt`, line 201
- summary: A moment without network makes the mod pause its own server calls for 30 s, doubling up to 10 minutes: background lookups are dropped and user actions wait silently. `Interceptor` turns every local network error into a made-up HTTP 503 (other exceptions into 500), and the new line treats 5xx as "server says back off". Fix: let IOExceptions propagate from the interceptor (the line already handles a thrown request), or report status -1 for made-up responses.
- failure_scenario: phone briefly offline. First failed call → 30 s back-off, pending background calls dropped, new ones rejected. User taps Quick block twice: toast "Failed to block user", then the second tap does nothing for 24–39 s; each further failure doubles the wait. A block event arriving meanwhile gets `ProfileLookup.Unknown` → no alert.
- new_on_branch: yes
- confidence: high
- evidence: `…/core/http/Interceptor.kt:130-133` `catch (e: IOException) { … createErrorResponse(request, 503, "Network Error")`, `:137` `500, "Internal Error"`; `ServerCallLine.kt:201-212` `status == 429 || status in 500..599 -> { currentBackoffMs = … backoffUntil = nextAllowedAt … dropped.addAll(background)`; `:77` `if (priority == CallPriority.BACKGROUND && clock() < backoffUntil) return null`. Log: "Failed to fetch own profile: HTTP 503" ×8, DNS failures ×7.

## C6
- file: `…/GrindrPlus.kt`, line 171
- summary: When Grindr starts with no saved settings copy and the manager doesn't answer within 1.5 s, the session runs on defaults: device-ID spoofing and teleport are off, so Grindr gets the real Android ID and real location. There is no saved copy on the first launch of this build, after clearing Grindr's data, or for a new clone — exactly the "new account after a ban" case; `master` waited up to 10 s. Fix: when there is no saved copy, wait longer for the manager, or hold identity/location values until live settings arrive.
- failure_scenario: banned user sets a new device ID in the manager, clears Grindr's data, opens Grindr with a cold manager. `awaitConnected(1500)` times out, `grindrplus_settings.json` doesn't exist → DEFAULTS → `android_device_id` is "" → the real ID is used for the new account. Live settings arrive seconds later, after Grindr has built its device info.
- new_on_branch: yes
- confidence: medium (needs a slow connect on such a launch)
- evidence: `GrindrPlus.kt:166-172` `val connected = managerLink.awaitConnected(MANAGER_LAUNCH_WAIT_MS)` … `Config.initialize(packageName, ManagerSettingsBackend(managerLink))`; `Config.kt:86-88` `localConfig = JSONObject(); source = SettingsSource.DEFAULTS`; `…/hooks/BanManagement.kt:73-75` `val androidId = Config.get("android_device_id", "") as String; if (androidId.isNotEmpty()) param.setResult(androidId)`; `…/hooks/LocationSpoofer.kt:81`. Log: first connect attempt failed in 12 of 645 launches even with the old 5 s limit.

## C7
- file: `…/hooks/albums/AlbumBackup.kt`, line 145
- summary: After an album opens, each of its photos and videos is downloaded through the single paced server line, one at a time. While a large video downloads, every other mod call (block, favorite, location, block-alert lookup) waits, and background lookups older than 60 s are dropped. The CDN's HTTP status is also fed to the line, so a CDN 5xx/429 backs off Grindr calls and a 401 would stop the line. Fix: download backup files outside `ServerCallLine`, or report status -1 for them.
- failure_scenario: album with ten 30 MB videos on mobile data. Each file holds the line for its whole transfer plus 2–3 s. A Quick block tap waits until the current file ends; a block-alert lookup queued meanwhile passes 60 s and is dropped → no alert.
- new_on_branch: yes
- confidence: high (mechanism)
- evidence: `AlbumBackup.kt:145-154` `GrindrPlus.serverLine.call(CallPriority.BACKGROUND, dedupeKey = …) { downloader.newCall(…).execute().use { response -> … store.write(albumId, contentId, part, body.byteStream()) … CallOutcome(response.code, saved) } }`; `ServerCallLine.kt:128-129` `val entry = takeNext() ?: continue` / `execute(entry)`; `:158-159` shelf-life drop; `:194-195` `status == 401 -> { stopped = true`.

## C8
- file: `…/utils/Task.kt`, line 43
- summary: When Grindr starts on the saved settings copy, a task the user has since turned off keeps running for the whole session, and hook on/off changes are ignored until the next launch, even after live settings arrive. `Task.start()` checks the setting once; the switch to live settings only re-adds hook entries. Fix: check `isTaskEnabled()` before each run and call `taskManager.reloadTasks()` after switching to live.
- failure_scenario: Always Online was on; the user turns it off in the manager while Grindr is closed; manager process is cold. Grindr starts on the saved copy ("enabled"), `registerTasks()` starts the job; live settings (off) load seconds later, but the cascade fetch keeps running every interval.
- new_on_branch: yes
- confidence: medium
- evidence: `Task.kt:43-48` `if (!isTaskEnabled()) { … return }` / `job = GrindrPlus.taskManager.startPeriodicTask(`, `:55` `val success = execute()` (no re-check); `…/utils/TaskManager.kt:32` `if (startTasks && task.isTaskEnabled()) { task.start()`; `Config.kt:124-133` `localConfig = loaded; source = SettingsSource.LIVE … GrindrPlus.hookManager.registerHooks(init = false)` (nothing for tasks).

## C9
- file: `…/hooks/antiblock/BlockAlerts.kt`, line 204
- summary: A chat the user deleted themselves can later raise a "Blocked by …" alert and block-log entry. Own deletes are remembered for 60 s in memory only, but the saved partner list is compared at most every 2 minutes and again 20 s after the next start, when that memory is gone. Fix: remove partners from the saved snapshot at the moment the user deletes the chat (or the mod blocks someone).
- failure_scenario: user deletes the chat with a banned or deactivated profile and stays in the inbox, or closes Grindr. Next check: the partner is still in `previous.partners`, `OwnActions.explains` is false, `getProfile` → 403/404/empty → `ALERT_BLOCKED` → "You have been blocked by user X". Every user-deleted chat also costs one extra profile lookup.
- new_on_branch: yes
- confidence: medium
- evidence: `BlockAlerts.kt:204-205` `ConversationSnapshot.vanished(previous.partners, current).filterNot { OwnActions.explains(it, null) || it in blockedByMe }`; `:42-43` `FIRST_CHECK_DELAY_MS = 20_000L`, `CHECK_INTERVAL_MS = 120_000L`; `…/hooks/antiblock/OwnActions.kt:9` `MEMORY_MS = 60_000L`, `:19-21` in-memory maps; `…/hooks/AntiBlock.kt:50` `OwnActions.noteConversationsDeleted(…)` (snapshot untouched).

## C10
- file: `…/hooks/AntiBlock.kt`, line 79
- summary: While the mod doesn't know the user's own profile ID (first seconds of each session, or the whole session when that fetch fails), blocking someone with Quick block or `/block` leaves their chat in the inbox, and `/clear` doesn't clear the chat. The block note can only be matched after working out the partner from the conversation ID, which needs the own ID. `master` used a global flag here. Fix: when the own ID is unknown, accept the delete if either number in the conversation ID has a fresh block/delete note.
- failure_scenario: `myProfileId == ""`. Quick block on 123 → `noteBlockChange("123")`. Grindr builds `ConversationDeleteNotification(["<me>:123"])` → `"<me>:123".toLongOrNull()` is null → `explains(NO_PROFILE, id)` is false → list emptied → the blocked user's chat stays.
- new_on_branch: yes
- confidence: medium-high
- evidence: `AntiBlock.kt:79-82` `val myId = GrindrPlus.myProfileId.toLongOrNull()` / `val partner = myId?.let { ConversationSnapshot.partnerOf(id, it) } ?: id.trim().toLongOrNull()` / `return OwnActions.explains(partner ?: OwnActions.NO_PROFILE, id)`; `OwnActions.kt:56-57` `if (profileId == NO_PROFILE) return false` / `return deletedPartners.containsKey(profileId) || blockChanges.containsKey(profileId)`; `…/core/http/Client.kt:128` `beforeSend = { OwnActions.noteBlockChange(profileId) }`. Log: own-profile fetch failed with 401 in 182 of 645 launches.

## C11
- file: `…/commands/Profile.kt`, line 53
- summary: `/clear` blocks and then unblocks the other person but ignores both results. If the unblock fails, or Grindr is closed in the gap (now at least 2–3 s, longer during a back-off), the person stays blocked with no message and the chat is opened as if all went well. Fix: check the results; if the block went through and the unblock didn't, retry and tell the user.
- failure_scenario: `/clear`; block succeeds; network drops or the user swipes Grindr away before the unblock. With `reflectInDb = false` Grindr's own block list doesn't show the block either.
- new_on_branch: yes (rewritten here; the Boolean result is new and unused)
- confidence: medium
- evidence: `Profile.kt:52-58` `GrindrPlus.httpClient.blockUser(profileId, reflectInDb = false); HumanDelay.pause(200); GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false); … openChat(…)`; `Client.kt:154` `suspend fun unblockUser(…): Boolean`, `:110-118` false for "call not sent" and non-2xx; `ServerCallLine.kt:216` `nextAllowedAt = now + HumanDelay.jitter(timings.spacingMs, random)`.

## C12
- file: `…/core/Config.kt`, line 247
- summary: Anything the mod saves while it runs on the saved copy is thrown away when live settings load, although the log says the change "stays local until it connects". One-shot switches fire again: with "Reset local database on next start", the database is wiped on every start that misses the 1.5 s window, because the `false` written back never reaches the manager. Fix: replay changes made before going live onto the live settings, or don't act on one-shot flags unless settings are live.
- failure_scenario: flag is true in the manager and in the saved copy. Start with a cold manager → `clearAllTables()` → `Config.put("reset_database", false)` not sent → live settings load with the flag still true. Next start: wiped again (saved teleport locations, album data). Same path loses a device ID generated from the ban dialog while not live (`BanManagement.kt:226`, then restart).
- new_on_branch: yes
- confidence: medium
- evidence: `GrindrPlus.kt:386-389` `if ((Config.get("reset_database", false) as Boolean)) { … database.clearAllTables(); Config.put("reset_database", false) }`; `Config.kt:247-249` `if (source != SettingsSource.LIVE) { Logger.d("Not sending settings: they aren't live …"); return`; `:124` `localConfig = loaded`; `:94` "changes stay local until it connects".

## C13
- file: `…/bridge/BridgeService.kt`, line 360
- summary: Block alerts and task results that waited in the mod's queue are logged with the time they reached the manager, not when they happened. The messages carry no time; the manager stamps them on arrival. After downtime a whole backlog shows one time, and the task health score (gaps between runs) is skewed. Fix: add the event time to `OutboxMessage.BlockEvent`/`TaskRun` and to new AIDL calls, and store that.
- failure_scenario: manager stopped overnight; 3 blocks and 30 task runs queue up. At 09:00 the link reconnects: all 33 are stored as 09:00.
- new_on_branch: yes
- confidence: high
- evidence: sender `…/core/connections/ManagerOutbox.kt:12-24` (`BlockEvent(profileId, displayName, isBlock, packageName)`, `TaskRun(taskId, success, error, durationMs)`), `ManagerLink.kt:465-471`; receiver `BridgeService.kt:360`, `:457` `put("timestamp", System.currentTimeMillis())`; reader `…/manager/tasks/TaskRunViewModel.kt:85` `sortedRuns[i].timestamp - sortedRuns[i - 1].timestamp`.

## C14
- file: `…/bridge/BridgeService.kt`, line 347
- summary: The manager confirms a block event or task result before saving it, and saves by re-reading and rewriting the whole JSON file. Killed between confirmation and write, the event is gone (Grindr already removed it from its saved queue); killed during the write, the file is broken, every later event is silently dropped and the log screen is empty until "Clear". `task_runs.json` also grows without limit. Fix: write before returning, use temp file + rename, cap the files.
- failure_scenario: 200 queued entries arrive in a burst after downtime; the user force-stops or updates the manager mid-burst → pending ones lost; a half-written file makes `JSONArray(…)` throw on every later `logBlockEvent`.
- new_on_branch: no (file handling is old; the saved-queue promise it breaks is new)
- confidence: medium
- evidence: `BridgeService.kt:346-364` `CallerGate.enforce(…); ioExecutor.execute { … JSONArray(blockEventsFile.readText().ifBlank { "[]" }) … blockEventsFile.writeText(eventsArray.toString(4))`, `:371-372` `catch (e: Exception) { Timber.tag(TAG).e(e, "Error logging block event")`; `ManagerOutbox.kt:115-130` (removed as soon as `send` returns true).

## C15
- file: `…/bridge/BridgeService.kt`, line 194
- summary: If the manager can't read its settings file for a moment (storage not ready after boot, I/O error, file empty mid-write), it answers "{}" as if there were no settings. Grindr and the manager UI take that as real settings, overwrite the saved copy with it and write defaults back, wiping everything. Fix: return an error the client can tell apart, and write the file via temp file + rename.
- failure_scenario: Grindr auto-starts right after boot; `getExternalFilesDir(null)` isn't ready → `getConfig()` returns "{}" → `cache.write({})`, Config goes LIVE with nothing → `migrateToMultiCloneFormat()` and `initHookSettings` send defaults. Hook toggles, device ID, feature flags are reset.
- new_on_branch: no (now also destroys the new saved copy)
- confidence: low-medium (mechanism certain, trigger rare)
- evidence: `BridgeService.kt:189-200` `configFile.readText().ifBlank { "{}" }` / `catch (e: Exception) { … "{}" }`; `ManagerLink.kt:328-332` `val text = svc.config … cache.write(json); lastLiveSettings = text`; `Config.kt:170-194` `if (!localConfig.has("clones")) { … writeRemoteConfig(localConfig) }`.

## C16
- file: `…/hooks/LocationSpoofer.kt`, line 81
- summary: After forced coordinates were used once and cleared, teleport silently stops working: real GPS is sent although the app says "Teleported". Clearing stores `forced_coordinates = ""`, and `Config.get` returns the default only when the key is missing, so the empty string wins over `current_location`. Fix: `ifEmpty { current_location }` in 4 places (`LocationSpoofer.kt:81`, `:94`, `:483`, `…/tasks/AlwaysOnline.kt:59`).
- failure_scenario: config holds `"forced_coordinates": ""`. `/tp 48.85,2.35` saves `current_location` and toasts "Teleported"; the `getLatitude` hook computes `""` → no override.
- new_on_branch: no
- confidence: high (mechanism); few users have forced coordinates
- evidence: `LocationSpoofer.kt:81` `(Config.get("forced_coordinates", Config.get("current_location", "")) as String).takeIf { it.isNotEmpty() }`; `Config.kt:287-289` `if (rawValue == null) { … return default }`; `GrindrPlus.kt:262-264` `Config.put("forced_coordinates", "")`, `…/commands/Location.kt:40`.

## C17
- file: `…/bridge/BridgeService.kt`, line 239
- summary: When the manager can't write its log file (storage full) and its UI has been opened in that process, each failed write logs two more lines through the same path, which fail again; the work queue doubles until the manager runs out of memory. Block events waiting behind it are lost. Fix: in these catch blocks log with Timber only.
- failure_scenario: storage full; one log line from Grindr → `appendToLog` throws → `Logger.e` + `Logger.writeRaw` → two more `writeRawLog` tasks → 4, 8, 16 …
- new_on_branch: no
- confidence: medium
- evidence: `BridgeService.kt:234-240` `ioExecutor.execute { try { checkAndManageLogSize(); appendToLog(…) } catch (e: Exception) { Logger.e("Error writing raw log entry", LogSource.BRIDGE); Logger.writeRaw(e.stackTraceToString())`; `…/core/Logger.kt:133-135` `bridge.getService()?.writeRawLog(content)`.

## C18
- file: `…/hooks/ProfileDetails.kt`, line 50
- summary: The list of boosting profiles grows forever with duplicates: every read of the grid items appends again, and each append copies the whole list. Long browsing sessions get growing memory use and a slower check on every profile open. Fix: use a `HashSet`.
- failure_scenario: 3 boosting profiles, `getItems()` read ~10×/s while scrolling → about 100k entries after an hour; each `+=` copies them all.
- new_on_branch: no
- confidence: medium (depends on how often Grindr calls `getItems()`)
- evidence: `ProfileDetails.kt:31` `private var boostedProfilesList = emptyList<String>()`; `:45-50` `hook("getItems", HookStage.AFTER) { … boostedProfilesList += callMethod(it, "getProfileId") as String`; `:92` `if (profileId in boostedProfilesList)`.

## C19
- file: `…/core/connections/ManagerOutbox.kt`, line 129
- summary: The saved queue has no size limit, is rewritten in full after every delivered message, and is read on the main thread at each launch. If the manager stays unreachable (C1, C2) it keeps growing, and the later drain does one full rewrite per message. Fix: cap it (drop oldest task results first), rewrite once per drain, load off the main thread.
- failure_scenario: unreachable for 3 months with Always Online on: ~9,000 entries parsed in `Application.attach` on every launch; on reconnect 9,000 rewrites of a ~1.5 MB file.
- new_on_branch: yes
- confidence: medium
- evidence: `ManagerOutbox.kt:98-101` (no cap for durable messages), `:129` `if (head.message.durable) rewriteDurable()`, `:75-77` `init { loadDurable() }`; `GrindrPlus.kt:152` `ManagerOutbox(File(context.filesDir, "grindrplus_outbox.jsonl"))`.

## C20
- file: `…/core/DatabaseHelper.kt`, line 37
- summary: Rows read from Grindr's database come back wrong: 64-bit numbers are cut to 32 bits and empty columns become the text "NULL". Favorites without a note or phone number are exported as "NULL", and `/lt` shows wrong timestamps. Fix: `getLong` for integers, real `null` for NULL.
- failure_scenario: `/favorites` → Export writes `123456|||hello|||NULL`.
- new_on_branch: no
- confidence: high
- evidence: `DatabaseHelper.kt:37` `Cursor.FIELD_TYPE_INTEGER -> cursor.getInt(…)`, `:41` `Cursor.FIELD_TYPE_NULL -> "NULL"`; caller `Client.kt:400-403` `…get("phone_number") as? String ?: ""`.

## C21
- file: `…/GrindrPlus.kt`, line 388
- summary: "Reset local database — will delete all local data" only clears database tables. Saved album backups (other people's photos and videos) and saved expiring media stay on disk, and the backup then reports albums as available that it can't rebuild. Fix: also delete `files/album_backup` and `files/saved_media`.
- failure_scenario: after a reset, offline: `hasBackup(id)` is true so the "can view" check succeeds, but `buildFromBackup` finds no album row and the album fails to open; the files remain.
- new_on_branch: yes for album backups (`saved_media` is old)
- confidence: high
- evidence: `GrindrPlus.kt:388` `database.clearAllTables()`; `AlbumBackup.kt:30-32` `File(GrindrPlus.context.filesDir, "album_backup")`, `:116` `albumId in store.savedAlbumIds()`, `:92` `dao.getAlbum(albumId) ?: return@runBlocking null`.

## C22
- file: `…/manager/ui/LogExplorerScreen.kt`, line 129
- summary: The debug log screen never updates after it opens, and each visit leaves one background thread blocked forever. The file-change check compares a `Path` with a `String`, and the `while (true) { watchService.take() }` loop can't be cancelled. Fix: compare `event.context().toString()`, poll with a timeout while active, close the WatchService.
- failure_scenario: open Debug logs, produce new lines → list unchanged. After 64 visits in one long-lived manager process all IO threads are stuck and the manager's loading hangs.
- new_on_branch: no
- confidence: high (no refresh), medium (thread exhaustion)
- evidence: `LogExplorerScreen.kt:118-129` `newWatchService()` … `while (true) { val key = watchService.take() … if (event.context() == log.name) {`.

## C23
- file: `…/hooks/OnlineIndicator.kt`, line 17
- summary: Until edited, two settings show one value in the manager while the mod uses another: online indicator shows 5 minutes but 3 is used; date format shows MM/dd/yyyy but yyyy-MM-dd is used. Fix: one shared default per key.
- failure_scenario: fresh install: Settings shows 5; the green dot disappears after 3 minutes.
- new_on_branch: no
- confidence: high
- evidence: `OnlineIndicator.kt:17` `Config.get("online_indicator", 3)` vs `SettingsViewModel.kt:232` `Config.get("online_indicator", 5)`; `…/ui/Utils.kt:37-38` `"date_format", "yyyy-MM-dd"` vs `SettingsViewModel.kt:214` `"date_format", "MM/dd/yyyy"`.

## C24
- file: `…/core/Logger.kt`, line 88
- summary: One `SimpleDateFormat` is shared by every thread that logs; it is not thread-safe, so log lines can carry wrong times and `format` can occasionally throw into the caller. Fix: `DateTimeFormatter` or a `ThreadLocal`.
- failure_scenario: a main-thread hook and an IO coroutine log at the same instant → garbled time; rarely an exception escapes into the logging code path.
- new_on_branch: no
- confidence: medium
- evidence: `Logger.kt:27` `private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", …)`, `:88` `dateFormat.format(Date())`.

## C25
- file: `…/utils/RetrofitUtils.kt`, line 91
- summary: If the one endpoint a hook wants to block isn't found on Grindr's service class, the hook blocks every call of that service: all chat REST calls (Chat indicators) or all profile calls (Profile views) return a fake empty success. An empty block list means "block everything", and both callers build it with `mapNotNull`. Fix: return the original service when the list is empty.
- failure_scenario: a Grindr build where `@POST("v4/chatstatus/typing")` is gone → `methodBlacklist` empty → every `ChatRestService` method returns `Success(Unit)`.
- new_on_branch: no
- confidence: low (latent; fine while the path exists)
- evidence: `RetrofitUtils.kt:91` `if (successConstructor != null && (blacklist.isEmpty() || method.name in blacklist))`; `…/hooks/ChatIndicators.kt:22-24` `blacklistedPaths.mapNotNull { RetrofitUtils.findPOSTMethod(chatRestServiceClass, it)?.name }`, `…/hooks/ProfileViews.kt:22-23`.

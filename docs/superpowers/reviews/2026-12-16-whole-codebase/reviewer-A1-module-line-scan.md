# Reviewer A1: line-by-line scan of the module runtime (code that runs inside Grindr)

Status: finder output, NOT yet verified. 35 candidates, most severe first. Paths are repo-relative.

## A1-1
- file: `app/src/main/java/com/grindrplus/core/Config.kt`, line 276
- summary: Grindr and the manager each keep their own full copy of the settings and write the whole file on every change. Whichever side saves last silently undoes the other side's changes (teleport location, new device ID, hook switches); neither side re-reads first. Fix: save only the key that changed (or have the manager merge into the current file under one lock) instead of sending a whole, possibly old, document.
- failure_scenario: Manager was opened once, so its process holds a settings copy from that moment and stays alive (foreground service). User teleports in Grindr; the module saves `current_location`. Within 6 hours the manager's background check runs `Config.put("last_news_fetch_ms", …)` and writes its older copy over the file. Next Grindr launch: teleport is gone (or an old location is back) with no message. Reverse case: user flips a hook in the manager while Grindr is still running, then teleports in Grindr; Grindr's older copy overwrites the hook change.
- new_on_branch: no (same in master). The branch adds one more path: a settings save queued while the manager was down is sent after reconnect and overwrites what the manager saved meanwhile, because `reloadFromManager` does nothing once settings are live.
- confidence: high
- evidence: Config.kt:267-277 `fun put(...) { ... writeRemoteConfig(localConfig) }`; Config.kt:28 `override fun save(json: JSONObject) = link.saveSettings(json)`; Config.kt:114 `if (source == SettingsSource.LIVE) return`; BridgeService.kt:211 `configFile.writeText(config ?: "{}")`; PushNotifs.kt:87 `Config.put("last_news_fetch_ms", System.currentTimeMillis())`

## A1-2
- file: `app/src/main/java/com/grindrplus/GrindrPlus.kt`, line 388
- summary: Turning on "Reset local database on next start" breaks the mod on every following Grindr launch: no hooks load at all. The reset runs on the main thread, where the database library refuses to work, and the switch is never turned back off. Fix: run `clearAllTables()` off the main thread and clear the flag even when the reset fails.
- failure_scenario: `reset_database = true` -> `GrindrPlus.init` (main thread) -> `initializeCore()` -> `database.clearAllTables()` throws `IllegalStateException: Cannot access database on the main thread…` -> caught as "Failed to initialize" -> `hookManager.init()` and `Config.put("reset_database", false)` never run -> same failure at every launch until the user turns the switch off by hand.
- new_on_branch: no
- confidence: high (checked: generated `GPDatabase_Impl.clearAllTables()` calls `performClear`, whose first step is `assertNotMainThread()`; the database is built without `allowMainThreadQueries`)
- evidence: `if ((Config.get("reset_database", false) as Boolean)) { ... database.clearAllTables(); Config.put("reset_database", false) }` then `hookManager.init()`

## A1-3
- file: `app/src/main/java/com/grindrplus/core/http/Interceptor.kt`, line 133
- summary: A plain network error (no signal, DNS failure) is turned into a fake "HTTP 503" (or 500) answer by the mod's own interceptor, and the new server line treats that as Grindr pushing back. The line then pauses 24-39 s, doubling up to about 13 minutes, and drops every background call in that time. Fix: let network errors reach the line as errors (status -1) - stop faking responses in the interceptor, or mark them and map them to `CallOutcome(-1, …)`.
- failure_scenario: Phone is briefly offline while any mod call runs (the old device log already shows `Network error: Unable to resolve host "grindr.mobi"` followed by `Failed to fetch own profile: HTTP 503`, 8 times). Reply code 503 -> `status in 500..599` -> "Server answered 503: backing off". Block-alert lookups and Always Online return nothing during the pause; a block/unblock/favorite typed after the network is back still waits out the pause; repeated failures while offline push the pause to minutes.
- new_on_branch: yes (the fake responses are old; the line that reacts to them is new)
- confidence: high
- evidence: Interceptor.kt:130-137 `catch (e: IOException) { ... createErrorResponse(request, 503, "Network Error") } catch (e: Exception) { ... createErrorResponse(request, 500, "Internal Error") }`; Client.kt:107 `CallOutcome(reply.code, reply)`; ServerCallLine.kt:201 `status == 429 || status in 500..599 -> {`; ServerCallLine.kt:77 `if (priority == CallPriority.BACKGROUND && clock() < backoffUntil) return null`

## A1-4
- file: `app/src/main/java/com/grindrplus/utils/HookManager.kt`, line 85
- summary: Hooks are started one after another with no protection, so one hook that throws while starting stops every hook after it for that launch. A small typo in a setting is enough. Fix: wrap each `hook.init()` in its own try/catch and carry on; parse the version name safely.
- failure_scenario: "Spoofed Version Name" (free text in the manager, no check; also filled from a remote file with no format check) is "26.9.1 " with a trailing space, or "26.9.1-beta". `DisableUpdates.init()` -> `compareVersions` -> `"1 ".toInt()` throws -> registration stops -> toast "Failed to initialize: For input string…" at every launch; Video calls, Enable unlimited, Expiring media, Feature granting, Location spoofer, Profile details, Quick block, Unlimited albums/profiles, Status Dialog and block alerts never start.
- new_on_branch: no
- confidence: high
- evidence: HookManager.kt:83-86 `hooks.values.forEach { hook -> if (Config.isHookEnabled(hook.hookName)) { hook.init()`; DisableUpdates.kt:64 `val parts1 = v1.split(".").map { it.toInt() }`

## A1-5
- file: `app/src/main/java/com/grindrplus/GrindrPlus.kt`, line 166
- summary: If the manager needs more than 1.5 s at launch, Grindr starts on the saved copy, or on defaults when there is none (first launch after install or after clearing Grindr's data). On defaults every hook is on and no device-ID or location spoof is applied until live settings arrive, so Grindr can read the real Android ID and real location in those first seconds. Fix: don't let the device-ID and location hooks answer from defaults (keep the last known spoof values somewhere a data clear doesn't remove, or make those two reads wait for live settings), and warn the user.
- failure_scenario: Device-banned user clears Grindr's data, manager process is not running. Launch: bind takes 2 s, `connected == false`, no saved copy -> `SettingsSource.DEFAULTS` -> `Config.get("android_device_id", "")` is empty -> the hook returns the real ID during login. Same for teleport: `current_location` is unknown until the link connects. Master waited up to 10 s for the manager here.
- new_on_branch: yes
- confidence: medium
- evidence: GrindrPlus.kt:166-172 `val connected = managerLink.awaitConnected(MANAGER_LAUNCH_WAIT_MS)` … `Config.initialize(packageName, ManagerSettingsBackend(managerLink))`; BanManagement.kt:73-76 `val androidId = Config.get("android_device_id", "") as String; if (androidId.isNotEmpty()) { param.setResult(androidId) }`; HookManager.kt:74 `Config.initHookSettings(hook.hookName, hook.hookDesc, true)`

## A1-6
- file: `app/src/main/java/com/grindrplus/commands/Location.kt`, line 291
- summary: Teleport accepts impossible coordinates (latitude above 90, NaN, swapped lat/lon) and saves them before anything checks them. The command then reports an error, but the bad location stays active and is kept across restarts; teleporting to a saved place with bad coordinates crashes Grindr. Fix: check the range (and finite values) before saving, work out the geohash before `Config.put`, and give the Main-scope coroutines an error handler.
- failure_scenario: `/tp 151.2093,-33.8688` (lon,lat order). `Config.put("current_location", "151.2093,-33.8688")` runs, then `coordsToGeoHash` throws -> toast "Unable to execute command", yet every `Location.getLatitude()` now returns 151.2. Or: `/save home 151.2,-33.8` then `/tp home` -> same exception inside `coroutineScope.launch` on `Dispatchers.Main` with no handler -> uncaught -> Grindr crashes, and the bad location is already saved. The "Add location" dialog has the same missing check (LocationSpoofer.kt:541-559).
- new_on_branch: no
- confidence: medium (saving before checking is certain; the crash relies on Grindr's geohash library rejecting out-of-range values, which that library does)
- evidence: Location.kt:82 `val (lat, lon) = args[0].split(",").map { it.toDouble() }`; Location.kt:291-292 `Config.put("current_location", "$lat,$lon")` / `val geohash = coordsToGeoHash(lat, lon)`; Location.kt:23 `private val coroutineScope = CoroutineScope(Dispatchers.Main)`; Location.kt:96-101 `coroutineScope.launch { ... teleportToCoordinates(location.first, location.second)`

## A1-7
- file: `app/src/main/java/com/grindrplus/hooks/antiblock/BlockAlerts.kt`, line 205
- summary: The background block check is meant to skip chats the user deleted themselves, but that memory lasts 60 seconds and the check runs at most every 2 minutes. So almost every chat the user deletes gets a profile lookup later, and a "Blocked by …" alert if that profile is no longer available (banned or removed account). Fix: when the user deletes chats, take those partners out of the saved list right away (or keep the note until the next check has used it).
- failure_scenario: User deletes three old chats with banned spam accounts at 10:00:00. Next app resume at 10:03: the three partners are missing from `chat_conversations`, `OwnActions.explains(it, null)` is false (older than 60 s) -> three lookups -> not visible -> three false "Blocked by" notifications and three entries in the manager's block log.
- new_on_branch: yes
- confidence: medium
- evidence: BlockAlerts.kt:204-205 `val toLookUp = ConversationSnapshot.vanished(previous.partners, current).filterNot { OwnActions.explains(it, null) || it in blockedByMe }`; OwnActions.kt:9 `const val MEMORY_MS = 60_000L`; BlockAlerts.kt:43 `private const val CHECK_INTERVAL_MS = 120_000L`

## A1-8
- file: `app/src/main/java/com/grindrplus/hooks/LocationSpoofer.kt`, line 81
- summary: Once a forced location from the manager has been used and then cleared, teleport stops working: the setting is left behind as an empty value, and an empty value still wins over the teleport location. Grindr shows "Teleported to…" but uses the real GPS position. Fix: treat an empty forced value as "not set" (`ifEmpty { current_location }`), or remove the key instead of storing "".
- failure_scenario: Forced coordinates were set, later removed in the manager (or the user pressed "Disable" in the `/tp` dialog) -> `Config.put("forced_coordinates", "")`. Later `/tp 40.7,-74.0`: `Config.get("forced_coordinates", <teleport>)` returns "" because the key exists -> `takeIf { it.isNotEmpty() }` is null -> no spoof. Always Online's fallback (AlwaysOnline.kt:59) and "Load from Spoofed GPS" have the same line.
- new_on_branch: no
- confidence: high
- evidence: `(Config.get("forced_coordinates", Config.get("current_location", "")) as String).takeIf { it.isNotEmpty() }` (lines 81, 94); GrindrPlus.kt:264 and commands/Location.kt:40 `Config.put("forced_coordinates", "")`; Config.kt:287 `if (rawValue == null) { ... return default }`

## A1-9
- file: `app/src/main/java/com/grindrplus/hooks/albums/AlbumBackup.kt`, line 145
- summary: Album backup files are downloaded through the single server line that every mod action uses, one at a time and with no overall time limit. While a large photo or video downloads, block/unblock/favorite/teleport calls wait, and background checks expire; the photo host's status codes also steer the line (5xx/429 pause it, a 401 would stop it). Fix: download backup files outside the line (own small queue with a call timeout) and don't report the photo host's status to the line.
- failure_scenario: User opens an untimed album with a 50 MB video on a slow connection. The download holds the line for minutes; a quick-block pressed meanwhile shows nothing until it ends; block-alert lookups queued behind it expire after 60 s.
- new_on_branch: yes
- confidence: medium
- evidence: lines 145-155 `GrindrPlus.serverLine.call(CallPriority.BACKGROUND, dedupeKey = "album-backup:…") { downloader.newCall(Request.Builder().url(url).build()).execute().use { response -> ... CallOutcome(response.code, saved) } }`; line 35 `private val downloader by lazy { OkHttpClient() }`

## A1-10
- file: `app/src/main/java/com/grindrplus/hooks/antiblock/BlockAlerts.kt`, line 192
- summary: The saved list of chat partners is not tied to an account. After logging in with another account, everyone the old account chatted with counts as "vanished": the new account looks up their profiles (10 per check) and raises "Blocked by" for any it can't see. Fix: store the owner's profile ID in the saved list and start fresh when it changes.
- failure_scenario: Account A had 120 chats. User logs out, logs in as B, restarts. First check with chats present: `previous.partners` (A's) minus B's partners = ~120 "vanished" -> B's session fetches A's contacts' profiles over the next checks, and each one not visible to B produces a false alert.
- new_on_branch: yes
- confidence: medium
- evidence: ConversationSnapshot.kt:41-45 `data class Snapshot(val partners: Set<Long>, val alerted: Set<Long>, val names: Map<Long, String> = emptyMap())` (no owner); BlockAlerts.kt:192, 204 `val previous = storeLock.withLock { store.read() }` … `ConversationSnapshot.vanished(previous.partners, current)`

## A1-11
- file: `app/src/main/java/com/grindrplus/core/Config.kt`, line 247
- summary: Settings changed inside Grindr while the manager can't be reached are silently lost. If settings aren't live they are never sent or saved and are replaced when the manager connects; if they are live but the link is down, the save waits in memory only and is gone when Grindr closes. Fix: keep such changes and apply them on top of the live settings (or write them to the saved copy), make the pending save survive a restart, and tell the user when a change can't be stored.
- failure_scenario: Manager is not reachable this session. User teleports, or presses "Generate New Device ID" on the ban screen: `Config.put` logs "Not sending settings: they aren't live" and Grindr restarts -> the saved copy never changed -> old device ID / old location, although the toast said it worked. With a saved copy in use there is no "manager not reachable" dialog either (shown only for defaults).
- new_on_branch: yes
- confidence: medium
- evidence: Config.kt:247-250 `if (source != SettingsSource.LIVE) { Logger.d("Not sending settings: they aren't live …"); return }`; Config.kt:124 `localConfig = loaded`; ManagerOutbox.kt:42 `data class SettingsSave(val json: String) : OutboxMessage(false)`; GrindrPlus.kt:172 `shouldShowBridgeConnectionError = Config.source == SettingsSource.DEFAULTS`

## A1-12
- file: `app/src/main/java/com/grindrplus/hooks/albums/AlbumBackup.kt`, line 164
- summary: The album backup decides what a failed answer means by looking for readable names (`code`, `statusCode`, `throwable`…) on Grindr's failure object. Elsewhere in this code base that object is read through short obfuscated fields, so the status is most likely never found: "no longer shared" never deletes the backup and server errors never use it. Fix: read the status from the real field (as the ban screen code does for the body) and log when the kind can't be worked out.
- failure_scenario: Owner unshares an album; Grindr answers 403 as an `HttpExceptionResponse` object. `httpCodeOf` finds none of its guessed names -> `classify(null, false)` -> `OTHER` -> saved photos stay on disk until the shared list happens to drop the album.
- new_on_branch: yes
- confidence: low (inferred from how the rest of the code reads this object; not seen running)
- evidence: AlbumBackup.kt:164 `for (name in listOf("code", "getCode", "statusCode", "getStatusCode", "httpCode", "getHttpCode"))`; AlbumBackup.kt:46-47 `listOf("throwable", "exception", "cause", "error")`; BanManagement.kt:157-158 `JSONObject(getObjectField(result.getFailValue(), "b") as String)`; AlbumBackupRules.kt:26 `httpCode == null -> AlbumFailureKind.OTHER`

## A1-13
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, line 211
- summary: The manager writes the settings file in place. If the manager is killed mid-write the file is left empty or cut off: an empty file reads as "{}" and both apps then write defaults back (all settings gone); a cut-off file can't be read, so both apps refuse to save anything from then on. Fix: write to a temp file and rename; treat blank/unreadable as "unknown", not as empty settings.
- failure_scenario: Manager process is killed during `configFile.writeText(...)`. Next start: `readText().ifBlank { "{}" }` returns "{}" -> treated as live settings -> `migrateToMultiCloneFormat()` writes a fresh default file. Or the JSON is truncated -> manager and module both fall to "not live" and every `Config.put` is ignored until the file is fixed by hand. A read error returns "{}" the same way.
- new_on_branch: no (the module's own saved copy is written safely on this branch; this file is not)
- confidence: medium (code is clear; needs a kill at the wrong moment)
- evidence: BridgeService.kt:194 `configFile.readText().ifBlank { "{}" }`; :199 `"{}"` in the catch; :211 `configFile.writeText(config ?: "{}")`

## A1-14
- file: `app/src/main/java/com/grindrplus/GrindrPlus.kt`, line 415
- summary: `executeAsync` and the task runners only catch `Exception`. Reflection helpers used inside them throw `Error`s (`InvocationTargetError`, `NoSuchFieldError`), which escape the coroutine and crash Grindr. Fix: catch `Throwable` there (rethrowing `CancellationException`).
- failure_scenario: User teleports; `FlushSession.refresh()` runs `XposedHelpers.callMethod(useCases, "a", param)` inside `executeAsync`. If Grindr's session refresh throws (for example no network), it arrives as `InvocationTargetError`, passes both `catch (e: Exception)` blocks and kills the process. Same shape in `AlwaysOnline.execute` (`getObjectField`/`callMethod`) under `TaskScheduler.periodic`.
- new_on_branch: no
- confidence: medium (escape path is certain; whether Grindr's refresh throws was not seen)
- evidence: GrindrPlus.kt:412-415 `ioScope.launch { try { block() } catch (e: Exception) {`; FlushSession.kt:37-43 `val result = XposedHelpers.callMethod(useCases, METHOD_EXECUTE, paramInstance) as Boolean … } catch (e: Exception) {`; TaskScheduler.kt:29 `} catch (e: Exception) {`

## A1-15
- file: `app/src/main/java/com/grindrplus/commands/Profile.kt`, line 55
- summary: The "clear chat" command blocks and then unblocks the other person but ignores both results. If the block goes through and the unblock fails or is dropped, the person stays blocked with no message, and the local block list isn't updated so the user can't see it. Fix: check both results, retry or warn when the unblock fails, and record the block locally until the unblock succeeds.
- failure_scenario: `/clear` -> block succeeds -> connection drops (or the line is paused/stopped) -> `unblockUser` returns false -> chat reopens as if nothing happened; the partner is blocked on Grindr's side. The gap between the two calls is now at least the line spacing (about 2.5 s, longer during a pause) instead of 0.5 s.
- new_on_branch: no (results were ignored in master too; the wider gap is new)
- confidence: medium
- evidence: lines 53-57 `GrindrPlus.httpClient.blockUser(profileId, reflectInDb = false)` / `HumanDelay.pause(200)` / `GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false)` / `GrindrPlus.runOnMainThread { openChat("$recipient:$profileId") }`

## A1-16
- file: `app/src/main/java/com/grindrplus/hooks/ExpiringMedia.kt`, line 100
- summary: Every time Grindr reads the link of an expiring photo or video that isn't saved yet, the mod starts another full download; nothing remembers that one is already running. Each download is held completely in memory, so several copies of a large video can run at once and exhaust memory. Fix: keep a set of media IDs being downloaded and stream to a file instead of loading all bytes.
- failure_scenario: A chat with a 30 MB expiring video is on screen; Grindr calls `getUrl()` five times while binding. Five downloads start, each calling `response.body?.bytes()` (about 150 MB together) -> `OutOfMemoryError` on a network thread -> crash; at best the data is used five times over.
- new_on_branch: no
- confidence: medium
- evidence: ExpiringMedia.kt:100-105 `if (!originalUrl.isNullOrEmpty() && !originalUrl.startsWith("file://")) { coroutineScope.launch { ... MediaUtils.downloadMedia(originalUrl)`; MediaUtils.kt:121 `response.body?.bytes()?.let {`

## A1-17
- file: `app/src/main/java/com/grindrplus/hooks/UnlimitedAlbums.kt`, line 491
- summary: The "shared with me" lists are rebuilt from every album the mod has ever saved, and saved albums are only removed when the user removes the share themselves. An album whose owner stopped sharing stays in the list (with its cover) forever and fails when opened. Fix: delete the saved album rows when Grindr reports the share is gone (where the backup files are already deleted).
- failure_scenario: X shares an album, the user opens the list once, X unshares. The list still shows X's album at every visit; tapping it gets Grindr's 403/404. `AlbumBackup.purge` removes only files, so the entry never goes away.
- new_on_branch: no (old list behaviour; the branch's new "share ended" handling doesn't cover it)
- confidence: medium
- evidence: UnlimitedAlbums.kt:490-492 `val dao = GrindrPlus.database.albumDao(); val dbAlbums = dao.getAlbums(); dbAlbums.mapNotNull {`; AlbumBackup.kt:118-121 `fun purge(albumId: Long, reason: String) { if (hasBackup(albumId)) { store.purge(albumId)`; the only `dao.deleteAlbum(albumId)` is at UnlimitedAlbums.kt:311

## A1-18
- file: `app/src/main/java/com/grindrplus/hooks/albums/AlbumMediaStore.kt`, line 40
- summary: An album file larger than 60 MB is downloaded up to the limit, thrown away, and never remembered as too large. Every time that album is opened the same 60 MB are downloaded again for nothing. Fix: check the reported size before downloading and remember items that are too large.
- failure_scenario: Untimed album with one 80 MB video. Each open: `store.has(...)` is false -> download -> `total > maxFileBytes` -> "too large" -> temp file deleted. Three opens on mobile data = 180 MB wasted, each time holding the server line (see A1-9).
- new_on_branch: yes
- confidence: medium
- evidence: AlbumMediaStore.kt:39-42 `total += read; if (total > maxFileBytes) { throw IllegalStateException("too large") }`; AlbumBackup.kt:144 `if (store.has(albumId, contentId, part)) return`

## A1-19
- file: `app/src/main/java/com/grindrplus/hooks/ProfileDetails.kt`, line 50
- summary: The list of boosting profiles only ever grows: each time Grindr reads the grid items, every boosting profile is appended again, and each append copies the whole list. Over a long session this uses more and more memory and makes each grid read slower. Fix: use a Set and clear it when the grid reloads.
- failure_scenario: Grid has 5 boosting profiles and `getItems()` is called 2,000 times while browsing -> 10,000 entries; each further call copies the list 5 more times and `profileId in boostedProfilesList` scans all of it.
- new_on_branch: no
- confidence: high (growth is certain; how fast depends on how often Grindr calls `getItems`)
- evidence: lines 45-51 `findClass(serverDrivenCascadeCachedState).hook("getItems", HookStage.AFTER) { ... boostedProfilesList += callMethod(it, "getProfileId") as String`

## A1-20
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, line 355
- summary: The block log and the task log are each one JSON file that is read, extended and rewritten in full for every entry, in place and with no size limit. A cut-off write leaves a file that can't be read, and from then on every new entry fails to be logged while Grindr believes it was delivered. Fix: append one line per entry (or temp file + rename), cap the size, and start a fresh file when the old one can't be read.
- failure_scenario: Manager is killed while rewriting `block_events.json`. Later block events: `JSONArray(blockEventsFile.readText()…)` throws -> "Error logging block event" -> dropped, but the module already removed them from its outbox. Separately, Always Online every 15 minutes adds about 35,000 task entries a year, each one re-reading and rewriting the whole file.
- new_on_branch: no
- confidence: medium
- evidence: BridgeService.kt:355-364 `val eventsArray = JSONArray(blockEventsFile.readText().ifBlank { "[]" }) ... blockEventsFile.writeText(eventsArray.toString(4))`; :452-461 same for `taskRunsFile`

## A1-21
- file: `app/src/main/java/com/grindrplus/core/connections/ManagerLink.kt`, line 447
- summary: Any `RemoteException` while sending one outbox message is treated as "link lost". A message the manager can never accept (too large for one call) therefore stays at the front, and the link drops and reconnects every 2 seconds with every alert and settings save stuck behind it. Fix: treat `TransactionTooLargeException` as a rejected message (drop or shorten it) and keep draining.
- failure_scenario: A very large log line is queued (raw dump mode writes whole server answers with `Logger.writeRaw(originalJson)`). `svc.writeRawLog` throws `TransactionTooLargeException` -> `linkLost` -> reconnect -> same message -> again, until 500 newer log lines push it out; block alerts wait the whole time.
- new_on_branch: yes
- confidence: low (needs an oversized message; found by reading)
- evidence: ManagerLink.kt:447-449 `} catch (e: RemoteException) { failure = "send failed: ${e.message}"; false }`; :460 `failure?.let { linkLost(conn, it) }`; ManagerOutbox.kt:120 `if (!delivered) return`

## A1-22
- file: `app/src/main/java/com/grindrplus/core/connections/ManagerOutbox.kt`, line 100
- summary: Alerts and task results waiting for the manager are kept without any limit, and the whole file is read on Grindr's main thread at every launch. If the manager stays unreachable for weeks the file keeps growing and startup slows; when it does connect, the whole file is rewritten once per delivered message. Fix: cap the saved messages (drop oldest task results first), load them off the main thread, and rewrite the file once per drain.
- failure_scenario: Manager removed or blocked from starting, Always Online on: 96 task results a day are appended. After some months `ManagerOutbox(...)` in `GrindrPlus.init` parses thousands of lines before Grindr can start; on reconnect 10,000 messages mean 10,000 full-file rewrites while holding the lock every log call needs.
- new_on_branch: yes
- confidence: medium
- evidence: ManagerOutbox.kt:98-101 `else -> { queue.add(Entry(message)); if (message.durable) appendDurable(message) }`; :75-77 `init { loadDurable() }`; :129 `if (head.message.durable) rewriteDurable()`

## A1-23
- file: `app/src/main/java/com/grindrplus/hooks/albums/AlbumBackup.kt`, line 76
- summary: Deleting a backup doesn't stop a download run that is already going for that album. The loop keeps fetching the remaining items and recreates the folder, so files of an album that was just reported as no longer shared are saved again. Fix: before each save, check that the album is still wanted (stop the loop after a purge).
- failure_scenario: 40-item album starts backing up (about 2.5 s per item). After 10 items the owner unshares it and the shared list reloads -> `purge(albumId)` deletes the folder -> items 11-40 are still downloaded and saved; if Grindr is unreachable before the next list load, those photos are shown from the backup.
- new_on_branch: yes
- confidence: medium
- evidence: AlbumBackup.kt:76-80 `contentEntities.forEach { item -> item.url?.takeIf { it.isNotBlank() }?.let { download(albumId, item.id, FULL, it) } ...`; AlbumMediaStore.kt:32 `target.parentFile?.mkdirs()`

## A1-24
- file: `app/src/main/java/com/grindrplus/utils/SuspendResultUtils.kt`, line 9
- summary: The hook that rewrites a suspended network answer is installed only after the call has already been started. If the answer arrives first (a failure that returns almost at once, such as no network), the rewrite is skipped and the hook stays behind, later firing on an unrelated answer of the same caller. Fix: put the hook in place before starting the original call, or handle the "already resumed" case and always remove the hook.
- failure_scenario: Offline, a background thread asks for an album: the call returns "suspended", the DNS failure resumes the caller on another thread within a millisecond, and only then is `invokeSuspend` hooked -> the saved backup is not shown (the one case it exists for). The leftover hook then runs `onResult` on that caller's next answer.
- new_on_branch: no (the helper is old; the new album backup depends on it for fast failures)
- confidence: low
- evidence: lines 6-13 `if (result.toString() == "COROUTINE_SUSPENDED") { val continuation = args.last()!! ... unhook = continuation.javaClass.hook("invokeSuspend", HookStage.BEFORE) { if (it.thisObject() !== continuation) return@hook`

## A1-25
- file: `app/src/main/java/com/grindrplus/utils/RetrofitUtils.kt`, line 91
- summary: In `createServiceProxy` an empty block list means "block every call". Chat indicators and Profile views build that list by looking up one server path; if the lookup finds nothing, the whole chat or profile service returns fake successes instead of the hook doing nothing. Matching is also by method name only, so other calls sharing that short name are blocked too. Fix: when the path isn't found, don't wrap the service at all; compare the `Method` itself, not its name.
- failure_scenario: Grindr renames `v4/chatstatus/typing` -> `findPOSTMethod(...)` returns null -> `methodBlacklist` is empty -> every chat REST call returns `Success(Unit)` without reaching the server: messages don't load or send.
- new_on_branch: no
- confidence: low (latent; needs the path lookup to fail)
- evidence: RetrofitUtils.kt:91 `if (successConstructor != null && (blacklist.isEmpty() || method.name in blacklist)) { successConstructor.newInstance(Unit)`; ChatIndicators.kt:22-24 `val methodBlacklist = blacklistedPaths.mapNotNull { RetrofitUtils.findPOSTMethod(chatRestServiceClass, it)?.name }`

## A1-26
- file: `app/src/main/java/com/grindrplus/core/DatabaseHelper.kt`, line 37
- summary: Values read from Grindr's database come back wrong: whole numbers are read as 32-bit (timestamps and large IDs are cut), decimals lose precision, and an empty (NULL) cell becomes the text "NULL". The favorites export therefore writes "NULL" as note or phone number, and table listings show wrong numbers. Fix: use `getLong`/`getDouble` and return a real null (or skip the column) for NULL.
- failure_scenario: A favorite has a note but no phone number (NULL). `/favorites` -> Export writes `id|||note|||NULL`. `/lt chat_messages` shows millisecond timestamps as unrelated 32-bit numbers.
- new_on_branch: no
- confidence: high (low impact)
- evidence: lines 37-41 `Cursor.FIELD_TYPE_INTEGER -> cursor.getInt(...)`, `Cursor.FIELD_TYPE_FLOAT -> cursor.getFloat(...)`, `Cursor.FIELD_TYPE_NULL -> "NULL"`; Client.kt:390 `.firstOrNull()?.get("note") as? String ?: ""`

## A1-27
- file: `app/src/main/java/com/grindrplus/commands/Utils.kt`, line 32
- summary: The `/shell` command waits for the program to finish with no time limit, never reads its error output, and keeps all normal output in memory. A program that prints many errors, or never ends, hangs the command for good and no result is ever shown. Fix: merge error output into normal output, add a timeout and an output cap.
- failure_scenario: `/shell ls -R /` prints thousands of "Permission denied" lines to the error stream; that pipe fills, the program blocks, `reader.readLine()` waits forever, and the worker thread is lost. `/shell logcat` never returns and its output grows until memory runs out.
- new_on_branch: no
- confidence: medium
- evidence: lines 32-42 `val process = Runtime.getRuntime().exec(command)` / `val reader = BufferedReader(InputStreamReader(process.inputStream))` / `while (line != null) { output.append(line)...` / `process.waitFor()`

## A1-28
- file: `app/src/main/java/com/grindrplus/commands/Profile.kt`, line 35
- summary: In `/block` and `/unblock` the first word is always taken as the profile ID, even when it is one of the options (`silent`, `no-reflect`). Typing the option without an ID blocks nobody, and with `silent` shows nothing. Fix: use the first argument as the ID only if it isn't an option word.
- failure_scenario: In a chat the user types `/block silent` to block that person quietly -> `profileId = "silent"` -> request to `/v3/me/blocks/silent` fails -> no toast because `silent` is set -> the person is not blocked.
- new_on_branch: no
- confidence: high (low impact)
- evidence: lines 35-37 `val profileId = if (args.isNotEmpty()) args[0] else sender` / `val silent = args.contains("silent")` / `val reflectInDb = !args.contains("no-reflect")` (same at 63-65)

## A1-29
- file: `app/src/main/java/com/grindrplus/GrindrPlus.kt`, line 317
- summary: The favorites/blocks import can never start. It is only called when `isImportingSomething` is true, the function itself only proceeds when it is false, and nothing ever sets it to true or creates the import files. The export toasts also point to a "Mod Settings" screen that doesn't exist. Fix: either wire the import up (one clear trigger, set the flag when it starts) or remove it and the misleading hint.
- failure_scenario: User exports favorites, moves to a new install and expects the import: `favorites_to_import.txt` is never read; `handleImports` is unreachable.
- new_on_branch: no
- confidence: high
- evidence: GrindrPlus.kt:317-318 `if (isImportingSomething) { handleImports(activity) }`; core/Utils.kt:255 `if (activity.javaClass.name == homeActivity && !isImportingSomething) {`; the only assignments in the code base are `isImportingSomething = false`

## A1-30
- file: `app/src/main/java/com/grindrplus/core/connections/ServerCallLine.kt`, line 42
- summary: The server line measures its startup hold, call spacing and pauses with the wall clock. If the phone's clock is set back (manual change or a network time correction) the line waits that much extra before the next call, so every mod action hangs. Fix: use a clock that only moves forward (`SystemClock.elapsedRealtime()`).
- failure_scenario: Clock is corrected back by 10 minutes right after a call: `nextAllowedAt - clock()` is about 10 minutes -> `delay(wait)` -> blocks, favorites and lookups all wait 10 minutes.
- new_on_branch: yes
- confidence: medium (rare trigger)
- evidence: line 42 `private val clock: () -> Long = System::currentTimeMillis`; line 122 `val wait = synchronized(lock) { nextAllowedAt } - clock()`; line 142 `val remaining = createdAt + timings.startupHoldMs - clock()`

## A1-31
- file: `app/src/main/java/com/grindrplus/core/Config.kt`, line 113
- summary: When settings switch to live, the call to the manager is made while the settings lock is held. Every settings read on Grindr's main thread (hooks, and each debug log line) waits until the manager answers. Fix: fetch the live settings first, then take the lock only to swap them in.
- failure_scenario: Manager connects 2 s after launch while Grindr is drawing its first screens. The link's worker enters `reloadFromManager`, takes the lock and calls `svc.config`; the manager is still starting and answers after 300 ms -> the main thread is stuck for those 300 ms on its next `Config.get`, and for as long as the manager takes if it hangs.
- new_on_branch: yes
- confidence: low (short in normal use; goes against the "no new main-thread waits" rule)
- evidence: Config.kt:113-117 `synchronized(lock) { if (source == SettingsSource.LIVE) return; val (loaded, loadedSource) = try { backend.load()`; ManagerLink.kt:159-161 `if (!isMainThread()) { try { val text = svc.config`

## A1-32
- file: `app/src/main/java/com/grindrplus/hooks/StatusDialog.kt`, line 217
- summary: The "Restart" button in the status dialog also deletes data that isn't cache: everything in Grindr's WebView folder (cookies, site storage) and every preferences file whose name merely contains "cache" or "temp" (a name like "attempts" matches). The dialog doesn't say anything is deleted. Fix: only clear real cache folders, match exact file names, and say what the button does.
- failure_scenario: User long-presses the tab and taps "Restart": `app_webview` is emptied and any `shared_prefs/*temp*`/`*cache*` file is removed, so web sign-in sessions and whatever those preference files held are gone after the restart.
- new_on_branch: no
- confidence: low (which Grindr files match was not checked)
- evidence: lines 202-205 `val webViewCacheDir = File(context.filesDir.parent, "app_webview") ... clearDirectoryContents(webViewCacheDir)`; line 217 `?.filter { it.name.contains("cache", ignoreCase = true) || it.name.contains("temp", ignoreCase = true) }`

## A1-33
- file: `app/src/main/java/com/grindrplus/ui/Utils.kt`, line 37
- summary: The date format from settings is turned into a formatter outside the try block, and the manager only checks that it contains month, day and year letters. A format with any other letters throws, which silently stops the rest of the profile-details hook (ID copy, hidden-details dialog) for every profile and makes `/id` fail. Fix: build the formatter inside the try with a fallback, and validate in the manager with `DateTimeFormatter.ofPattern`.
- failure_scenario: User sets the date format to `dd/MM/yyyy at HH:mm`. `DateTimeFormatter.ofPattern` throws "Unknown pattern letter: t" inside the `setProfile` hook -> the callback is abandoned on every profile open.
- new_on_branch: no
- confidence: medium
- evidence: ui/Utils.kt:37-39 `val formatter = DateTimeFormatter.ofPattern(Config.get("date_format", "yyyy-MM-dd") as String)` followed by `return try {`; SettingsViewModel.kt:218-225 validator checks only `M`, `d`, `y`

## A1-34
- file: `app/src/main/java/com/grindrplus/utils/MediaUtils.kt`, line 186
- summary: Saved expiring photos/videos are written straight to their final file, and a file that already exists is never written again. If Grindr is killed mid-save, the half-written file is treated as the saved copy forever and that photo or video stays broken. Fix: write to a temp file and rename it when complete.
- failure_scenario: Grindr is closed while a 20 MB video is being saved -> a 6 MB `<id>.mp4` remains -> later `getMediaFileUrl` returns it, `saveMedia` skips rewriting because the file exists -> the video never plays again.
- new_on_branch: no
- confidence: medium (needs a kill during the write)
- evidence: MediaUtils.kt:186-187 `if (!mediaFile.exists()) { mediaData.saveToFile(mediaFile).getOrThrow()`; :85 `FileOutputStream(file).use { it.write(this) }`

## A1-35
- file: `app/src/main/java/com/grindrplus/hooks/OnlineIndicator.kt`, line 17
- summary: The manager and the module use different built-in defaults for the same settings, so until the user saves a value the manager shows one thing and Grindr does another. Fix: keep each default in one shared place.
- failure_scenario: Fresh install: the manager shows "Online indicator duration: 5" but the hook uses 3 minutes; the manager shows date format `MM/dd/yyyy` but profiles use `yyyy-MM-dd`.
- new_on_branch: no
- confidence: high (low impact)
- evidence: OnlineIndicator.kt:17 `Config.get("online_indicator", 3)` vs SettingsViewModel.kt:232 `Config.get("online_indicator", 5)`; ui/Utils.kt:38 `"date_format", "yyyy-MM-dd"` vs SettingsViewModel.kt:214 `Config.get("date_format", "MM/dd/yyyy")`

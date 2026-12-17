# Reviewer E: wrapper, proxy, cache and adapter correctness

Status: finder output, NOT yet verified. 25 candidates, most severe first. Paths are relative to `app/src/main/java/com/grindrplus/` unless they start with `app/`.

## E1
- file: `core/http/Interceptor.kt`, line 133 (pairs with `core/connections/ServerCallLine.kt:201`)
- summary: A moment without signal is treated as "Grindr told us to slow down". The mod's own interceptor turns every connection failure into a made-up HTTP 503 (other errors into 500), and the new server line backs off on any 5xx: 24–39 s first, doubling to about 13 min, dropping every background call meanwhile. Fix: let the interceptor rethrow local failures (the line already handles a thrown request with normal spacing) so only a status the server really sent causes a back-off; same for the album CDN downloads, which also feed their status into the line (`hooks/albums/AlbumBackup.kt:154`).
- failure_scenario: Phone briefly offline -> next mod call gets UnknownHostException -> fake 503 -> back-off. During it a "blocked by" lookup returns null (no alert), and a tap on Block (Quick Block replaces Grindr's own block) sends nothing until the back-off ends. A few failed tries and the wait is ~10 min even after the signal is back.
- new_on_branch: yes
- confidence: high
- evidence: Interceptor.kt:130-133 `} catch (e: IOException) { ... createErrorResponse(request, 503, "Network Error")`, :137 `createErrorResponse(request, 500, "Internal Error")`; Client.kt:107 `CallOutcome(reply.code, reply)`; ServerCallLine.kt:201-208 `status == 429 || status in 500..599 -> { ... backoffUntil = nextAllowedAt`; :77 `if (priority == CallPriority.BACKGROUND && clock() < backoffUntil) return null`. Device log: "Network error: Unable to resolve host "grindr.mobi"" 7x, "Failed to fetch own profile: HTTP 503" 8x.

## E2
- file: `core/Config.kt`, line 276
- summary: Grindr (the mod) and the manager each keep their own full copy of the settings and save by sending the whole copy, so whichever saves next silently undoes the other's changes. The mod never re-reads once it has live settings, and the manager saves on its own in the background. Fix: let the manager's service own the file and accept single-key changes (per package) under a lock; both sides refresh instead of overwriting.
- failure_scenario: User opens the manager once (it keeps running), then teleports inside Grindr -> file has `current_location`. Within hours the manager's news/spoof check runs `Config.put("last_news_fetch_ms", ...)` with its old copy -> teleport location (or a freshly generated device ID) vanishes from the file. Next Grindr start loads the file -> real location / old device ID. Reverse: a hook toggled in the manager while Grindr runs is put back by Grindr's next `Config.put`.
- new_on_branch: no (a queued `SettingsSave` delivered after a reconnect makes late overwrites more likely)
- confidence: high
- evidence: Config.kt:267-277 `fun put(...) ... writeRemoteConfig(localConfig)`; Config.kt:114 `if (source == SettingsSource.LIVE) return`; manager/PushNotifs.kt:87 `Config.put("last_news_fetch_ms", System.currentTimeMillis())`, :131-135; bridge/BridgeService.kt:211 `configFile.writeText(config ?: "{}")`. Device log: "manager: Applied remote spoofed version" 9x (background saves by the manager do happen).

## E3
- file: `GrindrPlus.kt`, line 388
- summary: Turning on "Reset local database on next start" stops the mod from loading, on every launch. `clearAllTables()` runs on the main thread, Room refuses and throws, init stops before any hook is set up, and the switch is never turned back off. Fix: run the wipe off the main thread (e.g. `runBlocking(Dispatchers.IO)`), and clear the flag in a `finally`.
- failure_scenario: `reset_database` = true -> launch -> IllegalStateException "Cannot access database on the main thread..." -> caught as "Failed to initialize" -> no hooks, no block alerts; flag still true -> same on every launch.
- new_on_branch: no
- confidence: high
- evidence: GrindrPlus.kt:386-389 `if ((Config.get("reset_database", false) as Boolean)) { ... database.clearAllTables() / Config.put("reset_database", false)`; `init` runs from the `Application.attach` hook (main thread); `GPDatabase.create` has no `allowMainThreadQueries()`; generated `GPDatabase_Impl.clearAllTables()` calls `super.performClear(...)`, which in Room 2.7.0 calls `assertNotMainThread()` (checked in the cached room-runtime 2.7.0 class file).

## E4
- file: `hooks/DisableUpdates.kt`, line 64 (with `utils/HookManager.kt:85`)
- summary: A "Spoofed Version Name" that isn't only digits and dots (a trailing space is enough) makes most of the mod fail to load. `DisableUpdates.init()` throws while parsing it, and since nothing catches a failing hook, every hook after it in the list is skipped, including the location spoofer, and block alerts never start. Fix: parse with `toIntOrNull()` and validate the setting; wrap each `hook.init()` in its own try/catch.
- failure_scenario: User types "26.24.0 " (keyboard adds a space), or the server's version_spoof.json ever holds "26.25.0-beta" -> at launch `"0 ".toInt()` throws -> "Failed to initialize" toast -> EmptyCalls ... LocationSpoofer ... StatusDialog not set up; Grindr gets the real location.
- new_on_branch: no
- confidence: high
- evidence: DisableUpdates.kt:52 `val spoofedName = Config.get("spoofed_version_name", "26.9.1") as String`; :64 `val parts1 = v1.split(".").map { it.toInt() }`; HookManager.kt:83-85 `hooks.values.forEach { hook -> if (Config.isHookEnabled(hook.hookName)) { hook.init()`; manager/settings/SettingsViewModel.kt:162-169 (free text, no validator); manager/PushNotifs.kt:128-134 (server value only checked for non-empty).

## E5
- file: `bridge/CallerGate.kt`, line 91 (with `manager/utils/KeyStoreUtils.kt:26`)
- summary: The manager now only answers a patched Grindr whose signing key it has on record, but the key lives in the manager's cache folder and the record is only written the first time Grindr connects. If the cache was cleared before that (anyone upgrading from the old build), or the manager's data is cleared or it is reinstalled, the installed Grindr is refused for good and runs on default settings. Fix: keep the keystore in `filesDir`, record the fingerprint when the key is created or used for signing, and give the manager a way to approve an already-installed Grindr instead of refusing forever.
- failure_scenario: Grindr was patched with the old build; the manager's cache has been cleared since -> `keystore.jks` gone. Update to this build -> `certificateSha1()` is null and `known_signing_keys.txt` doesn't exist -> only Grindr's Play Store certificate is trusted -> every call throws SecurityException -> reconnect loop forever, no settings/logs/alerts. Only way out is uninstalling Grindr and patching again.
- new_on_branch: yes (the gate is new; the cache-folder keystore is old and also means a cleared cache breaks the next Grindr update with a signature mismatch)
- confidence: medium
- evidence: KeyStoreUtils.kt:26 `private val keyStoreFile = File(context.cacheDir, "keystore.jks")`; :47-48 `val current = certificateSha1()` / `if (current != null && known.add(current))` (only caller: CallerGate.kt:91 `addAll(KeyStoreUtils(context).knownCertificateSha1s())`); CallerGate.kt:70-71 `if (!allowed) { throw SecurityException(...`.

## E6
- file: `manager/utils/Download.kt`, line 260
- summary: The manager downloads the Grindr bundle and the mod over a connection that accepts a certificate for any website, and never checks the files against a known checksum. Anyone on the network path can swap in their own APK, which the manager then patches, signs and installs. Fix: remove the custom `hostnameVerifier` (trust the extra certificate only for its own host) and verify a published SHA-256 of each download.
- failure_scenario: On hostile Wi-Fi the attacker redirects `api.estopia.net` or `github.com` and presents any valid certificate for a domain they own -> accepted -> a trojaned bundle/mod passes `validateFile` (only "is it a zip") -> installed as the user's Grindr.
- new_on_branch: no
- confidence: high
- evidence: Download.kt:258-261 `OkHttpClient.Builder().sslSocketFactory(...).hostnameVerifier { _, _ -> true }.build()`; :77-78 `OkHttpDownloader(getCustomTrustedOkHttpClient(context), ...)`; manager/utils/FileUtils.kt:19 `ZipFile(file).close()`.

## E7
- file: `hooks/antiblock/BlockAlerts.kt`, line 130
- summary: When someone blocks the user while Grindr is open, the alert hangs on one background profile lookup; if that lookup is dropped or fails, the alert is lost for good. Lookups are dropped while the server line is backing off, stopped, or busy for over 60 s, and the "vanished chat" check can't catch it later because Anti Block keeps that chat in the list on purpose. Fix: on `Unknown`, remember the partner (e.g. the snapshot's retry list) and look again at the next check.
- failure_scenario: Delete event arrives during a back-off, or while one album video download holds the line for more than 60 s -> `getProfile` returns `Unknown` -> `decide` returns `NOTHING`. The chat row stays, so the resume check never sees the partner vanish -> no "blocked by" alert, ever.
- new_on_branch: yes
- confidence: medium
- evidence: BlockAlerts.kt:130-136 `val lookup = client.getProfile(partner.toString(), CallPriority.BACKGROUND)` ... `BlockDecision.NOTHING -> {}`; hooks/antiblock/BlockDecision.kt:20 `is ProfileLookup.Unknown -> BlockDecision.NOTHING`; ServerCallLine.kt:77 and :159 `now - entry.enqueuedAt > timings.backgroundShelfLifeMs`; hooks/AntiBlock.kt:70-72 `val kept = ids.filter { it is String && isOwnDelete(it) }` / `param.setArg(0, kept)`.

## E8
- file: `hooks/LocationSpoofer.kt`, line 81
- summary: After forced coordinates have been used once and then removed, teleport silently stops working: the app says "Teleported", but Grindr's own location readings are the real GPS position. Clearing stores an empty text for `forced_coordinates`, and the location hooks only fall back to the teleport location when that key is missing, not when it is empty. Fix: treat empty as not set, e.g. `(Config.get("forced_coordinates", "") as String).ifEmpty { Config.get("current_location", "") as String }`, at LocationSpoofer.kt:81, 94, 483 and tasks/AlwaysOnline.kt:59.
- failure_scenario: Forced location removed in the manager (or "Disable" tapped in the teleport dialog) -> `Config.put("forced_coordinates", "")`. Later `/tp 40.7,-74.0` -> saved and toasted, but `Config.get("forced_coordinates", <teleport>)` returns "" -> no override in `Location.getLatitude()/getLongitude()`.
- new_on_branch: no
- confidence: high (only affects people who have used forced coordinates)
- evidence: LocationSpoofer.kt:81 `(Config.get("forced_coordinates", Config.get("current_location", "")) as String).takeIf { it.isNotEmpty() }`; Config.kt:287-289 `if (rawValue == null) { ... return default }`; GrindrPlus.kt:262-264 `} else if (currentForced != "") { ... Config.put("forced_coordinates", "")`; commands/Location.kt:40 `Config.put("forced_coordinates", "")`.

## E9
- file: `hooks/albums/AlbumBackup.kt`, line 73
- summary: The album backup keeps, and can re-create, content it is meant to delete. Loading an album only adds or updates saved items, so photos the owner removed stay saved and are shown from the backup; and the background download loop keeps saving items after the album was purged, or when the purge ran before any file existed. `purge` also leaves the album's saved rows (name, picture links) behind. Fix: on each good load delete saved rows and files for items no longer in Grindr's answer; make the download loop stop once the album was purged (check a per-album marker before each save); delete the rows in `purge`.
- failure_scenario: User opens an untimed album with 30 items; downloads run for minutes on the paced line. The owner unshares, or re-shares it as view-once -> `purge` deletes what exists (or does nothing if no file is saved yet) -> the loop saves the remaining items anyway -> during the next outage `buildFromBackup` shows an album that is no longer shared.
- new_on_branch: yes
- confidence: medium
- evidence: AlbumBackup.kt:73 `dao.saveAlbumWithContent(entity, contentEntities)` (persistence/dao/AlbumDao.kt: upserts only); :76-80 `contentEntities.forEach { item -> ... download(albumId, item.id, FULL, it)` (no re-check); :118-122 `fun purge(...) { if (hasBackup(albumId)) { store.purge(albumId)` (files only); :93-94 `dao.getAlbumContent(albumId).filter { store.has(albumId, it.id, FULL) }`.

## E10
- file: `utils/SuspendResultUtils.kt`, line 9
- summary: The hook that rewrites a service result is installed after the call has already started. If the call fails very fast (offline) the caller is resumed on another thread before the hook exists: the rewrite is skipped (the album backup isn't shown) and the hook stays on that class forever, tied to the old continuation. If that continuation is resumed again later, the stale hook rewrites an unrelated value. Fix: pass the original handler a wrapping `Continuation` whose `resumeWith` rewrites the value (or install the hook before invoking the original and remove it when the call returns directly).
- failure_scenario: Offline, first album call of this run: failure arrives in ~1 ms; the first hook on a class takes several ms -> missed. For the list calls the stale hook later replaces some other resumed value with a saved album list (`handleGetAlbumsShares` always returns `createSuccess(...)`) -> wrong type in Grindr's coroutine -> crash.
- new_on_branch: no (the new album backup depends on exactly this fast-failure case)
- confidence: medium
- evidence: hooks/UnlimitedAlbums.kt:62 `val result = originalHandler.invoke(proxy, method, args)` runs first; SuspendResultUtils.kt:7-13 `val continuation = args.last()!!` ... `unhook = continuation.javaClass.hook("invokeSuspend", HookStage.BEFORE) { if (it.thisObject() !== continuation) return@hook; unhook?.forEach(XC_MethodHook.Unhook::unhook)` (`unhook` is still null if the hook fires before the assignment, so it is then never removed).

## E11
- file: `core/connections/ManagerOutbox.kt`, line 12 (with `bridge/BridgeService.kt:360` and `:457`)
- summary: Block events and task results now wait in a queue, sometimes for hours or days, but they carry no time of their own; the manager stamps them with the time they arrive. The block log and task history then show the wrong times, and a backlog all gets the same time. Fix: add an "occurred at" time to `BlockEvent` and `TaskRun`, pass it through the AIDL calls and store it.
- failure_scenario: Manager unreachable overnight; three blocks and 40 task runs are queued. Next day the link connects and drains -> all 43 entries show "just now", and the task screen's last-run/24-hour figures are wrong.
- new_on_branch: yes
- confidence: high
- evidence: ManagerOutbox.kt:12-24 `data class BlockEvent(val profileId, val displayName, val isBlock, val packageName)` / `data class TaskRun(val taskId, val success, val error, val durationMs)`; BridgeService.kt:360 and :457 `put("timestamp", System.currentTimeMillis())`.

## E12
- file: `hooks/ExpiringMedia.kt`, line 101
- summary: Every call to `getUrl()` on an expiring photo or video starts another full download into memory until the first one has been saved; nothing tracks downloads in progress. The save writes straight to the final file name, and "file exists" is taken as "saved", so a half-written file can be served as the permanent copy. Fix: keep a set of media IDs being downloaded; write to a temp file and rename.
- failure_scenario: Chat list refreshes twice while a video loads -> two (up to five) parallel downloads of the same video held in memory; with large videos this can run out of memory. If the process dies mid-write, the cut-off file is shown forever.
- new_on_branch: no
- confidence: high (the duplicate download is in the device log)
- evidence: ExpiringMedia.kt:100-105 `if (!originalUrl.isNullOrEmpty() && !originalUrl.startsWith("file://")) { coroutineScope.launch { ... MediaUtils.downloadMedia(originalUrl)`; utils/MediaUtils.kt:186-187 `if (!mediaFile.exists()) { mediaData.saveToFile(mediaFile)`. Device log: "video downloaded: N bytes" twice and "Saved video permanently for mediaId" twice, same second, same values (~3 MB).

## E13
- file: `hooks/albums/AlbumBackup.kt`, line 145
- summary: Album backup downloads (each up to 60 MB, straight from the picture servers) run on the single paced line meant for calls to Grindr. While one is downloading nothing else the mod does can go out, and the picture server's status codes steer the line. Fix: download album files outside the line (own queue, no status passed to the line), or at least hand the line a neutral status.
- failure_scenario: User opens an album with a large video on slow mobile data -> the line is held for minutes -> a tap on Block waits that long with no feedback; a queued block-alert lookup passes its 60 s limit and is dropped (see E7); a 5xx/429 from the picture server puts all Grindr calls into back-off.
- new_on_branch: yes
- confidence: medium
- evidence: AlbumBackup.kt:145-154 `GrindrPlus.serverLine.call(CallPriority.BACKGROUND, dedupeKey = "album-backup:...") { downloader.newCall(...).execute().use { ... CallOutcome(response.code, saved)`; ServerCallLine.kt:30 "One call at a time"; hooks/QuickBlock.kt:43-45 `blockUser(profileId as String)` / `param.setResult(null)`.

## E14
- file: `core/connections/ManagerLink.kt`, line 447
- summary: One message that is too big for the manager link is never dropped: the failure is treated as a lost connection, the link reconnects, tries the same message first, and fails again every ~2 s, while every alert, task result and settings save behind it waits. An oversized log line only clears once 500 newer log lines push it out; an oversized settings save never clears. Fix: treat `TransactionTooLargeException` (or the same head message failing repeatedly) as "drop this message", and cap or split raw log text.
- failure_scenario: "Dump raw assignments" is on and a response body of several hundred thousand characters is logged with `Logger.writeRaw(originalJson)` -> `svc.writeRawLog` throws TransactionTooLargeException -> `linkLost` -> reconnect -> same head -> loop for many minutes; block alerts are delayed the whole time.
- new_on_branch: yes (the old build just dropped that one log line)
- confidence: medium
- evidence: ManagerLink.kt:447-449 `} catch (e: RemoteException) { failure = "send failed: ${e.message}"; false`; :460 `failure?.let { linkLost(conn, it) }`; :358 `backoffMs = RECONNECT_START_MS`; ManagerOutbox.kt:113-120 (head kept when not delivered); hooks/AssignmentsInterceptor.kt:155 `Logger.writeRaw(originalJson)`.

## E15
- file: `bridge/BridgeService.kt`, line 347
- summary: The manager says "got it" for a block event or task result as soon as the write is queued, not when it is stored, so Grindr deletes its saved copy too early. If the manager is killed before the queued write runs, or the JSON file can't be read, the event is lost; and once `block_events.json` or `task_runs.json` is damaged (written in place, not atomically) every later event fails until the user clears the list. Fix: store before returning (or return success only after the write); on an unreadable file move it aside and start a fresh one; write through a temp file and rename.
- failure_scenario: Reconnect drains a backlog of log lines plus block events; the manager is swiped away a moment later -> the events were already removed from `grindrplus_outbox.jsonl` but never reached `block_events.json`.
- new_on_branch: no for the queue-then-return code; yes for the lost guarantee (the outbox deletes on return)
- confidence: medium
- evidence: BridgeService.kt:347 `ioExecutor.execute {` inside `logBlockEvent` (same at :444 for `logTaskRun`); :355 `val eventsArray = JSONArray(blockEventsFile.readText().ifBlank { "[]" })`; :372 `Timber.tag(TAG).e(e, "Error logging block event")` (only reaction); ManagerOutbox.kt:122-129 (removed and file rewritten as soon as `send` returns true).

## E16
- file: `bridge/BridgeService.kt`, line 194
- summary: If the settings file reads as empty or can't be read, the manager answers `{}`. Both apps accept that as the real settings, add defaults and write them back, wiping everything; if the file is half-written instead, neither app will ever write again. The file is written in place, so an interrupted write produces exactly these states. Fix: write through a temp file and rename; report "unreadable" instead of `{}`; allow Reset and Import when the file is unreadable.
- failure_scenario: Storage full, or the manager killed during `configFile.writeText` (the file is emptied first) -> next Grindr start gets `{}` -> `Config.initialize` treats it as live -> `migrateToMultiCloneFormat()` writes defaults -> hook choices, device ID, teleport, API key gone.
- new_on_branch: no
- confidence: low (needs an interrupted or failed write)
- evidence: BridgeService.kt:194 `configFile.readText().ifBlank { "{}" }`, :199 `"{}"` in the catch, :211 `configFile.writeText(config ?: "{}")`; Config.kt:170-194 (`if (!localConfig.has("clones")) { ... writeRemoteConfig(localConfig)`); Config.kt:247-249 (saves refused unless live); manager/ui/SettingsScreen.kt:144 (Reset goes through `Config.writeRemoteConfig`).

## E17
- file: `GrindrPlus.kt`, line 317
- summary: Importing favourites or blocks from `favorites_to_import.txt` / `blocks_to_import.txt` never starts. The import is only called when `isImportingSomething` is true, nothing ever sets it to true, and the import itself only runs when it is false. If it did run, a failed or unsent call still removes that entry from the file and the import reports "completed". Fix: call `handleImports(activity)` when no import is running and set the flag when one starts; drop a line from the file only when its call returned true.
- failure_scenario: User puts `blocks_to_import.txt` in place and opens Grindr -> nothing happens. With the gate fixed and the server line stopped or offline, every `blockUser` returns false, the file is emptied and deleted, and "Block import completed." is shown.
- new_on_branch: no (the ignored result is in code this branch rewrote)
- confidence: high
- evidence: GrindrPlus.kt:81 `var isImportingSomething = false`, :317 `if (isImportingSomething) { handleImports(activity) }`; core/Utils.kt:255 `if (activity.javaClass.name == homeActivity && !isImportingSomething) {`; the flag is only ever assigned `false`; core/Utils.kt:424-428 `httpClient.blockUser(id, reflectInDb = false)` then `blocksFile.writeText(blocks.drop(index + 1)...)`.

## E18
- file: `GrindrPlus.kt`, line 166
- summary: If the manager doesn't answer within 1.5 s, Grindr starts on the saved copy of the settings, or on defaults if there is none (first launch after this update, or after Grindr's data was cleared). Everything decided during startup is never revisited when the live settings arrive: which hooks are on (defaults = all on), feature flags, spoofed version, online-indicator time. Fix: when there is no saved copy wait longer once; on the switch to live settings re-read what was cached (at least the feature list) and tell the user a restart is needed when hook choices differ.
- failure_scenario: First launch after updating, manager not running (cold start over 1.5 s) -> defaults -> hooks the user had turned off are active for the whole session, and the saved device ID and teleport location are not applied until the live settings arrive a moment later (first requests go out with the real values).
- new_on_branch: yes
- confidence: medium
- evidence: GrindrPlus.kt:166-172 `val connected = managerLink.awaitConnected(MANAGER_LAUNCH_WAIT_MS)` ... `Config.initialize(packageName, ManagerSettingsBackend(managerLink))`; Config.kt:112-133 (`reloadFromManager` swaps `localConfig`, then only `registerHooks(init = false)`); utils/HookManager.kt:73-76 (default `true`) and :83-85; hooks/FeatureGranting.kt:107 `featureManager.loadFromDefinitions()` (read once). Device log: the manager needed a cold start in 192 of 645 launches ("BridgeService started").

## E19
- file: `GrindrPlus.kt`, line 415
- summary: `executeAsync` only catches `Exception`, but the Xposed helpers throw `Error`s (`InvocationTargetError`, `NoSuchMethodError`). Any such error inside an async block is uncaught on the mod's own scope and takes Grindr down. Fix: catch `Throwable` (rethrow cancellation) in `executeAsync` and in the inner catch of `FlushSession.refresh`, and give `ioScope` a `CoroutineExceptionHandler`.
- failure_scenario: User teleports from the location dialog -> `FlushSession.refresh()` -> Grindr's session-refresh method throws (e.g. no network) -> wrapped in `InvocationTargetError` -> passes both `catch (e: Exception)` blocks -> crash.
- new_on_branch: no
- confidence: low (depends on Grindr's method throwing rather than returning false)
- evidence: GrindrPlus.kt:412-415 `ioScope.launch { try { block() } catch (e: Exception) {`; hooks/FlushSession.kt:37-43 `val result = XposedHelpers.callMethod(useCases, METHOD_EXECUTE, paramInstance) as Boolean` ... `} catch (e: Exception) {`; GrindrPlus.kt:126 `CoroutineScope(SupervisorJob() + Dispatchers.IO)` (no handler).

## E20
- file: `utils/RetrofitUtils.kt`, line 91
- summary: "Chat indicators" and "Profile views" block service methods by their (obfuscated) method name instead of by the method itself, and an empty list means "block every method". Methods with different parameters can share one short name, so other calls on the same service may be answered with a fake `Success(Unit)` and never sent. Fix: compare `Method` objects (or check the annotation path at call time), and don't wrap the service when the lookup finds nothing.
- failure_scenario: The typing-status method is named `a`; every other `a(...)` on the chat service also returns `Success(Unit)` with no request -> wrong result type in Grindr. Or after a Grindr update the path isn't found -> `methodBlacklist` is empty -> the whole chat/profile service is stubbed.
- new_on_branch: no
- confidence: low (Grindr's method names can't be seen)
- evidence: RetrofitUtils.kt:91 `if (successConstructor != null && (blacklist.isEmpty() || method.name in blacklist)) { successConstructor.newInstance(Unit)`; hooks/ChatIndicators.kt:22-24 `blacklistedPaths.mapNotNull { RetrofitUtils.findPOSTMethod(chatRestServiceClass, it)?.name }`; hooks/ProfileViews.kt:22-23.

## E21
- file: `utils/RetrofitUtils.kt`, line 118
- summary: Any method without arguments called on a service wrapped by `hookService` (albums and login services) throws a NullPointerException. Java passes `args = null` for such methods; the wrapper passes it into a non-null parameter, and `BanManagement` reads `args.size`. Fix: `val safeArgs = args ?: emptyArray()` in the wrapper and pass that on.
- failure_scenario: Anything calls `service.hashCode()` or `toString()` (a log line, a hash map key) or a no-argument non-suspend service method -> NPE thrown into Grindr.
- new_on_branch: no
- confidence: low (certain once triggered; no known caller)
- evidence: RetrofitUtils.kt:117-119 `{ proxy, method, args -> invoke(invocationHandler, proxy, method, args) }` (the compiled lambda calls `Intrinsics.checkNotNull` on its arguments before `Function4.invoke`); hooks/BanManagement.kt:52 `val isLogin = args.size > 1 && ...`.

## E22
- file: `core/DatabaseHelper.kt`, line 41
- summary: Reading Grindr's database turns empty (NULL) columns into the text "NULL" and cuts whole numbers down to 32 bits. The favourites export therefore writes "NULL" as note and phone number (and an import would save them as real notes); long numbers such as timestamps come back wrong. Fix: return real nulls (`Map<String, Any?>`) and use `getLong` / `getDouble`.
- failure_scenario: A favourite with a note but no phone number -> `/favorites` -> Export writes `id|||note|||NULL`.
- new_on_branch: no
- confidence: medium
- evidence: DatabaseHelper.kt:37 `Cursor.FIELD_TYPE_INTEGER -> cursor.getInt(...)`, :41 `Cursor.FIELD_TYPE_NULL -> "NULL"`; core/http/Client.kt:390 `?.get("note") as? String ?: ""`, :403 `?.get("phone_number") as? String ?: ""`.

## E23
- file: `bridge/BridgeService.kt`, line 239
- summary: When the manager can't write its log file, the failure is logged through the same path that just failed: each failed write queues two more. The log thread spins and memory grows until the manager dies, and block events and task results (same thread) are starved. Fix: in these catch blocks use `Timber` only.
- failure_scenario: Storage full, manager app has been opened (so its `Logger` has a client): one log line fails -> "Error writing raw log entry" plus the stack trace are queued as two new writes -> both fail -> four -> endless.
- new_on_branch: no
- confidence: low (needs the log file to be unwritable)
- evidence: BridgeService.kt:238-240 `} catch (e: Exception) { Logger.e("Error writing raw log entry", LogSource.BRIDGE); Logger.writeRaw(e.stackTraceToString())` (same at :225-227); core/Logger.kt:133-135 `bridgeClient?.let { bridge -> ... bridge.getService()?.writeRawLog(content)`.

## E24
- file: `hooks/ProfileDetails.kt`, line 50
- summary: The list of boosting profiles grows on every read of the grid's cached items, with no check for duplicates, and each addition copies the whole list. Over a long session this slows the main thread, and a profile stays marked "(Boosting)" after it stops. Fix: use a mutable set and rebuild it per read.
- failure_scenario: An hour of browsing with frequent `getItems()` reads -> tens of thousands of duplicate entries; every further read copies them again.
- new_on_branch: no
- confidence: low (depends on how often Grindr calls `getItems()`)
- evidence: ProfileDetails.kt:31 `private var boostedProfilesList = emptyList<String>()`; :50 `boostedProfilesList += callMethod(it, "getProfileId") as String`; :92 `if (profileId in boostedProfilesList)`.

## E25
- file: `manager/utils/StorageUtils.kt`, line 52
- summary: The manager's "clean up" button never removes old Grindr bundles: it looks for `grindr-*.xapk`, but bundles are saved as `grindr-<version>.zip`. Each bundle (100 MB or more) stays forever while the app reports the cleanup as done. Fix: match `.zip`.
- failure_scenario: After a few Grindr versions, several hundred MB of old bundles sit in the manager's files folder; the cleanup button doesn't free them.
- new_on_branch: no
- confidence: high
- evidence: StorageUtils.kt:52 `if (file.name.startsWith("grindr-") && file.name.endsWith(".xapk")) {`; manager/installation/Installation.kt:37 `private val bundleFile = File(folder, "grindr-$version.zip")`.

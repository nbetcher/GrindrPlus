# Reviewer D: language and platform pitfalls (Kotlin, coroutines, Android, Xposed, Room, OkHttp, org.json)

Status: finder output, NOT yet verified. 30 candidates, most severe first. All paths are under `app/src/main/java/com/grindrplus/` unless shown in full.

## D1. "Reset database" switch disables every hook on every launch
- file: `GrindrPlus.kt` line 388
- summary: Turning on "Reset local database on next start" makes every later Grindr launch run with no hooks. Init runs on the main thread (from `Application.attach`) and calls Room's `clearAllTables()`, which throws there; init stops before `hookManager.init()` and the flag is never cleared. Fix: run the reset off the main thread, and clear the flag even when the reset fails.
- failure_scenario: Flip the switch, open Grindr → toast "Failed to initialize: Cannot access database on the main thread…" → no location spoofing, no anti-detection, no block alerts. Repeats on every launch until the switch is turned off by hand.
- new_on_branch: no
- confidence: high
- evidence: `GrindrPlus.kt:386-389` `if ((Config.get("reset_database", false) as Boolean)) { … database.clearAllTables(); Config.put("reset_database", false)`. `GPDatabase.kt:37-40` has no `allowMainThreadQueries()`. Generated `GPDatabase_Impl.clearAllTables()` calls `super.performClear(true, …)`, and room-runtime 2.7.0 `performClear` starts with `assertNotMainThread()` (checked in the bytecode). Switch: `SettingsViewModel.kt:349-354`.

## D2. Grindr and the manager overwrite each other's settings
- file: `core/Config.kt` line 276
- summary: Each process keeps its own full copy of the settings and every save writes the whole copy, so the last writer silently undoes the other side's changes. The manager's background news/spoof check does this unattended about every 6 hours, from a copy refreshed only when its screen is opened. Fix: save single keys through a read-modify-write call inside `BridgeService` under one lock, or re-read and merge before each write.
- failure_scenario: 09:00 open the manager. 09:30 teleport in Grindr (`current_location` saved). Within 6 h the manager runs `Config.put("last_news_fetch_ms", …)` from its 09:00 copy and the teleport is gone from the file. Next Grindr restart: teleport is off and the real location is sent. The same happens to a regenerated device ID (its one-time flag is already used up) and, the other way round, to a hook turned off in the manager while Grindr was alive. Changes made in Grindr while it runs on the saved copy are also dropped when live settings replace it.
- new_on_branch: no (the saved-copy replacement adds one more way to lose a change)
- confidence: high
- evidence: `Config.kt:267-277` `fun put(…) { … writeRemoteConfig(localConfig) }`; `Config.kt:114` `if (source == SettingsSource.LIVE) return`; `PushNotifs.kt:87` `Config.put("last_news_fetch_ms", …)`, `:131-135`; `BridgeService.kt:103-114`. Device log: nine "manager: Applied remote spoofed version" lines 6–7 h apart (2026-11-09 13:28 to 11-11 15:51), each an unattended whole-settings write.

## D3. A malformed spoofed version name stops 16 hooks from starting
- file: `hooks/DisableUpdates.kt` line 64
- summary: If the spoofed version name isn't plain `digits.digits.digits`, every hook listed after "Disable updates" never starts, including Location spoofer and Profile views, and block alerts never start either. `compareVersions` calls `toInt()`, the exception leaves `init()`, and `HookManager.registerHooks` has no per-hook try/catch. Fix: use `toIntOrNull()`, wrap each `hook.init()` in its own try/catch, and validate the field.
- failure_scenario: Type "26.24.0 " (trailing space), "v26.24.0" or "26.24.0-beta" in "Spoofed Version Name" → next launch shows "Failed to initialize: For input string…" → the first 10 hooks work, the other 16 don't; the real location is sent although a teleport location is set.
- new_on_branch: no
- confidence: high
- evidence: `DisableUpdates.kt:64` `val parts1 = v1.split(".").map { it.toInt() }`; `HookManager.kt:83-86` `hooks.values.forEach { hook -> if (Config.isHookEnabled(hook.hookName)) { hook.init()`; `SettingsViewModel.kt:161-169` (field has no validator); `PushNotifs.kt:133` (the remote feed only checks `code.toIntOrNull()`).

## D4. A network hiccup is treated as "Grindr says back off"
- file: `core/http/Interceptor.kt` line 133 (acted on at `core/connections/ServerCallLine.kt` line 201)
- summary: The mod's own interceptor turns any `IOException` into a made-up HTTP 503 (and any other exception into 500). The new call line then backs off 30 s, doubling to 10 min, drops all background calls and makes user actions wait. Album-backup downloads also feed CDN status codes into the same line state. Fix: report network errors as "no status" (no back-off), and don't pass CDN statuses to the line.
- failure_scenario: No signal for a moment at launch → own-profile fetch gets the fake 503 → 30 s back-off; Always Online and block-alert lookups come back "not sent"; `/block` or a teleport update waits. A few failures in a row (subway, weak Wi-Fi) → waits of up to about 13 min with no feedback, even after the network is back.
- new_on_branch: yes
- confidence: high
- evidence: `Interceptor.kt:130-133` `catch (e: IOException) { … createErrorResponse(request, 503, "Network Error")`, `:134-137` (500); `ServerCallLine.kt:201-212` `status == 429 || status in 500..599 -> { … backoffUntil = nextAllowedAt … dropped.addAll(background)`; `AlbumBackup.kt:154` `CallOutcome(response.code, saved)`. Old-build log: 8× "Failed to fetch own profile: HTTP 503", 7× "Network error: Unable to resolve host "grindr.mobi"".

## D5. A live block alert is lost for good when its profile lookup doesn't run
- file: `hooks/antiblock/BlockAlerts.kt` line 130
- summary: When Grindr's "conversation deleted" event arrives, the mod looks the person up once at background priority. If that lookup is dropped or fails, nothing is sent and nothing retries. The Anti Block hook keeps the chat, so the person never "vanishes" and the background check can't catch it either. Fix: on an unknown result, remember the person and look them up again in the background check; give live lookups user priority or a longer shelf life.
- failure_scenario: Someone blocks the user 20 s after a network blip started a back-off (D4), or while a large album download holds the line for over 60 s → `getProfile` returns Unknown → no alert, ever.
- new_on_branch: yes
- confidence: medium
- evidence: `BlockAlerts.kt:130-136` `val lookup = client.getProfile(partner.toString(), CallPriority.BACKGROUND)` … `BlockDecision.NOTHING -> {}`; `BlockDecision.kt:20` `is ProfileLookup.Unknown -> BlockDecision.NOTHING`; `ServerCallLine.kt:77` `if (priority == CallPriority.BACKGROUND && clock() < backoffUntil) return null`; `AntiBlock.kt:70-72` (delete removed from the list, chat stays); `BlockAlerts.kt:204` `vanished(previous.partners, current)`.

## D6. Settings file can be emptied or left unreadable; "Reset settings" can't repair it
- file: `bridge/BridgeService.kt` line 211 (read side: lines 194 and 199)
- summary: The settings file is rewritten in place with no lock, and a blank or unreadable file is handed to callers as a valid empty settings object. A cut-short write (storage full, process killed, two writers) loses every setting or leaves a file nobody can parse. Fix: write to a temp file and rename, use one lock for read and write, return an error instead of "{}", and let Reset/Import write even when the current settings aren't live.
- failure_scenario: (a) Storage full → `writeText` truncates then fails → next `getConfig()` returns "{}" → Grindr takes it as live, overwrites its saved copy with `{}` and writes defaults back: disabled hooks, forced location and spoofed device ID are gone. (b) Only part of the JSON lands → neither side can parse it → settings never become "live" → every save is refused, including "Reset settings" and "Import settings", until the file is deleted by hand.
- new_on_branch: no (new part: the `{}` also replaces Grindr's saved copy)
- confidence: high on the mechanics; it happens rarely
- evidence: `BridgeService.kt:194` `configFile.readText().ifBlank { "{}" }`, `:199` `"{}"` in the catch, `:211` `configFile.writeText(config ?: "{}")`; `ManagerLink.kt:330-332` `cache.write(json)`; `Config.kt:247-250` (save refused unless LIVE); `SettingsScreen.kt:144`. `block_events.json` (`:364`) and `task_runs.json` (`:461`) are rewritten in place the same way, never trimmed, and fully re-read on every event.

## D7. Install, Clone and Clean Up stop working after the manager screen is recreated
- file: `manager/MainActivity.kt` line 561
- summary: `activityScope` is one process-wide scope, and `onDestroy` cancels it for good. The process outlives the screen because of the foreground service, so after one rotation, dark-mode switch or split-screen change, those buttons do nothing until the app is force-stopped. Fix: use a ViewModel scope (or a fresh scope per activity) and stop cancelling a shared top-level scope.
- failure_scenario: Open manager, rotate, tap Install → "Installing…" is set, `activityScope.launch` never runs, and the button stays disabled forever. Rotating during an install cancels it and reports it as failed.
- new_on_branch: no
- confidence: high
- evidence: `MainActivity.kt:94` `internal val activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())`; `:560-561` `override fun onDestroy() { activityScope.cancel()`; `InstallScreen.kt:142, 183, 329, 512`; the manifest sets no `configChanges` on `MainActivity`.

## D8. APK and mod downloads accept a certificate for any host
- file: `manager/utils/Download.kt` line 260
- summary: The download client turns host-name checking off and trusts an extra bundled root certificate. Anyone on the network path with any valid certificate can swap the Grindr bundle or the mod. The manager only checks that it's a ZIP, then signs and installs it. Fix: remove the `hostnameVerifier` override and verify a checksum from the manifest.
- failure_scenario: Install over public Wi-Fi; an attacker redirects the download host and presents a valid certificate for another domain → the swapped APK set is patched, signed with the manager's key and offered for install as Grindr.
- new_on_branch: no
- confidence: high
- evidence: `Download.kt:258-260` `.sslSocketFactory(sslContext.socketFactory, combinedTrustManager).hostnameVerifier { _, _ -> true }`; `FileUtils.kt:17-20` (the only validation is `ZipFile(file).close()`).

## D9. Signing key is kept in the cache folder
- file: `manager/utils/KeyStoreUtils.kt` line 26
- summary: The key that signs every patched Grindr and clone sits in `cacheDir`, which Android or the user can wipe at any time. Afterwards the next install uses a new key, the update fails with a signature mismatch, and Grindr has to be uninstalled (losing its local data). On this branch an existing install whose key was lost before the "known keys" record existed is also refused by `CallerGate`. Fix: keep the keystore in `filesDir` and move an existing one over on first run.
- failure_scenario: "Clear cache" (or the system trimming caches when storage is low) → next GrindrPlus update → INSTALL_FAILED_UPDATE_INCOMPATIBLE → "uninstall Grindr first". If the cache was cleared before upgrading to this branch, Grindr gets "manager refused this app" on every connect and runs on defaults.
- new_on_branch: no (the refusal by the manager is new)
- confidence: high
- evidence: `KeyStoreUtils.kt:26` `private val keyStoreFile = File(context.cacheDir, "keystore.jks")`; comment at `:28-29`; `CallerGate.kt:89-92`.

## D10. A failed log write makes the manager log about it through the same path, doubling each time
- file: `bridge/BridgeService.kt` line 239 (same at line 226)
- summary: When appending to the log file fails, the catch block logs two more lines through `Logger`, which in the manager process calls `writeRawLog` again. Each failure queues two more writes, so the queue grows without limit until the manager runs out of memory. Fix: in these catch blocks log to Logcat only.
- failure_scenario: Storage full, manager screen opened earlier in this process → one failed append → 2, 4, 8… queued writes → OutOfMemoryError in the manager.
- new_on_branch: no
- confidence: medium
- evidence: `BridgeService.kt:238-241` `catch (e: Exception) { Logger.e("Error writing raw log entry", LogSource.BRIDGE); Logger.writeRaw(e.stackTraceToString()) }`; `Logger.kt:133-135` `bridge.getService()?.writeRawLog(content)`.

## D11. Install result receiver is open to other apps, and the wait has no timeout
- file: `manager/utils/SessionInstaller.kt` line 202 (also lines 133 and 45)
- summary: During an install the manager registers an exported receiver and starts whatever Intent the broadcast carries. Any app can fake a result or make the manager launch an Intent of its choice. If no final status ever arrives, the plain `suspendCoroutine` never resumes and the screen stays on "Installing…". Fix: use `RECEIVER_NOT_EXPORTED`, check the session id, and use `suspendCancellableCoroutine` with a timeout.
- failure_scenario: Another app sends `com.grindrplus.INSTALL_COMPLETE` with `STATUS_PENDING_USER_ACTION` and its own `EXTRA_INTENT` during an install → the manager calls `startActivity` on it. Or the user backs out of the system confirm dialog and no abort status is delivered → stuck.
- new_on_branch: no
- confidence: medium
- evidence: `SessionInstaller.kt:198-203` `ContextCompat.registerReceiver(…, ContextCompat.RECEIVER_EXPORTED)`; `:120-133` `intent.getParcelableExtra(Intent.EXTRA_INTENT) … context.startActivity(confirmationIntent)`; `:45` `suspendCoroutine { continuation ->`.

## D12. Expiring media is downloaded several times at once and half-written files are used
- file: `hooks/ExpiringMedia.kt` line 100
- summary: Every `getUrl()` call starts another full in-memory download until the first has been saved, and a file counts as saved as soon as it exists. Media is fetched in parallel copies, a file still being written can be handed to Grindr, and a file cut short by a crash or full storage stays broken forever. Fix: one download per media id, write to a temp file and rename, and use only finished files.
- failure_scenario: Open one expiring video → two identical downloads start in the same second → the second sees the file exist mid-write and caches its path → Grindr plays a truncated file. With large videos the parallel copies can exhaust memory.
- new_on_branch: no
- confidence: high
- evidence: `ExpiringMedia.kt:100-101` `if (!originalUrl.isNullOrEmpty() && …) { coroutineScope.launch {`; `MediaUtils.kt:186-187` `if (!mediaFile.exists()) { mediaData.saveToFile(mediaFile)`; `:231-233` `if (defaultFile.exists()) { return "file://…"`; `:121` `response.body?.bytes()`. Old-build log: two "video downloaded: 3192933 bytes" and two "Saved video permanently" lines for one media id within one second.

## D13. Album backup downloads hold up every other mod call
- file: `hooks/albums/AlbumBackup.kt` line 145
- summary: Backup downloads (up to 60 MB each, from the CDN) run on the one-at-a-time server line. While one runs, nothing else goes out, including things the user just tapped, and background calls queued behind it for over 60 s are dropped. Fix: download media outside the line and keep only Grindr API calls on it.
- failure_scenario: Open an untimed album with 20 videos on mobile data → `/block` typed now waits for the current video to finish; a block-alert lookup queued meanwhile passes its 60 s shelf life and is dropped (see D5).
- new_on_branch: yes
- confidence: medium
- evidence: `AlbumBackup.kt:145-149` `GrindrPlus.serverLine.call(CallPriority.BACKGROUND, …) { downloader.newCall(…).execute().use {`; `AlbumMediaStore.kt:14` `maxFileBytes: Long = 60L * 1024 * 1024`; `ServerCallLine.kt:158-159`.

## D14. Teleport coordinates are never range-checked; a saved bad location crashes Grindr
- file: `commands/Location.kt` line 291
- summary: Coordinates are stored before anything validates them, and no path checks that latitude is within ±90 and longitude within ±180. A swapped pair becomes the spoofed location. Teleporting to a saved location with such values crashes Grindr, because the geohash error escapes a coroutine that has no handler. Fix: validate before `Config.put` in `/tp`, `/save` and the Add Location dialog, and catch errors inside the launched block.
- failure_scenario: `/tp 151.2 -33.8` (swapped) → "Unable to execute command", but `current_location` is now "151.2,-33.8" and every `Location.getLatitude()` in Grindr returns 151.2 across restarts. `/save syd 151.2 -33.8` then `/tp syd` → `InvocationTargetException` from `coordsToGeoHash` inside `coroutineScope.launch` → crash.
- new_on_branch: no
- confidence: medium
- evidence: `Location.kt:291-292` `Config.put("current_location", "$lat,$lon")` then `val geohash = coordsToGeoHash(lat, lon)`; `:23` `CoroutineScope(Dispatchers.Main)`; `:96-101`; `LocationSpoofer.kt:541-559` (no range check); `LocationSpoofer.kt:81-86`.

## D15. Errors from XposedHelpers escape `catch (e: Exception)` in the mod's coroutines and proxies
- file: `GrindrPlus.kt` line 415 (`executeAsync`)
- summary: `XposedHelpers.callMethod`/`getObjectField` throw `Error` types, which `catch (e: Exception)` misses. The mod's scopes have no exception handler, so one such error inside a coroutine kills Grindr. Several proxy handlers have no catch at all, so anything thrown there lands in Grindr's own code. Fix: catch `Throwable` at these boundaries and add a `CoroutineExceptionHandler` to the scopes.
- failure_scenario: Teleport → `FlushSession.refresh()` → Grindr's refresh call throws → `InvocationTargetError` passes both catches → uncaught in `ioScope` → crash. This relies on Grindr's method throwing, which couldn't be confirmed.
- new_on_branch: no
- confidence: medium (the mechanism is certain, the trigger is not)
- evidence: `GrindrPlus.kt:126` `CoroutineScope(SupervisorJob() + Dispatchers.IO)`, `:412-416` `catch (e: Exception)`; `FlushSession.kt:37-43`; `core/TaskScheduler.kt:29`; `commands/Location.kt:279-284`. Proxy handlers with no catch: `LocalSavedPhrases.kt:73-121`, `UnlimitedProfiles.kt:83-119`, `BanManagement.kt:52` (`args.size` when `args` is null).

## D16. "Share logs" on the install console crashes the manager when the upload fails
- file: `manager/ui/ConsoleLogger.kt` line 103
- summary: `uploadAndShare` opens a raw socket to termbin.com:9999 and throws on any network problem. This call site has no try/catch and runs in `rememberCoroutineScope`, so the exception is uncaught. Fix: wrap it in try/catch and show a message, as `LogExplorerScreen` already does.
- failure_scenario: Install fails with no internet (or port 9999 is blocked) → tap Share → `UnknownHostException` → manager crashes.
- new_on_branch: no
- confidence: high
- evidence: `ConsoleLogger.kt:101-103` `scope.launch { … uploadAndShare(logs, context)`; `MiscUtils.kt:11` `Socket("termbin.com", 9999).use {`.

## D17. Debug log screen never refreshes and leaks a thread on every visit
- file: `manager/ui/LogExplorerScreen.kt` line 129
- summary: The change check compares a `Path` with a `String`, which is always false, so new log lines never appear. The `while (true) { watchService.take() }` loop can't be cancelled when the screen closes, so each visit leaves an IO thread and a file watcher behind. Fix: compare `event.context().toString()`, wait with `runInterruptible` (or poll and check `isActive`), and close the watch service in `finally`.
- failure_scenario: Open Debug logs → list stays stale. After 64 opens in one process lifetime all `Dispatchers.IO` threads are parked and the manager stops loading (blank screen, installs hang) until force-stopped.
- new_on_branch: no
- confidence: high
- evidence: `LogExplorerScreen.kt:125-129` `while (true) { val key = watchService.take() … if (event.context() == log.name) {`.

## D18. "Reset chat" can leave the other person blocked without saying so
- file: `commands/Profile.kt` line 55
- summary: `/clear` blocks, then unblocks, and ignores both results. If the unblock fails or isn't sent, the person stays blocked and the chat is reopened as if it worked. Fix: check the block result first, then retry or report a failed unblock.
- failure_scenario: `/clear` → block succeeds → connection drops or the line starts a back-off → `unblockUser` returns false → no toast; the other user is now really blocked.
- new_on_branch: no (rewritten on this branch with the same gap)
- confidence: medium
- evidence: `Profile.kt:52-57` `GrindrPlus.httpClient.blockUser(profileId, reflectInDb = false) … GrindrPlus.httpClient.unblockUser(profileId, reflectInDb = false)` (results unused).

## D19. One oversized message blocks the outbox and makes the link reconnect in a loop
- file: `core/connections/ManagerLink.kt` line 447
- summary: `TransactionTooLargeException` is a `RemoteException`, so `drain()` drops the link and keeps the same message at the head; after reconnecting it fails again. Fix: treat that exception as a bad message (drop or split it) and reconnect only on a dead link.
- failure_scenario: A raw log of several hundred KB is queued (for example a raw response dump) → send fails → reconnect 2 s later → same failure, until about 500 newer log lines push it out. Meanwhile alerts, notifications and settings saves aren't delivered.
- new_on_branch: yes
- confidence: medium
- evidence: `ManagerLink.kt:447-449` `catch (e: RemoteException) { failure = "send failed: ${e.message}"; false }`, `:460` `failure?.let { linkLost(conn, it) }`; `ManagerOutbox.kt:115-120`.

## D20. Log ZIP export fails unless stock-name Grindr is installed
- file: `manager/utils/FileOperationHandler.kt` line 149
- summary: The device-info section looks up `com.grindrapp.android` without handling "not found", and the outer catch turns that into a failed export. Fix: catch `NameNotFoundException` for that lookup and write "not installed".
- failure_scenario: Install failed after Grindr was uninstalled, or only a clone exists → Debug logs → Export → "Failed to create logs package".
- new_on_branch: no
- confidence: high
- evidence: `FileOperationHandler.kt:149` `val grindrPackageInfo = context.packageManager.getPackageInfo(GRINDR_PACKAGE_NAME, 0)`.

## D21. Clearing "Custom Manifest URL" breaks the Install tab
- file: `manager/ui/InstallScreen.kt` line 98
- summary: A blank value becomes `null`, and `manifestUrl.toString()` passes the text "null" as the URL instead of falling back to the default list. Fix: `.ifBlank { DATA_URL }`.
- failure_scenario: Empty the field → Install tab shows "Expected URL scheme 'http' or 'https' but no scheme was found for null" after three retries; no versions listed.
- new_on_branch: no
- confidence: high
- evidence: `InstallScreen.kt:98` `(Config.get("custom_manifest", DATA_URL) as String).ifBlank { null }`, `:101` `viewModel.loadVersionData(manifestUrl.toString())`.

## D22. List of boosting profiles grows without limit
- file: `hooks/ProfileDetails.kt` line 50
- summary: The hook runs after every `getItems()` call and re-adds every boosting profile each time, copying the whole list on each add. Over a long browsing session the thread reading the grid gets slower and slower. Fix: use a concurrent `Set`.
- failure_scenario: An hour of scrolling with a few boosting profiles in view → hundreds of thousands of duplicates; each further `getItems()` copies the list several times.
- new_on_branch: no
- confidence: medium
- evidence: `ProfileDetails.kt:31` `private var boostedProfilesList = emptyList<String>()`; `:49-50` `boostedProfilesList += callMethod(it, "getProfileId") as String`.

## D23. `/shell` can hang the thread that sends messages
- file: `commands/Utils.kt` line 42
- summary: The command runs inside the message-send hook, reads only standard output, and waits with no timeout. A command that never ends, or one that fills standard error, blocks that thread for good. Fix: run it in the background with a timeout, merge stderr, and destroy the process on timeout.
- failure_scenario: `/shell logcat`, or `/shell ls -R /` (floods stderr with "Permission denied") → `readLine()`/`waitFor()` never return.
- new_on_branch: no
- confidence: medium
- evidence: `Utils.kt:32-42` `Runtime.getRuntime().exec(command)` … `BufferedReader(InputStreamReader(process.inputStream))` … `process.waitFor()`.

## D24. Database query helper changes the values it returns
- file: `core/DatabaseHelper.kt` line 37
- summary: Integer columns are read with `getInt` (64-bit values cut to 32 bits), real columns with `getFloat`, and SQL NULL becomes the text "NULL". Fix: use `getLong`/`getDouble` and return null for NULL.
- failure_scenario: `/list_table` shows timestamps and large ids as wrong numbers. `/favorites` → Export writes the literal "NULL" as note or phone number when only one of the two is set.
- new_on_branch: no
- confidence: high
- evidence: `DatabaseHelper.kt:37-41` `FIELD_TYPE_INTEGER -> cursor.getInt(…)`, `FIELD_TYPE_FLOAT -> cursor.getFloat(…)`, `FIELD_TYPE_NULL -> "NULL"`; `core/http/Client.kt:386-390, 399-403` `… as? String ?: ""`.

## D25. Messages starting with the command prefix vanish even when they aren't commands
- file: `hooks/ChatTerminal.kt` line 29
- summary: Any text starting with the prefix is removed before sending. If no command matches, nothing happens and the user gets no feedback. Fix: swallow only when a command matched, or show "Unknown command".
- failure_scenario: Send "/s" or "/r/something" with the default prefix → not sent, nothing shown.
- new_on_branch: no
- confidence: medium
- evidence: `ChatTerminal.kt:28-30` `if (text.startsWith(commandPrefix)) { param.setResult(null) … CommandHandler(sender, recipient).handle(text.substring(1))`; `commands/CommandHandler.kt:34-36`.

## D26. A date format the manager accepts can still break profile details
- file: `ui/Utils.kt` line 37
- summary: The formatter is built outside the try block, and the manager only checks that the pattern contains M, d and y. An invalid pattern throws inside the profile hook and the `/id` command. Fix: build the formatter inside the try with a fallback, and validate with `DateTimeFormatter.ofPattern` in the manager.
- failure_scenario: Set "MM/dd/yyyy at HH:mm" ('t' isn't a pattern letter) → `IllegalArgumentException` in the `setProfile` hook → profile ID and details features stop; `/id` says "Unable to execute command".
- new_on_branch: no
- confidence: medium
- evidence: `ui/Utils.kt:37-38` `val formatter = DateTimeFormatter.ofPattern(Config.get("date_format", "yyyy-MM-dd") as String)` (before `return try`); `SettingsViewModel.kt:218-225`; `ProfileDetails.kt:87-88`.

## D27. With "Camouflage app" on, tapping the news notification does nothing
- file: `manager/utils/AppIconManager.kt` line 49 (target built at `manager/PushNotifs.kt` line 172)
- summary: Camouflage disables the `MainActivity` component itself, and the news notification still targets that class by name. Fix: keep `MainActivity` enabled and switch only launcher aliases, or build the intent with `getLaunchIntentForPackage`.
- failure_scenario: Discreet icon on → "GrindrPlus News" notification → tap → nothing opens.
- new_on_branch: no
- confidence: medium
- evidence: `AppIconManager.kt:41-51` (disables `com.grindrplus.manager.MainActivity`); `PushNotifs.kt:169-173` `Intent(context, MainActivity::class.java)`.

## D28. One `SimpleDateFormat` is shared by every thread that logs
- file: `core/Logger.kt` line 27
- summary: That class isn't thread-safe. Two threads logging at the same moment can produce wrong timestamps or an exception thrown out of `Logger.log` into the hook or coroutine that was logging. Fix: use `DateTimeFormatter` or a per-thread formatter.
- failure_scenario: A hook thread and an IO coroutine log in the same instant → garbled timestamp or `ArrayIndexOutOfBoundsException` from `format()`.
- new_on_branch: no
- confidence: low (no garbled timestamps in the 27,811 lines of the old-build log)
- evidence: `Logger.kt:27` `private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())`, `:88`. Same pattern at `persistence/mappers/AlbumMapper.kt:13` and `persistence/converters/DateConverter.kt:11`.

## D29. Saved outbox messages are never capped and the file is rewritten after every delivery
- file: `core/connections/ManagerOutbox.kt` line 129
- summary: Durable messages pile up without limit while the manager is unreachable, the whole file is loaded on the main thread at launch, and it is rewritten in full after each delivered message while holding the lock every log call needs. Fix: cap or age out task-run entries and rewrite once per drain.
- failure_scenario: Manager uninstalled or refusing this install for weeks with Always Online on → thousands of lines → on reconnect, n deliveries each rewrite up to n lines, and every thread that logs waits behind them.
- new_on_branch: yes
- confidence: low
- evidence: `ManagerOutbox.kt:98-101` (no cap), `:129` `if (head.message.durable) rewriteDurable()`, `:140-157`; `GrindrPlus.kt:152`.

## D30. Call pacing and "own action" memory use the wall clock
- file: `core/connections/ServerCallLine.kt` line 42
- summary: If the phone's clock is set back, the line waits that much longer before its next call and drops background calls meanwhile. If it's set forward, own actions are forgotten early. Fix: use `SystemClock.elapsedRealtime()`, as `BlockAlerts` already does for its timer.
- failure_scenario: Clock moves back one hour while Grindr runs → `nextAllowedAt - clock()` is about one hour → no mod calls for an hour.
- new_on_branch: yes
- confidence: low
- evidence: `ServerCallLine.kt:42` `private val clock: () -> Long = System::currentTimeMillis`, `:122-125`; `hooks/antiblock/OwnActions.kt:16`.

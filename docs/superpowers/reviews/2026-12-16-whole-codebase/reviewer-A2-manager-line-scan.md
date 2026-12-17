# Reviewer A2: line-by-line scan of the manager app, the bridge and the build

Status: finder output, NOT yet verified. 31 candidates, most severe first, plus a note on known issue K4 at the end. Paths are repo-relative.

## A2-1
- file: `app/src/main/java/com/grindrplus/manager/PushNotifs.kt`, line 87 (same pattern at 90, 131, 134-135; whole-file write at `bridge/BridgeService.kt:211`; timer at `BridgeService.kt:94-124`)
- summary: A setting Grindr saved (teleport location, new device ID, "reset database" switched back off) silently returns to an older value, and manager changes can be undone by Grindr the same way. Each app keeps its own full copy of the settings and every save replaces the whole file; the manager's background news/version check saves its old copy every few hours. Fix: save per key (a "set one setting" bridge call applied to the file under a lock in the service, or re-read the file right before each save) and keep `last_news_fetch_ms` / `last_push_id` / `last_spoof_fetch_ms` in the manager's private storage.
- failure_scenario: Manager was opened once (its copy is loaded). User teleports in Grindr, module saves `current_location`. Within 6 h the manager's timer runs `fetchNotifs`/`fetchRemoteSpoof` and writes its older copy over the file. Grindr restarts: `current_location` is gone and the real GPS position is used. The same path re-arms `reset_database=true` after Grindr cleared it (module database wiped again on later starts), restores an old `android_device_id` after BanManagement made a new one, and lets a running Grindr undo "Reset settings". The device log shows the manager's timer saved at least 9 times in 7 weeks ("Applied remote spoofed version").
- new_on_branch: no
- confidence: high
- evidence: `PushNotifs.kt:87` `Config.put("last_news_fetch_ms", System.currentTimeMillis())`; `Config.kt:276` `writeRemoteConfig(localConfig)`; `BridgeService.kt:211` `configFile.writeText(config ?: "{}")`; `GrindrPlus.kt:386-389` `if ((Config.get("reset_database", false) as Boolean)) { ... database.clearAllTables(); Config.put("reset_database", false) }`

## A2-2
- file: `app/src/main/java/com/grindrplus/manager/utils/Download.kt`, line 260
- summary: The Grindr bundle and the mod APK are downloaded with server-name checking switched off, an extra private root certificate trusted, and no checksum. Anyone on the network path can swap in their own APK, which the manager then signs and installs as Grindr. Fix: remove the `hostnameVerifier` override and the bundled CA (or limit it to its one host with normal name checks), stop trusting user CAs in release, and verify a SHA-256 for each download.
- failure_scenario: Hostile Wi-Fi or ISP answers the connection to `api.estopia.net` with a valid certificate for any other domain (or one signed by the bundled CA). It is accepted; `validateFile` only checks "is a zip". The fake bundle is patched, signed with the user's key and installed, and the user logs in to it.
- new_on_branch: no
- confidence: high
- evidence: `Download.kt:260` `.hostnameVerifier { _, _ -> true }`; `:216-217` `context.resources.openRawResource(R.raw.cert)` (`res/raw/cert.crt` is self-signed, `CA:TRUE`, subject `C=RS`, valid to 2035); `:244-246` falls back to the custom trust manager; `res/xml/network_security_config.xml:5` `<certificates src="user"/>`; `FileUtils.kt:19` `ZipFile(file).close()` is the only validation

## A2-3
- file: `app/src/main/java/com/grindrplus/manager/MainActivity.kt`, line 561 (scope declared at 94; used at `ui/InstallScreen.kt:142, 183, 329, 512`)
- summary: After rotating the phone, switching dark mode, or closing and reopening the manager, pressing Install shows "Installing..." forever and nothing happens; Clone and Clean Up are dead too. `activityScope` is one scope for the whole process and `onDestroy` cancels it for good, while the background service keeps the process alive. A rotation during an install also aborts it. Fix: don't cancel a process-wide scope; run installs in a ViewModel or app-level scope and keep `isInstalling` there.
- failure_scenario: Open manager, rotate once, Install tab, tap Install. `onStarted()` sets `isInstalling = true`; `activityScope.launch { ... }` never runs on the cancelled scope; `onCompleted` is never called. Buttons stay disabled until the app is force-stopped.
- new_on_branch: no
- confidence: high
- evidence: `MainActivity.kt:94` `internal val activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())`; `:561` `activityScope.cancel()`; `InstallScreen.kt:512` `activityScope.launch {`; manifest has no `configChanges` on `MainActivity`

## A2-4
- file: `app/src/main/AndroidManifest.xml`, lines 39-46
- summary: Under LSPosed on Android 11+ Grindr may no longer be able to find the manager, so the bridge never connects. The branch deleted the odd `GET_CONTENT`/`OPENABLE` intent-filter from the bridge service; on Android 11+ an app can only bind a service in a package it can "see", and stock Grindr has no other way to see `com.grindrplus` (LSPatch adds `QUERY_ALL_PACKAGES` only in manager mode, which this app does not use; a patched copy sees the manager only because the manager installed it). Fix: restore the intent-filter (CallerGate already guards every call) and test a bind under LSPosed on Android 11+.
- failure_scenario: Rooted phone, Android 13, Play Store Grindr + LSPosed. `startForegroundService`/`bindService` to `com.grindrplus/.bridge.BridgeService` resolve to "not found", `bindService` returns false, "bind refused", retry forever. Grindr runs on defaults or the saved copy; no logs, alerts or settings reach it. Same for a patched copy after the manager is uninstalled and reinstalled (the installer link is gone).
- new_on_branch: yes
- confidence: medium (mechanism verified; Grindr's manifest could not be seen to confirm that the old filter matched one of its `<queries>`, but a service with that filter has no other purpose and it has been there since 2024)
- evidence: `git diff master...HEAD -- app/src/main/AndroidManifest.xml` removes `<intent-filter><action android:name="android.intent.action.GET_CONTENT" /><category android:name="android.intent.category.OPENABLE" /></intent-filter>`; plan line 113 "delete ... the service's `GET_CONTENT` intent-filter"; `lspatch.jar` `LSPatch.modifyManifestFile`: `getfield useManager; ifeq ...; ldc "android.permission.QUERY_ALL_PACKAGES"`; `ManagerLink.kt:289-290` `if (!bound) { linkLost(conn, "bind refused")`

## A2-5
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, line 194 (also 199, 211)
- summary: A blank or half-written settings file wipes or freezes every setting. `setConfig` truncates and rewrites `grindrplus.json` in place with no lock, and `getConfig` turns a blank file or any read error into `"{}"`; both apps treat `{}` as real live settings, rebuild defaults and save them (new on this branch: Grindr also overwrites its saved copy with it). A half-written file is worse: neither app is ever "live" again, so every later change, including Reset and Import, is dropped. Fix: write to a temp file and rename (as `writeFileAtomically` does), lock reads and writes, report "unreadable" instead of returning `{}`, and let Reset/Import write even when not live.
- failure_scenario: Storage fills up during an install. `writeText` truncates, then fails: file is 0 bytes. Next Grindr start gets `"{}"`, Config is LIVE and empty, `migrateToMultiCloneFormat` saves a fresh default config: all hooks back to default, device-ID and location spoof gone. Or the manager is killed mid-write of a config over 16 KB: partial JSON, both sides stuck on fallback for good.
- new_on_branch: no (overwriting the module's saved copy with `{}` is new)
- confidence: medium
- evidence: `:194` `configFile.readText().ifBlank { "{}" }`; `:199` `"{}"` in the catch; `:211` `configFile.writeText(config ?: "{}")`; `ManagerLink.kt:330-332` `val json = JSONObject(text); cache.write(json); lastLiveSettings = text`; `Config.kt:247-249` `if (source != SettingsSource.LIVE) { ... return }`

## A2-6
- file: `app/src/main/java/com/grindrplus/bridge/CallerGate.kt`, lines 89-92 (record written only in `manager/utils/KeyStoreUtils.kt:37-56`)
- summary: The new lock can refuse a Grindr that this manager patched, forever and silently. It trusts only keys listed in `known_signing_keys.txt`, and a key is added only when a patched app calls in while `cache/keystore.jks` still exists. If the cache was cleared before that (likely for installs made before this update), or the manager's data is cleared or the manager reinstalled, every installed patched Grindr and clone is refused. Fix: record the key when the keystore is created or used to sign, keep the keystore out of the cache, adopt the certificates of already installed Grindr/clones once on upgrade, and show a clear "re-install needed" message when refusing.
- failure_scenario: User patched Grindr months ago; the manager's cache has been cleared since. They update the manager. On Grindr's first call `certificateSha1()` is null and the file is empty, so trusted = {official cert} and every call throws `SecurityException`. Grindr falls back to defaults or the saved copy; the only way out is re-patching, which needs a new key and therefore uninstalling Grindr.
- new_on_branch: yes
- confidence: medium
- evidence: `CallerGate.kt:89-92` `add(GRINDR_OFFICIAL_CERT_SHA1); addAll(KeyStoreUtils(context).knownCertificateSha1s())`; `KeyStoreUtils.kt:26` `File(context.cacheDir, "keystore.jks")`; `:93` `if (!keyStoreFile.exists()) return null`; the only caller of `knownCertificateSha1s` is `CallerGate.kt:91`

## A2-7
- file: `app/src/main/java/com/grindrplus/manager/utils/KeyStoreUtils.kt`, line 26
- summary: The key that signs patched Grindr is stored in the cache folder, which Android (low storage) or the user ("Clear cache") can empty at any time. The next install silently creates a new key, the update is rejected for a signature mismatch, and the app tells the user to uninstall Grindr, losing its local data. Fix: keep the keystore in `filesDir` (move the existing one on first run) and never regenerate silently while a Grindr signed with another key is installed.
- failure_scenario: Patched Grindr installed; cache cleared; new mod version, Install, `newKeystore()`, `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, dialog "Please uninstall Grindr manually first".
- new_on_branch: no
- confidence: high
- evidence: `:26` `private val keyStoreFile = File(context.cacheDir, "keystore.jks")`; `:59-62` `keyStoreFile.also { if (!it.exists()) { ... newKeystore(it)`; the branch's own comment at `:28-29`

## A2-8
- file: `app/src/main/java/com/grindrplus/manager/utils/SessionInstaller.kt`, lines 198-203 (handler at 117-133)
- summary: While an install is running, any app on the phone can send the "install complete" broadcast. The receiver is exported, does not check the session id, and starts whatever Intent the broadcast carries. Fix: register with `RECEIVER_NOT_EXPORTED` (the installer's reply is sent as this app), check `EXTRA_SESSION_ID`, and start the confirm Intent only if it resolves to the system installer.
- failure_scenario: A malicious app keeps sending `com.grindrplus.INSTALL_COMPLETE` with `STATUS_PENDING_USER_ACTION` and an `EXTRA_INTENT` that opens an install prompt for its own APK. During a Grindr install the manager launches it and the user, expecting a prompt, confirms. It can also fake `STATUS_SUCCESS`, or a failure text containing "INCOMPATIBLE" so the manager asks the user to uninstall Grindr.
- new_on_branch: no
- confidence: medium
- evidence: `:198-203` `ContextCompat.registerReceiver(context, installCompleteReceiver, IntentFilter(ACTION_INSTALL_COMPLETE), ContextCompat.RECEIVER_EXPORTED)`; `:122-133` `intent.getParcelableExtra(Intent.EXTRA_INTENT, ...) ... context.startActivity(confirmationIntent)`; `:95` `@SuppressLint("UnsafeIntentLaunch")`

## A2-9
- file: `app/src/main/java/com/grindrplus/manager/ui/ConsoleLogger.kt`, lines 101-104
- summary: Tapping the share icon in the install console with no network (or with termbin.com:9999 blocked) crashes the manager, and a running install dies with it. `uploadAndShare` throws and nothing catches it. Fix: wrap it in try/catch and show a message; give the socket a timeout.
- failure_scenario: Install fails with a network error, user taps Share, `Socket("termbin.com", 9999)` throws `UnknownHostException`, uncaught inside `scope.launch`, process crash.
- new_on_branch: no
- confidence: high
- evidence: `:101-104` `scope.launch { Toast...; uploadAndShare(logs, context); delay(1000) }`; `MiscUtils.kt:11` `Socket("termbin.com", 9999).use { socket ->`; `LogExplorerScreen.kt:165-179` has the try/catch this call lacks

## A2-10
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, lines 347-364 (same at 444-461)
- summary: Block and task history can be lost or stop recording for good. `logBlockEvent`/`logTaskRun` return before anything is written, so Grindr deletes the event from its on-disk queue while it only sits in the manager's memory; the history file is rewritten in place, so one failed write leaves it blank (history reset) or half-written, after which every later event fails to parse and is dropped. The files also grow forever and are fully rewritten per event, and reads take no lock. Fix: write before returning from the binder call, use temp file + rename, move an unreadable file aside and start fresh, cap the entries.
- failure_scenario: A block event arrives while `ioExecutor` has a backlog of log lines and the manager is killed: the event is gone on both sides. Or storage is full during `writeText`: `block_events.json` is cut off, every later `JSONArray(...)` throws, and the Logs tab shows "No block/unblock events found" until the user presses Clear.
- new_on_branch: partly (the "kept on disk until delivered" promise is new; the manager half is unchanged)
- confidence: medium
- evidence: `:347` `ioExecutor.execute {`; `:355` `val eventsArray = JSONArray(blockEventsFile.readText().ifBlank { "[]" })`; `:364` `blockEventsFile.writeText(eventsArray.toString(4))`; `ManagerOutbox.kt:115-127` removes the entry as soon as `send` returns true

## A2-11
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, lines 38-42 (also 411, 421)
- summary: On Android 10 and older, other apps can read and change the manager's files. Settings, the log, block history and the "forced location" / "new device ID" marker files all sit in the external app folder, which any app with the storage permission can read and write on Android 8-10 (minSdk is 26). That sidesteps the new caller lock. Fix: keep settings, log and history in `filesDir`; treat any drop-in marker file as untrusted.
- failure_scenario: Android 9 phone; an app with storage permission reads `Android/data/com.grindrplus/files/grindrplus.log` and `block_events.json`, or writes `com.grindrapp.android.location` / edits `grindrplus.json` to move the user's Grindr location or switch hooks.
- new_on_branch: no
- confidence: medium
- evidence: `:38` `File(getExternalFilesDir(null), "grindrplus.json")`; `:39` log; `:40` block events; `:421` `File(getExternalFilesDir(null), "$packageName.location")`

## A2-12
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, lines 250-253
- summary: "Clear Logs" keeps the older half of the log, and export ships it. Only `grindrplus.log` is deleted; the rotated `grindrplus.log.bak` (up to 5 MB) stays and is added to "Export Logs > Generate ZIP". Fix: delete the `.bak` in `clearLogs()`.
- failure_scenario: Log rotated last week. User clears logs, then shares a zip on GitHub: it still holds last week's lines.
- new_on_branch: no
- confidence: high
- evidence: `:250-253` `if (logFile.exists()) { logFile.delete(); logFile.createNewFile() }`; `:652-655` rotation to `"${logFile.absolutePath}.bak"`; `FileOperationHandler.kt:193-198` adds `grindrplus.log.bak` to the zip

## A2-13
- file: `app/src/main/java/com/grindrplus/manager/installation/steps/PatchApkStep.kt`, line 71 (order set in `installation/Installation.kt:62-73`)
- summary: A clone without LSPatch fails to install when a Maps key is set. In the clone flow the APKs are signed first and the Maps-key edit rewrites base.apk afterwards; with "Embed LSPatch" off nothing signs it again. Fix: apply the Maps key before `SignClonedGrindrApk`, or re-sign when LSPatch is skipped.
- failure_scenario: LSPosed user with `maps_api_key` set, Clone Grindr, Embed LSPatch off: base.apk is changed after signing and copied as is; the install fails with a certificate/signature error at the end of the whole run.
- new_on_branch: no
- confidence: medium
- evidence: `Installation.kt:69-71` `SignClonedGrindrApk(keyStoreUtils, unzipFolder), PatchApkStep(unzipFolder, outputDir, modFile, keyStoreUtils.keyStore, mapsApiKey, embedLSpatch)`; `PatchApkStep.kt:71` `apkModule.writeApk(baseApk)`; `:80-85` `if (!embedLSPatch) { ... apkFile.copyTo(outputFile, overwrite = true)`

## A2-14
- file: `app/src/main/java/com/grindrplus/bridge/BridgeService.kt`, line 97
- summary: Background news and "auto-update spoofed version" checks never run unless the manager screen was opened in the current process. The service timer does nothing until `Config` is loaded, and only the manager's screens load it. Fix: let the service load what it needs itself (after fixing A2-1), or read those few keys straight from the file.
- failure_scenario: Phone reboots; the user only opens Grindr. Every 15 minutes the timer sees `Config.isConfigLoaded == false` and returns, so the spoofed version never updates. The log shows 9 updates in about 51 days instead of about 4 a day.
- new_on_branch: no
- confidence: high
- evidence: `:97` `if (!Config.isConfigLoaded) return@scheduleWithFixedDelay`; `Config.initialize` is only called at `MainActivity.kt:243` and `SettingsViewModel.kt:86`

## A2-15
- file: `app/src/main/java/com/grindrplus/manager/utils/StorageUtils.kt`, line 52
- summary: "Clean Up" never deletes Grindr bundles, and a bad download cannot be removed. It looks for `grindr-*.xapk` but bundles are saved as `grindr-<version>.zip`; the selected version's files are always kept; a bundle that fails to extract is kept (only files of 100 bytes or less are removed); custom-install copies in `filesDir` are never deleted. Fix: match `.zip`, delete a bundle that fails extraction, offer "download again", delete the custom copies in a `finally`.
- failure_scenario: A bundle downloads damaged but still opens as a zip. Every Install prints "Existing Grindr bundle file found, skipping download" and fails; Clean Up reports success and removes nothing; only clearing the app's storage helps.
- new_on_branch: no
- confidence: high
- evidence: `StorageUtils.kt:52` `file.name.startsWith("grindr-") && file.name.endsWith(".xapk")`; `Installation.kt:37` `File(folder, "grindr-$version.zip")`; `Installation.kt:129` `if (bundleFile.exists() && bundleFile.length() <= 100) bundleFile.delete()`; `InstallScreen.kt:542` `File(context.filesDir, filename)`

## A2-16
- file: `app/src/main/java/com/grindrplus/manager/installation/steps/CheckStorageSpaceStep.kt`, line 20
- summary: The storage check is far too small. It asks for 200 MB free, but the install needs the bundle, an extracted copy, a patched copy and the installer's copy at once (about four times the bundle). With 200-600 MB free it starts and fails halfway with "no space", the same condition that blanks the settings file (A2-5). The same number is also used as a hard RAM gate. Fix: size the check from the bundle and check again before patch and install.
- failure_scenario: 300 MB free: download works, unzip or patch runs out of space, "install failed"; a settings save in that window leaves `grindrplus.json` empty.
- new_on_branch: no
- confidence: medium
- evidence: `:20` `val required = 200 * 1024 * 1024`; `:25` `if (availableStorage < required)`; `:42` `if (availableRam < required)`

## A2-17
- file: `app/src/main/java/com/grindrplus/manager/utils/MiscUtils.kt`, lines 11-14
- summary: "Generate URL" sends the whole log unencrypted to a public paste site. The log is written to a plain TCP socket at termbin.com and the link is public, with no warning; the socket has no timeout either. Fix: upload over HTTPS to a service you control (or drop URL export) and ask first.
- failure_scenario: User on public Wi-Fi taps Export Logs > Generate URL: several MB of Grindr activity cross the network in clear text.
- new_on_branch: no
- confidence: high
- evidence: `:11-13` `Socket("termbin.com", 9999).use { socket -> socket.getOutputStream().write(text.toByteArray())`; `LogExplorerScreen.kt:171-174` `val logContent = log.readText() ... uploadAndShare(logContent, context)`

## A2-18
- file: `app/src/main/java/com/grindrplus/manager/utils/FileOperationHandler.kt`, line 149
- summary: Log zip export fails when the main Grindr package is not installed. Building the zip looks up `com.grindrapp.android`; when it is missing (clone-only users, or right after "uninstall Grindr first") the lookup throws and the export returns nothing. Fix: catch the lookup and write "not installed".
- failure_scenario: Only a clone is installed; Export Logs > Generate ZIP shows "Failed to create logs package".
- new_on_branch: no
- confidence: high
- evidence: `:149` `val grindrPackageInfo = context.packageManager.getPackageInfo(GRINDR_PACKAGE_NAME, 0)` inside the try that ends in `return@withContext null`

## A2-19
- file: `app/src/main/java/com/grindrplus/manager/ui/LogExplorerScreen.kt`, line 129
- summary: The debug log screen never refreshes and leaks a thread each time it is opened. The file watcher compares a `Path` with a `String`, which is never equal, so new lines never appear; the watch loop blocks forever and is never closed. Fix: compare `event.context().toString()` with the file name; close the watcher and leave the loop when the screen goes away.
- failure_scenario: Open Debug logs and use Grindr: the list stays frozen. Open and close the screen many times in one long-lived manager process: IO threads pile up (64 of them would stall every background job).
- new_on_branch: no
- confidence: high
- evidence: `:129` `if (event.context() == log.name) {`; `:125-126` `while (true) { val key = watchService.take()`

## A2-20
- file: `app/src/main/java/com/grindrplus/manager/settings/SettingsViewModel.kt`, lines 185-190 (also `ui/SettingsScreen.kt:198-206`, `292-296`; `MainActivity.kt:241-243`)
- summary: The settings screens report success when nothing was saved or fetched: "Spoofed version refreshed" after a failed fetch, "Settings exported successfully" for an empty export (shown before a file is picked), "Setting updated" when the save was dropped because settings are not live, and the app carries on with defaults when its own service connection failed. Fix: check the result (fetch outcome, `Config.source == LIVE`, `connected`) and show an error.
- failure_scenario: Offline, tap "Fetch latest spoofed version": toast says refreshed, values unchanged. Settings file unreadable: every toggle says "Setting updated" and is lost.
- new_on_branch: no
- confidence: high
- evidence: `SettingsViewModel.kt:187-189` `fetchRemoteSpoof(context, force = true); loadSettings(); Toast.makeText(context, "Spoofed version refreshed", ...)`; `SettingsScreen.kt:203` `result?.toString(4) ?: ""`; `MainActivity.kt:241` `connectAsync { connected ->` (value never read)

## A2-21
- file: `app/src/main/java/com/grindrplus/manager/utils/ManifestPatcher.kt`, lines 210-230
- summary: The clone option "Debuggable" (and two other flags) is written in a way Android ignores. When the original manifest lacks the attribute, `debuggable`, `usesCleartextTraffic` and `requestLegacyExternalStorage` are added with resource id `-1`; Android reads manifest attributes by resource id. Fix: pass `android.R.attr.debuggable`, `android.R.attr.usesCleartextTraffic`, `android.R.attr.requestLegacyExternalStorage`.
- failure_scenario: Clone with Debuggable on: the debugger and `run-as` refuse the app.
- new_on_branch: no
- confidence: medium
- evidence: `:217-223` `if (addDebuggable) super.attr(ANDROID_NAMESPACE, DEBUGGABLE, -1, TYPE_INT_BOOLEAN, 1)`; compare `:55` where `android.R.attr.name` is passed correctly

## A2-22
- file: `app/src/main/java/com/grindrplus/manager/ui/InstallScreen.kt`, lines 98-101
- summary: Clearing the "Custom Manifest URL" setting breaks the Install tab. A blank value becomes the text "null" and is used as the URL. Fix: `.ifBlank { DATA_URL }`.
- failure_scenario: User empties the field to go back to the default: the Install tab shows a URL error on every visit.
- new_on_branch: no
- confidence: high
- evidence: `:98` `val manifestUrl = (Config.get("custom_manifest", DATA_URL) as String).ifBlank { null }`; `:101` `viewModel.loadVersionData(manifestUrl.toString())`

## A2-23
- file: `app/src/main/java/com/grindrplus/manager/PushNotifs.kt`, line 172
- summary: The news notification does nothing when "Camouflage app" is on. Camouflage disables the `MainActivity` component and enables the alias, but the notification still targets `MainActivity` by name. Related: "Reset settings" clears `discreet_icon` but leaves the disguised icon in place. Fix: build the Intent with `packageManager.getLaunchIntentForPackage(packageName)`, and restore the default icon on reset.
- failure_scenario: Camouflage on, news arrives, tap: nothing opens.
- new_on_branch: no
- confidence: medium
- evidence: `PushNotifs.kt:172` `Intent(context, MainActivity::class.java)`; `AppIconManager.kt:41-44` lists `MainActivity` among the components it disables; `SettingsScreen.kt:144` `Config.writeRemoteConfig(JSONObject())` with no icon change

## A2-24
- file: `app/src/main/java/com/grindrplus/manager/PushNotifs.kt`, line 78 (and `ui/InstallScreenViewModel.kt:98`)
- summary: "Latest" is picked by text order, not number order. Once news ids reach 1000 the "newest" message stays "999" (no more news notifications), and a version like `v5.0.10` sorts below `v5.0.9`, so an older version is auto-selected. Fix: sort ids as numbers and compare versions part by part.
- failure_scenario: Manifest lists v5.0.9 and v5.0.10: the Install tab auto-selects v5.0.9.
- new_on_branch: no
- confidence: high (not visible today: ids are about 165, versions are 5.0.x)
- evidence: `PushNotifs.kt:72, 78` `obj.get("message_id").asString ... .sortedBy { it.id }`; `InstallScreenViewModel.kt:98` `result.sortedByDescending { it.modVer }`

## A2-25
- file: `app/src/main/java/com/grindrplus/manager/ui/InstallScreen.kt`, line 117 (leads to `installation/Installation.kt:40` and `utils/KeyStoreUtils.kt:58-69`)
- summary: Opening the Install tab can freeze or crash the app while the signing key is made. `Installation(...)` is built on the main thread inside a `LaunchedEffect`, and its constructor creates the keystore (2048-bit RSA key plus certificate) if missing. If that fails, or external storage is unavailable, the exception escapes and crashes the app each time the tab opens. Fix: build it on a background thread inside try/catch.
- failure_scenario: First visit on a slow phone: UI hangs for seconds. Key creation throws: crash on every visit.
- new_on_branch: no
- confidence: medium
- evidence: `InstallScreen.kt:117` `installation = Installation(`; `Installation.kt:32-33` `?: throw IOException("External files directory not available")`; `:40` `keyStoreUtils.keyStore`; `KeyStoreUtils.kt:62-65` `newKeystore(it) ... throw e`

## A2-26
- file: `app/src/main/java/com/grindrplus/manager/installation/steps/PatchApkStep.kt`, line 48
- summary: The Maps-key edit never closes the APK it replaces. `ApkModule.loadApkFile(baseApk)` keeps base.apk open, `writeApk(baseApk)` deletes and recreates the same path, and the module is never closed, so the deleted 100+ MB file keeps using storage while the long-lived manager process holds it. Fix: write to a new file, close the module (`use {}`), then rename.
- failure_scenario: Install with a Maps key on a nearly full phone: space is not released and later steps or settings saves hit "no space".
- new_on_branch: no
- confidence: medium
- evidence: `:48` `val apkModule = ApkModule.loadApkFile(baseApk)`; `:71` `apkModule.writeApk(baseApk)`; ARSCLib 1.3.5 `ZipFileOutput.initFile` calls `File.delete()` then `File.createNewFile()`

## A2-27
- file: `app/src/main/java/com/grindrplus/manager/MainActivity.kt`, line 240 (and `bridge/BridgeClient.kt:36-37`)
- summary: Every recreated manager screen leaves a BridgeClient behind. Each `MainActivity` creates a new client bound with the Activity itself; its executor thread and coroutine scope are never shut down, and the old binding is left for Android to tear down while it holds the dead Activity. Fix: one client per process using `applicationContext`, or unbind and shut down in `onDestroy`.
- failure_scenario: Rotate the manager 50 times: 50 idle threads and leaked bindings; when Grindr is not running the service is destroyed and recreated on every rotation.
- new_on_branch: yes (client rewritten on this branch; creating one per Activity is older)
- confidence: medium
- evidence: `MainActivity.kt:240` `GrindrPlus.bridgeClient = BridgeClient(this@MainActivity)`; `BridgeClient.kt:36-37` `CoroutineScope(Dispatchers.IO + SupervisorJob())` and `Executors.newSingleThreadExecutor()`; `unbind()` has no caller

## A2-28
- file: `app/src/main/java/com/grindrplus/manager/ui/components/CloneDialog.kt`, lines 169-187
- summary: The clone name check lets invalid package names through. Only blank, duplicate and digits are rejected; spaces, hyphens or a trailing dot pass, the whole download and patch run, and the install fails at the very end. Fix: validate each part against a package-name pattern.
- failure_scenario: Suffix "my clone": minutes of work, then an install error about the package name.
- new_on_branch: no
- confidence: high
- evidence: `:183-187` `if (packageSuffix.any { it.isDigit() }) { ... }` is the only character check before `onStartCloning(fullPackageName, ...)`

## A2-29
- file: `app/src/main/java/com/grindrplus/manager/tasks/TaskRunViewModel.kt`, line 88
- summary: Task "health" no longer reads 100% for a healthy task. The score counts any gap longer than the interval plus 10 s as late, but this branch now randomises task intervals up to 1.3 times on purpose. Fix: allow up to 1.3 times the interval (plus run time) before counting a gap as late.
- failure_scenario: Always Online every 15 minutes, every run on time: about half the gaps exceed 15:10 and the card shows about 95%.
- new_on_branch: yes
- confidence: medium
- evidence: `:88` `val ratio = if (diffMs <= expectedIntervalMs + 10_000) 1.0 else (expectedIntervalMs.toDouble() / diffMs.toDouble())`; `HumanDelay.kt:26` `val upper = baseMs * 13 / 10`; `TaskScheduler.kt:33` `HumanDelay.pause(intervalMs)`

## A2-30
- file: `app/src/main/java/com/grindrplus/manager/blocks/BlockLogViewModel.kt`, line 144 (and `tasks/TaskRunViewModel.kt:148`)
- summary: Exporting with filters that match nothing exports everything. The export falls back to the full list whenever the filtered list is empty. Fix: export the filtered list when a filter is active.
- failure_scenario: Filter to "last 24h" with no events, tap export: the file holds the whole history.
- new_on_branch: no
- confidence: high
- evidence: `:144` `val eventsToExport = _filteredEvents.value.ifEmpty { _events.value }`

## A2-31
- file: `app/src/main/java/com/grindrplus/manager/ui/CalculatorScreen.kt`, lines 235-236
- summary: The disguise calculator shows wrong results for big numbers. Whole results go through `toInt()`, so anything above 2,147,483,647 shows as 2147483647, which gives the decoy away. Fix: format with `toLong()` or BigDecimal.
- failure_scenario: 99999 x 99999 = shows 2147483647.
- new_on_branch: no
- confidence: high
- evidence: `:235-236` `display = if (result % 1 == 0.0) result.toInt().toString() else result.toString()`

## Note on known issue K4 (`res/raw/send_chat.mp3` "probably compressed" crash)

The reviewer could not find any install step that turns a stored entry into a compressed one. Checked in the bytecode of the libraries the steps call:

- **ExtractBundleStep** (`FileUtils.unzip`) copies the APK files out of the bundle unchanged.
- **Maps-key edit** (ARSCLib 1.3.5, runs only when a key is set): `UncompressedFiles.addPath` records every stored path at load, `apply` re-marks them before `writeApk`, and unchanged entries are copied raw (`ArchiveOutputSource.makeFromEntry`).
- **LSPatch** (`app/libs/lspatch.jar`): the input APK is embedded whole and uncompressed as `assets/lspatch/origin.apk` (`ZFile.addNestedZip(..., false)`); every other entry is a link that reuses the original entry's compression info (`CentralDirectoryHeader.link`). At run time `LSPApplication.createLoadedApkWithContext` (in `assets/lspatch/loader.dex`) copies that file to `<Grindr data>/cache/lspatch/origin/<crc>.apk` and points `sourceDir`/`publicSourceDir` at it. Grindr therefore reads its resources from a byte-for-byte copy of the bundle's base.apk.
- The clone-only steps (manifest swap, apksig) do not run for `com.grindrapp.android`.

That leaves two explanations, and the log alone cannot tell them apart (12 crashes in about 7 weeks and about 675 launches, in bursts):

1. The downloaded bundle's base.apk already has `res/raw/*.mp3` compressed. Quick check: `unzip -v base.apk | grep send_chat` on the file in `splitApks/`. If so, re-store those entries before LSPatch (ARSCLib's `UncompressedFiles` can mark `res/raw/` and media extensions as stored before `writeApk`), or fail the install when a stored entry of the input is compressed in the output.
2. Nothing is compressed. Android throws that exact "probably compressed" error whenever `openRawResourceFd` cannot re-open the APK by its path, and under LSPatch that path is a file in Grindr's **cache** folder. If it is deleted while Grindr runs (Android trimming caches when storage is low, the user's "Clear cache", or StatusDialog's Restart, which empties `cacheDir` at `StatusDialog.kt:134-141`), already loaded resources keep working but `SoundPool.load()` fails exactly as in the log until the next start extracts the file again. If this is the cause: don't wipe `cache/lspatch` there, and have the module check at start and on resume that `applicationInfo.sourceDir` still exists and restart cleanly if not.

# Whole-code-base review: handoff

**Date:** 2026-12-16. **Repo:** `F:\Dev\GrindrPlus`, branch `connection-layer` at commit `870f44f` (base `master` = `origin/master` = `ee6ead2`). **Stopped on purpose** after the finder phase, at the owner's request, so another session/model can continue. Nothing in the app's code was changed by this review.

## What was asked
`/code-review max --fix The entire code base`, later amended by the owner:
- **No limit** on the number of issues identified, fixed or reported (the usual cap of 15 does not apply).
- Stop once all reviewers finish; leave the findings in a form another model can pick up **without redoing the reviews**.

## What is done
1. **Scope gathered.** About 25,000 lines of Kotlin (module ≈ 12,000, manager ≈ 10,350, bridge ≈ 1,150, tests ≈ 780). No `CLAUDE.md` exists in the repo, so the conventions angle has nothing to check.
2. **Device log mined** (main session): real crashes and error counts from the build before this branch. See `main-session-log-findings.md` (K1–K5).
3. **All six finder passes ran to completion** (whole code base, recall mode, uncapped): 169 raw candidates in total, which merge into 77 unique issues (index below). Each file below holds one reviewer's full, unedited candidates with evidence:

| File | Angle | Candidates |
|---|---|---|
| `main-session-log-findings.md` | Main session, from the device log | 5 (K1–K5) |
| `reviewer-A1-module-line-scan.md` | Line-by-line, code that runs inside Grindr | 35 |
| `reviewer-A2-manager-line-scan.md` | Line-by-line, manager app, bridge, build, tests | 31, plus a note on K4 |
| `reviewer-B-removed-behaviour.md` | What the branch deleted vs `master` | 18 |
| `reviewer-C-cross-file.md` | Callers vs callees, both ends of the process boundary | 25 |
| `reviewer-D-language-pitfalls.md` | Kotlin / coroutine / Android / Xposed / Room / OkHttp traps | 30 |
| `reviewer-E-wrappers-proxies.md` | Wrappers, proxies, caches, adapters | 25 |

## What is NOT done
- **Phase 2, verification.** No candidate from the reviewers has had its verifier vote (CONFIRMED / PLAUSIBLE / REFUTED). Only K1 and K2 are confirmed against log stack traces, and K3 against code plus log counts.
- **Phase 3, the gap sweep** (one fresh finder looking only for defects not already listed).
- **Reporting.** `ReportFindings` was never called. The owner's standing preference (user-level CLAUDE.md) is to also show findings as an interactive findings board with `mcp__visualize__show_widget` (cards, severity chips, all expanded).
- **Fixing (`--fix`).** No fix has been applied. Fix designs for K1–K3 are written in `main-session-log-findings.md`.
- **Build and tests** after fixes.

## How to continue (suggested)
1. Read this file, then `main-session-log-findings.md`, then the unique-issue index below. Open a reviewer file only for the items you are working on.
2. Verify each unique issue once (one vote each; keep CONFIRMED and PLAUSIBLE). Many issues were found independently by 3–5 reviewers, which is strong evidence already.
3. Run one gap sweep with the verified list.
4. Report (no cap), then fix. Rules that apply to fixes in this repo:
   - **Tests at the end:** no test runs while fixing; run everything once at the end, rerun only failures.
   - **Build/test commands** (Git Bash; the owner's PATH has an entry with a stray `"` that breaks Gradle's test workers, so strip quotes for the run):
     `cd /f/Dev/GrindrPlus && PATH="${PATH//\"/}" ./gradlew --no-daemon assembleDebug testDebugUnitTest`
     Baseline before any fix: BUILD SUCCESSFUL, 54 tests, 0 failures. `local.properties` already points at the Android SDK.
   - **Commits:** only when the owner asks; no AI attribution lines in commit messages; never push without the owner's explicit approval.
   - **Plain language** in anything shown to the owner.
   - Obfuscated Grindr names target Grindr **26.0.1** and can't be checked (no 26.0.1 APK on this machine; a 26.28.0 APK is unpacked in the session scratch folder and is only a rough proxy).
5. Intended behaviour of the branch: `docs/superpowers/specs/2026-12-16-connection-layer-design.md` and `docs/superpowers/plans/2026-12-16-connection-layer.md`. Decisions made while building it: `.superpowers/sdd/2026-12-16-connection-layer/progress.md` (git-ignored, may not survive cleanup).
6. One product boundary set by the previous session: album features must not be changed to keep showing albums after the sharer ended the share or it expired; the backup may only stand in during connection trouble, only for untimed shares, and must be deleted when the share ends. Several candidates (A1-12, A1-17, A1-23, E9, C21) are about that backup not deleting enough.

## Unique-issue index (merged across reviewers; NOT verified)
`new` = added or made worse by this branch. IDs point into the reviewer files. A2's items are cross-referenced in the last table ("Reviewer A2"), which also adds U62–U77.

### Crashes, data damage, security
| # | Issue | Where | new | Found by |
|---|---|---|---|---|
| U1 | Network interceptor lets a reflection `Error` escape → crash on Grindr's network thread (36 in log); returns an already-read response; proxies stack | `hooks/AssignmentsInterceptor.kt` | no | K1 |
| U2 | Mod opens Grindr's database with a second copy of SQLite → corruption / I/O crashes (~20 in log); block alerts now call it often | `core/DatabaseHelper.kt` | worse | K2 |
| U3 | Own profile ID fetched once; a 401 stops all mod server calls until restart | `GrindrPlus.kt`, `core/connections/ServerCallLine.kt` | yes/part | K3 |
| U4 | "Sound file can't be opened" crash when Grindr plays a sound (12 in log). A2 found NO install step that compresses it; likelier cause: under LSPatch Grindr reads its APK from its own cache folder, and that file gets deleted while Grindr runs (cache trim, "Clear cache", or the status dialog's Restart, which empties `cacheDir`) | `hooks/StatusDialog.kt:134-141`, LSPatch loader; see the note at the end of the A2 file | no | K4, A2 note |
| U10 | "Reset database" runs on the main thread → Room throws → no hooks on every launch, flag never cleared; reset also leaves backup/media files; flag re-fires when settings aren't live | `GrindrPlus.kt:388` | no | B5, D1, A1-2, E3, C21, C12 |
| U24 | One hook that throws in `init()` stops all later hooks; a spoofed version name with a space does it | `utils/HookManager.kt:85`, `hooks/DisableUpdates.kt:64` | no | C4, D3, A1-4, E4 |
| U40 | Manager downloads accept a certificate for any host, no checksum | `manager/utils/Download.kt:260` | no | D8, E6 |
| U41 | Install-result receiver exported; starts any Intent it is sent; wait has no timeout | `manager/utils/SessionInstaller.kt` | no | D11 |
| U43 | Teleport saves unchecked coordinates; bad saved location crashes Grindr | `commands/Location.kt:291`, `hooks/LocationSpoofer.kt` | no | D14, A1-6 |
| U44 | `catch (e: Exception)` misses Xposed `Error`s in `executeAsync`, task runner, several proxies | `GrindrPlus.kt:415`, `core/TaskScheduler.kt`, `hooks/FlushSession.kt`, others | no | D15, A1-14, E19 |
| U22 | Manager's settings file written in place; blank/unreadable read returned as `{}` and saved back as defaults; reset refused when not live | `bridge/BridgeService.kt:194-211` | no | B17, C15, D6, A1-13, E16 |
| U57 | `withSuspendResult` installs its hook after the call started: fast failures are missed, stale hook can rewrite an unrelated result | `utils/SuspendResultUtils.kt` | no | A1-24, E10 |
| U42 | Expiring media: duplicate in-memory downloads, half-written files treated as saved | `hooks/ExpiringMedia.kt`, `utils/MediaUtils.kt` | no | D12, A1-16, A1-34, E12 |

### Things this branch broke or made worse
| # | Issue | Where | Found by |
|---|---|---|---|
| U6 | Removing the service's `GET_CONTENT` intent-filter may make the manager invisible to stock Grindr on Android 11+ (bind refused forever) | `AndroidManifest.xml:39` | B1, C1 |
| U7 | Mod's own interceptor turns network errors into fake 503/500; the new line backs off 30 s–10 min on them | `core/http/Interceptor.kt:130-137`, `ServerCallLine.kt:201` | B2, C5, D4, A1-3, E1 |
| U9 | Caller lock + keystore in the cache folder: an older patched Grindr can be refused for good, silently | `bridge/CallerGate.kt:89`, `manager/utils/KeyStoreUtils.kt:26` | B4, C2, D9, E5 |
| U11 | Deleting a chat yourself can raise a false "Blocked by" (60 s memory vs 120 s check; snapshot not updated) | `hooks/antiblock/BlockAlerts.kt:204` | B6, C9, A1-7 |
| U12 | Settings changed while not live are dropped when live settings load | `core/Config.kt:124,247` | B7, C12, A1-11 |
| U13 | `/clear` ignores results; can leave the person blocked | `commands/Profile.kt:53-57` | B8, C11, D18, A1-15 |
| U14 | Quick block cancels Grindr's own block, then waits in the line with no feedback | `hooks/QuickBlock.kt:44` | B9 |
| U15 | Album backup downloads run on the single line and feed CDN status into it | `hooks/albums/AlbumBackup.kt:145` | B10, C7, D13, A1-9, E13 |
| U16 | "Manager not reachable" dialog no longer shown when a saved copy exists | `GrindrPlus.kt:172` | B11 |
| U18 | Saved chat-partner list not tied to an account | `hooks/antiblock/BlockAlerts.kt:192`, `ConversationSnapshot.kt` | B13, A1-10 |
| U19 | `reloadFromManager` holds the settings lock during a manager call | `core/Config.kt:113-117` | B14, A1-31 |
| U20 | Saved outbox unbounded, loaded on the main thread, rewritten per message | `core/connections/ManagerOutbox.kt` | B15, C19, D29, A1-22 |
| U21 | One oversized message blocks the outbox and flaps the link | `core/connections/ManagerLink.kt:447` | B16, D19, A1-21, E14 |
| U23 | Manual "run task now" uses droppable background priority | `tasks/AlwaysOnline.kt:82` | B18 |
| U25 | 1.5 s wait then defaults: real device ID/location can be used; start-up choices never revisited | `GrindrPlus.kt:166-172` | C6, A1-5, E18 |
| U26 | Tasks/hooks not re-evaluated after live settings arrive | `utils/Task.kt:43`, `core/Config.kt:124-133` | C8 |
| U27 | With own ID unknown, the mod's own block isn't recognised and the chat stays | `hooks/AntiBlock.kt:79` | C10 |
| U28 | Queued block events/task results get the arrival time, not the event time | `core/connections/ManagerOutbox.kt:12-24`, `bridge/BridgeService.kt:360,457` | C13, E11 |
| U38 | A live block alert is lost for good when its one lookup is dropped | `hooks/antiblock/BlockAlerts.kt:130` | D5, E7 |
| U52 | Line pacing and own-action memory use the wall clock | `ServerCallLine.kt:42`, `hooks/antiblock/OwnActions.kt:16` | D30, A1-30 |
| U53 | Album failure classifier guesses field names on Grindr's failure object | `hooks/albums/AlbumBackup.kt:164` | A1-12 |
| U55 | Oversized album file re-downloaded on every open | `hooks/albums/AlbumMediaStore.kt:40` | A1-18 |
| U56 | Purging a backup doesn't stop in-flight downloads; removed items and rows stay | `hooks/albums/AlbumBackup.kt:73-80,118` | A1-23, E9 |

### Long-standing bugs
| # | Issue | Where | Found by |
|---|---|---|---|
| U8 | Manager and Grindr overwrite each other's settings (whole-file saves from stale copies) | `core/Config.kt:276`, `bridge/BridgeService.kt:211`, `manager/PushNotifs.kt` | B3, C3, D2, A1-1, E2 |
| U17 | Favourites/blocks import can never start; entries dropped regardless of result | `GrindrPlus.kt:317`, `core/Utils.kt:255` | B12, A1-29, E17 |
| U29 | Block/task log files: confirmed before stored, rewritten whole, not atomic, unbounded | `bridge/BridgeService.kt:347-364,444-461` | C14, A1-20, E15 |
| U30 | Empty `forced_coordinates` beats the teleport location | `hooks/LocationSpoofer.kt:81,94,483`, `tasks/AlwaysOnline.kt:59` | C16, A1-8, E8 |
| U31 | Failed log write in the manager logs through the same path and doubles | `bridge/BridgeService.kt:226,239` | C17, D10, E23 |
| U32 | Boosting-profiles list grows without limit | `hooks/ProfileDetails.kt:50` | C18, D22, A1-19, E24 |
| U33 | Database helper returns 32-bit numbers and the text "NULL" | `core/DatabaseHelper.kt:37-41` | C20, D24, A1-26, E22 |
| U34 | Debug log screen never refreshes and leaks a thread per visit | `manager/ui/LogExplorerScreen.kt:129` | C22, D17 |
| U35 | Manager and module use different defaults for the same settings | `hooks/OnlineIndicator.kt:17`, `ui/Utils.kt:38`, `SettingsViewModel.kt` | C23, A1-35 |
| U36 | One `SimpleDateFormat` shared by all logging threads | `core/Logger.kt:27` (also `AlbumMapper.kt:13`, `DateConverter.kt:11`) | C24, D28 |
| U37 | Empty block list means "block every call"; matching by method name only | `utils/RetrofitUtils.kt:91` | C25, A1-25, E20 |
| U39 | Manager's shared scope is cancelled in `onDestroy`; Install/Clone dead after rotation | `manager/MainActivity.kt:94,561` | D7 |
| U45 | "Share logs" on the install console crashes when the upload fails | `manager/ui/ConsoleLogger.kt:103` | D16 |
| U46 | Log export fails unless stock-name Grindr is installed | `manager/utils/FileOperationHandler.kt:149` | D20 |
| U47 | Blank "Custom Manifest URL" becomes the text "null" | `manager/ui/InstallScreen.kt:98` | D21 |
| U48 | `/shell` can hang forever (no timeout, stderr unread) | `commands/Utils.kt:32-42` | D23, A1-27 |
| U49 | Messages starting with the command prefix vanish when no command matches | `hooks/ChatTerminal.kt:29` | D25 |
| U50 | Invalid date format accepted by the manager breaks profile details | `ui/Utils.kt:37` | D26, A1-33 |
| U51 | Camouflage disables `MainActivity`; news notification tap does nothing | `manager/utils/AppIconManager.kt:49`, `manager/PushNotifs.kt:172` | D27 |
| U54 | "Shared with me" lists rebuilt from every saved album; unshared ones stay | `hooks/UnlimitedAlbums.kt:491` | A1-17 |
| U58 | `/block silent` takes the option word as the profile ID | `commands/Profile.kt:35` | A1-28 |
| U59 | Status dialog "Restart" also deletes WebView data and matching prefs files | `hooks/StatusDialog.kt:202-217` | A1-32 |
| U60 | `hookService` proxy passes null args → NPE on no-argument methods | `utils/RetrofitUtils.kt:118`, `hooks/BanManagement.kt:52` | E21 |
| U61 | "Clean up" looks for `.xapk`; bundles are saved as `.zip` | `manager/utils/StorageUtils.kt:52` | E25 |
| U5 | Start-up progress lines logged as errors (nit) | `GrindrPlus.kt` | K5 |

## Evidence available on this machine
- Device log (old build): `C:\Users\nbetc\.claude\uploads\7dbb5e19-ec04-4bbe-89ae-aff097eff6a2\31d1ec07-grindrplus.log`. Private data; never quote IDs or names.
- Grindr 26.28.0 split APK: `D:\Nearby Sharing\Grindr_26.28.0.aspk` (not the version the mod targets).

### Reviewer A2 (manager app): cross-references and additional unique issues
A2 items that match issues above: A2-1 → U8, A2-2 → U40, A2-3 → U39, A2-4 → U6, A2-5 → U22, A2-6 and A2-7 → U9, A2-8 → U41, A2-9 → U45, A2-10 → U29, A2-15 → U61, A2-18 → U46, A2-19 → U34, A2-22 → U47, A2-23 → U51.

| # | Issue | Where | new | Found by |
|---|---|---|---|---|
| U62 | Manager keeps settings, log, block history and marker files in the external app folder: readable and writable by other apps on Android 8–10, which sidesteps the caller lock | `bridge/BridgeService.kt:38-42,411,421` | no | A2-11 |
| U63 | "Clear Logs" leaves `grindrplus.log.bak`, and export still ships it | `bridge/BridgeService.kt:250-253` | no | A2-12 |
| U64 | Clone without LSPatch plus a Maps key: base.apk is edited after signing and never re-signed → install fails | `manager/installation/Installation.kt:62-73`, `steps/PatchApkStep.kt:71` | no | A2-13 |
| U65 | Background news / spoofed-version checks never run unless the manager screen was opened in this process | `bridge/BridgeService.kt:97` | no | A2-14 |
| U66 | Storage check asks for 200 MB; an install needs about four times the bundle; same number used as a RAM gate | `manager/installation/steps/CheckStorageSpaceStep.kt:20` | no | A2-16 |
| U67 | "Generate URL" sends the whole log unencrypted to a public paste site, no warning, no timeout | `manager/utils/MiscUtils.kt:11-14` | no | A2-17 |
| U68 | Settings screens show success when nothing was saved or fetched | `manager/settings/SettingsViewModel.kt:185-190`, `manager/ui/SettingsScreen.kt:198-206,292-296`, `MainActivity.kt:241` | no | A2-20 |
| U69 | Clone flags (`debuggable` and two others) written with resource id `-1`, which Android ignores | `manager/utils/ManifestPatcher.kt:210-230` | no | A2-21 |
| U70 | "Latest" news id and mod version picked by text order, not number order | `manager/PushNotifs.kt:78`, `manager/ui/InstallScreenViewModel.kt:98` | no | A2-24 |
| U71 | Opening the Install tab builds the signing key on the main thread; a failure there crashes the app each visit | `manager/ui/InstallScreen.kt:117`, `installation/Installation.kt:40` | no | A2-25 |
| U72 | Maps-key edit never closes the APK it replaces; the deleted 100+ MB file keeps using storage | `manager/installation/steps/PatchApkStep.kt:48,71` | no | A2-26 |
| U73 | Every recreated manager screen leaves a `BridgeClient` (thread, scope, binding) behind | `manager/MainActivity.kt:240`, `bridge/BridgeClient.kt:36-37` | yes | A2-27 |
| U74 | Clone name check lets invalid package names through; fails only at the final install | `manager/ui/components/CloneDialog.kt:169-187` | no | A2-28 |
| U75 | Task "health" score counts the new randomised intervals as late | `manager/tasks/TaskRunViewModel.kt:88` | yes | A2-29 |
| U76 | Export with filters that match nothing exports everything | `manager/blocks/BlockLogViewModel.kt:144`, `manager/tasks/TaskRunViewModel.kt:148` | no | A2-30 |
| U77 | Disguise calculator shows 2147483647 for large results | `manager/ui/CalculatorScreen.kt:235-236` | no | A2-31 |

A2-15 adds detail to U61: the selected version's files are always kept, a damaged bundle that still opens as a zip can never be removed, and custom-install copies in `filesDir` are never deleted.

## Fix pass (2026-12-17, `/code-review high --fix`)
Four fixers ran in parallel on disjoint files in the working tree (not committed). U62 skipped by the lead (needs a coordinated move of every reader and writer plus a migration).
- Group 4 (manager app): U24(validator), U34, U35, U39, U40 (checksums skipped: manifest has none), U41, U45, U46, U47, U50(validator), U61, U64, U66, U67, U68, U69, U70(versions), U71, U72, U73, U74, U75, U76, U77 fixed. 14 tests in `ManagerPureLogicTest.kt`.
- Group 3 (hooks, block alerts): U4 (unverified on device), U11, U14, U18, U24, U27, U30(LocationSpoofer), U32, U37, U38, U42, U43(dialog), U44(part), U50, U52(OwnActions), U57, U59, U60 fixed; U35 no change in module.
- Group 1 (settings, manager link, bridge): U3(retry), U5, U6, U8 (per-key patches: new AIDL `applyConfigPatch`), U9, U10, U12, U16, U17(trigger), U19, U20, U21, U22, U25, U26(reload), U28 (new AIDL `logBlockEventAt`/`logTaskRunAt`), U29, U31, U36(Logger), U44(executeAsync), U51, U63, U65, U70(news), U24(remote check) fixed. Added `SpoofFetchOutcome` for the manager.
- Group 2 (server line, http, commands, tasks, albums, DB): U1, U2 (opens Grindr's DB through its own requery SQLite), U3(401 timed pause + resume on Grindr 2xx), U7, U13, U14(isAccepting), U15, U17(import), U23, U26(task re-check), U30(AlwaysOnline), U33, U36(persistence), U43(command), U44(part), U48, U49, U52(line), U53, U54, U55, U56, U58 fixed.
- Lead (integration): `BridgeService` binder methods qualified (`this@BridgeService.blockEvents/taskRuns`; the stub's `getBlockEvents()` shadowed them); manager fetch message now uses `SpoofFetchOutcome`.
- Result: `assembleDebug` + `testDebugUnitTest` BUILD SUCCESSFUL, 146 tests, 0 failures. Built with Android Studio's JBR and `-Dorg.gradle.jvmargs=-Xmx4g` for the run only (the default 1.5 GB on the Semeru OpenJ9 JDK crashed the Gradle process during dexing). Not tried on a device. Not committed.
- Unverified on a device: U4 (sound-file crash cause), U6 (package visibility), U2 (requery reflection), U40 (estopia certificate host name), U57 (resume-hook timing).
- Known risk (group 2): if the mod's own calls get a 401 for a reason other than an expired login, each successful Grindr request resumes the line and the next mod call gets 401 again (spacing limits it; each 401 is logged).

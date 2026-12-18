# Grindr 26.28.0 Redesigned Features Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Chat terminal, Expiring media, Disable boosting, Disable shuffle, Notification alerts, the Disable-updates "old version" dialog, Video calls, Online indicator and the Assignments interceptor work on Grindr 26.28.0 (version code 201109) too. Grindr 26.0.1 (149389) behaves exactly as today.

**Architecture:** Same name-table design as the last round. Each hook keeps today's body for 26.0.1 and gets a second path that runs only when the 26.0.1 name is missing. New names are found by recipes only (no hand-set 26.28.0 names). Shared work first (Task 0): a test-rule change so an either group may name a key that doesn't exist on 26.0.1, one new scanner condition (`calledBy`), a helper that returns Grindr's own `kotlin.Unit`, all catalog keys and `K` constants registered up front, and `deferred.json` split so five builders edit separate recipe files. The Assignments interceptor gets a new hook point on 26.28.0 (okhttp's "run the chain" method, an Xposed hook instead of a Proxy) so a network error can't become a crash; that path lives in a new file (`hooks/okhttp/ChainHook.kt`), and in `AssignmentsInterceptor.kt` only `init()` changes.

**Tech Stack:** as the last round (Kotlin 2.0.0, AGP 8.10.1, JDK 17 from Android Studio's JBR, dexlib2/smali, org.json in tools, JUnit 4). No new libraries.

**Spec:** `docs/superpowers/specs/2026-12-18-grindr-26-28-redesigned-features-design.md` (on top of `docs/superpowers/specs/2026-12-17-grindr-26-28-support-design.md`). Research every task reads for its own area: `.superpowers/sdd/2026-12-17-grindr-version-migration/2628b/{chat,browse,notify,calls,assign}.md`. Previous plan (formats and conventions): `docs/superpowers/plans/2026-12-17-grindr-26-28-support.md`.

## Global Constraints

- Repo `F:/Dev/GrindrPlus`, branch `connection-layer`, local only. Grindr package `com.grindrapp.android`.
- Bundles (read-only, never copied into the repo): 26.0.1 = `F:/Dev/GrindrPlus/com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_6fdec45ac310df6a13d0957e00497841_apkmirror.com.apkm`; 26.28.0 = `D:/Nearby Sharing/Grindr_26.28.0.aspk`.
- Scanner command (Git Bash): `JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" JAVA_OPTS=-Xmx4g F:/Dev/GrindrPlus/tools/scanner/build/install/scanner/bin/scanner show|find|scan ...`. Scratch output only under `C:/Users/nbetc/AppData/Local/Temp/d2628b/<task id>/`. Scripts in scratch run with `python -I`. **At most 3 full-bundle scans at once across all agents** (each takes ~4 GB): every scan command in this plan takes one of three slots first with the `scan1` lock in "Package check" (a `mkdir` under `C:/Users/nbetc/AppData/Local/Temp/d2628b/scanlock/` succeeds for one agent only) and frees it right after. The lead empties `scanlock/` between waves.
- **Unsure means unresolved.** A recipe resolves only on exactly one match. This round sets no 26.28.0 name by hand (none expected); if a builder finds it needs one, it needs two independent pieces of evidence in the pin's `reason`, an independent reviewer (Opus 5.5 xhigh, fresh) must confirm it before the 201109 table ships, and its `"by"` says so honestly (`"lead, confirmed by an independent reviewer"`). Nick is not asked to judge names. A redesigned part (its class is gone) stays off: no hunting for look-alikes.
- **No similarity fallback in anything that ships.** The committed `tools/scanner/data/201109/table.json`, the shipped `tables/201109.json` and `SecondSampleTest` are built WITHOUT `--previous`. Package checks also run the 26.28.0 scan WITH `--previous` and list in the hand-off what the fallback would add (`fallbackAdds201109`, expected empty); nothing from it is ever accepted.
- **26.0.1 must not change.** Code: `if (GrindrNames.has(<26.0.1 key>)) <today's body, word for word> else <new path>`. Recipes: every key still resolves on 26.0.1, without pins, to exactly its value in `tools/scanner/data/149389/pins.json`. A new key that doesn't exist on 26.0.1 is optional **or a later (not first) member of an either group** (Task 0b rule) and stays unresolved there. A new key that also resolves on 26.0.1 gets a 26.0.1 baseline pin (`"by": "baseline"`). The rebuilt 149389 table keeps every old entry's value and status.
- **Prefer skipping over rebuilding** for small or cosmetic hook parts: guard with `GrindrNames.has(...)` and make the key optional.
- **No Grindr code or text** in any repo file beyond class/member names and the kinds of text recipes already use (API paths, printed `label=` text, readable class names, okhttp's own messages, enum constant names). Comments describe behaviour in plain words.
- Canonical JSON everywhere (keys sorted, 2-space indent, `\n`, trailing newline). Recipe files: `json.dumps({"recipes": [...sorted by key...], "schema": 1}, indent=2, sort_keys=True, ensure_ascii=False) + "\n"`.
- **Tests (owner's standing rule):** tests run once, at the end (Task F), not per task. Tasks write their tests while building but run none, not even targeted ones; Task F runs everything once and then reruns only failures.
- **Gradle:** only the lead runs Gradle (no task allows a command). Command: `JAVA_HOME="C:\\Program Files\\Android\\Android Studio\\jbr" PATH="${PATH//\"/}" ./gradlew --no-daemon "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" <tasks>`. Compile check = `assembleDebug :app:compileDebugUnitTestKotlin :tools:common:compileTestKotlin :tools:scanner:compileTestKotlin :tools:bundler:compileTestKotlin`.
- **Git:** subagents never run git commands that write (read-only `git diff --stat` / `git status` / `git show` are fine). Builders never commit. The lead commits each wave by path, messages without AI attribution lines (grep before committing). Nothing is pushed without Nick's explicit approval.
- **Files:** a task edits only the files it lists. A change needed in another task's file goes into the task's hand-off (`edits` or `catalog`) as an exact edit.
- **Other work in the same tree:** other builders may be editing `tools/bundler/**`, `.github/**`, `docs/server-setup.md` and `app/src/main/java/com/grindrplus/core/connections/**`. Nobody in this plan touches those. "Sort grid by distance" owns `hooks/DistanceSortedGrid.kt` and `hooks/grid/**` (not touched here) and the grid lines in `hooks/AssignmentsInterceptor.kt` (`gridAnswer`, `sendGrid`, `readAhead`, `readGridAnswer`, the `DistanceSortedGrid.handlesTextGrid` check in `interceptResponse`; W5 leaves every line of that file except `init()` as committed). Its latest follow-up is committed (`95a86df`, "Grid distance sort: read ahead instead of shorter pages", which also added `hooks/grid/GridAddress.kt` and three optional okhttp keys). Wave 0 starts only after the gate below.
- **Research vs plan:** where a research file differs from this plan (optional flags, either groups, recipe file), follow the plan.
- **Waits:** none are planned. Any new wait uses the per-install `HumanDelay` API (`com.grindrplus.core.connections.HumanDelay.pause(place, baseMs)` / `jitter(...)`; see `.superpowers/sdd/humandelay-report.md`) with a short stable place name; never `delay()`/`Thread.sleep` with a fixed or plain random value.
- Plain wording in anything Nick reads (reports, log lines, hand-off `notes`, pin reasons, catalog hints).
- No phone runs in this plan; the phone checks at the end are for Nick.

## Shared formats

**Hand-off file** (one per work package): `.superpowers/sdd/2026-12-17-grindr-version-migration/2628b/handoff-W<n>.json`, canonical JSON, the same shape as last round (`docs/superpowers/plans/2026-12-17-grindr-26-28-support.md`, "Shared formats"): `catalog` (`add`/`change`/`either`/`remove`, normally empty because Task 0b registers everything; use it only for a correction, with the reason in `notes`), `edits`, `evidence`, `expected149389`, `expected201109`, `fallbackAdds201109`, `k`, `notes`, `package`, `pins149389`, `pins201109`, `recipes` (empty: no late keys this round), `redesigned`. `expected201109` lists every key in the package's recipe files plus its new keys.

**Package check** (every package runs it on both bundles; `<n>` = package number):
```bash
SC=F:/Dev/GrindrPlus/tools/scanner/build/install/scanner/bin/scanner
export JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" JAVA_OPTS=-Xmx4g
B1="F:/Dev/GrindrPlus/com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_6fdec45ac310df6a13d0957e00497841_apkmirror.com.apkm"
B2="D:/Nearby Sharing/Grindr_26.28.0.aspk"
T=C:/Users/nbetc/AppData/Local/Temp/d2628b/W<n>
CAT=F:/Dev/GrindrPlus/tools/scanner/catalog/keys.json
# Scratch recipe folder: the lead's Wave 0 copy with only this package's own file(s) swapped in (redo before every run)
RCP=$T/recipes; rm -rf "$RCP"; cp -r C:/Users/nbetc/AppData/Local/Temp/d2628b/recipes-wave0 "$RCP"; cp F:/Dev/GrindrPlus/tools/scanner/recipes/<own files> "$RCP/"
# Scan lock: 3 slots shared by every agent (tooling wait only; the HumanDelay rule is for app code)
L=C:/Users/nbetc/AppData/Local/Temp/d2628b/scanlock; mkdir -p "$L"
scan1() { local s; while :; do for s in 1 2 3; do mkdir "$L/$s" 2>/dev/null && break 2; done; sleep 20; done; "$SC" scan "$@"; local r=$?; rmdir "$L/$s"; return $r; }
KEYS=...   # comma list: every catalog key in the package's recipe files plus its new keys
scan1 --bundle "$B1" --catalog "$CAT" --recipes "$RCP" --keys "$KEYS" --out "$T/v1"                                              # no pins
scan1 --bundle "$B2" --catalog "$CAT" --recipes "$RCP" --pins F:/Dev/GrindrPlus/tools/scanner/data/201109/pins.json --keys "$KEYS" --out "$T/v2"
scan1 --bundle "$B2" --catalog "$CAT" --recipes "$RCP" --pins F:/Dev/GrindrPlus/tools/scanner/data/201109/pins.json --previous F:/Dev/GrindrPlus/tools/scanner/data/149389 --keys "$KEYS" --out "$T/v2prev"
python -I "$T/compare.py" "$T/v1/table.json" "$T/want149389.json" && python -I "$T/compare.py" "$T/v2/table.json" "$T/want201109.json"
```
`compare.py` is the scratch script from last round's plan (prints every key whose value differs from the wanted map). Pass: (1) 26.0.1: every non-pin-only key of the package = its `pins.json` value, new keys = `expected149389` (`""` for keys not in 26.0.1); (2) 26.28.0 (no `--previous`): every key = `expected201109`; no key that resolved before changes value; (3) `v2prev` differs from `v2` only in `via` notes on keys that stay empty (anything else goes into `fallbackAdds201109` and `notes`); (4) a full scan (no `--keys`, same scratch folder) of each bundle still loads; (5) `git diff --stat -- <the package's own paths>` shows only the package's files, and the builder's self-reported list of changed files is a subset of the package's list. Builders never scan the shared `tools/scanner/recipes` folder (another builder's half-written file there would break or change their scans) and never edit a recipe file they don't own. Task 0b registered every key, so no recipe can trip "recipe for a name not in the catalog". Task I scans the full shared folder.

## Review Focus

1. **26.0.1 is unchanged.** Every hook runs today's body when the 26.0.1 key is present (word for word, only moved into `initOld()` or behind a guard); every old 149389 entry keeps its value and status; new keys that resolve on 26.0.1 carry baseline pins equal to the scan. Tests: `BaselineRecipesTest.everyKeyMatchesTheBaseline`, `CatalogConsistencyTest.everyBaselineEntryResolved`, `.pinsMatchTable`, new `CatalogConsistencyTest.eitherFirstMemberIsPinnedOn2601` (Task 0b); Task I Step 5's old-values script.
2. **An either group with a newer-only member never weakens a gate.** A later member with no 26.0.1 pin must stay unresolved on 26.0.1; the first member must be pinned there; on 26.28.0 the table lists the newer member only when it resolved. Tests: new `CatalogConsistencyTest.newerEitherMemberIsNotIn2601` (Task 0b), `BaselineRecipesTest.everyKeyMatchesTheBaseline` (later members stay unresolved without pins), existing `TableWriterTest.eitherListsSecondWhenFirstMissing`, `.eitherListsAllWhenNoneFound`, `CatalogConsistencyTest.everyTableCoversEveryCatalogKey`.
3. **The Assignments interceptor's 26.28.0 path can't turn a network error into a crash and never half-reads a response.** Grindr's own exception passes through untouched; any failure before the body is marked read keeps Grindr's response; after it, only an `IOException` leaves, a null result is a failure, and a failed JSON rewrite still rebuilds with the original text; path and host come from plain string cuts that never throw; nothing is installed unless every start-up shape check passes; in `AssignmentsInterceptor.kt` only `init()` changed, so the 26.0.1 path and its grid-sort lines are unchanged. Tests (W5): `ChainResultTest.grindrErrorPassesThroughUntouched`, `.failureAfterBodyReadIsIOException`, `.anyFailureBeforeMarkReadKeepsResponse`, `.nullAfterMarkReadIsFail`, `.rewriteErrorAfterReadRebuildsOriginalText`, `.uninterestingPathIsNotRead`; `OkhttpShapeTest.readyOnOkhttpLikeShapes`, `.twoBodyFieldsIsNotReady`, `.missingStaticCreateIsNotReady`, `.finalBuilderBodyFieldIsNotReady`; `ResponseLineTest.parsesCodeAndAddress`, `.commaInMessage`, `.braceInQueryGivesPathAndHost`, `.garbageGivesNull`.
4. **Early answers are Grindr's own types and only for the intended case.** `kotlin.Unit` comes from Grindr's class loader (Chat terminal, Expiring media skip); Video calls answers `true` only for the call button's job; Notification alerts answers `false` only for the notifications kind; Online indicator leaves null or unbelievable times and your own profile to Grindr; Expiring media skips the server refresh only for an item that was used up before the mod changed it and has a saved copy. Tests: `GrindrUnitTest.findsUnitByShape`, `.noKotlinGivesNull` (Task 0b); `CallerCheckTest.firstGrindrFrameIsTheCaller`, `.modAndFrameworkFramesAreSkipped`, `.checkClassItselfIsSkipped`, `.noGrindrFrameGivesNull` (W4); `PermissionKindTest.onlyNotificationsIsAnswered`, `.nullOrOtherTypeIsNotAnswered` (W3); `OnlineWindowTest.tenMinutesIsGrindrsOwnRule`, `.shorterSettingEndsSooner`, `.longerSettingLastsLonger`, `.smallNumberIsNotATime` (W4).
5. **New recipes are unique, anchored on stable text or shapes, and the committed 26.28.0 table matches a scan without the fallback.** Tests: `ConditionsTest.calledByClassForm`, `.calledByMethodForm`, `.calledByShapeFilterDropsOtherCallee`, `.calledByMissingCallerFails`, `.calledByBadShapeIsAnError` (Task 0b); `SecondSampleTest.committed201109TableMatchesScan`; Task F's names reviewer checks each new value against its evidence.

---

## Execution waves

| Wave | Work | Agents | Needs |
|---|---|---|---|
| 0 | Task 0a (split `deferred.json`), Task 0b-scanner (`calledBy`) and Task 0b-catalog (test rule, `GrindrUnit`, catalog, `K`) in parallel | lead first: the gate, base commit, `keys.json` copy; then 1 command-only helper + 2 builders; then the lead: compile check, `:tools:scanner:installDist`, smoke scan, commit, `recipes-wave0` copy | the gate |
| 1 | W1–W5 | 5 builders at once (the cap) | Task 0 committed, the new CLI installed, `recipes-wave0` copied |
| 2 | Task I integration | 1 helper; then the lead: compile check, commit | all five hand-offs |
| 3 | Task F final checks and review | lead (Gradle), 1 command-only helper (scans), 2 reviewers, fix helpers | Task I |

### Models and reasoning

| Agent | Kind | Model | Reasoning |
|---|---|---|---|
| Task 0a, Task F scans | helper, commands only | Sonnet 5.5 | medium |
| Task 0b-scanner, Task 0b-catalog, W1–W5, fix helpers | builder (implementation) | Opus 5.5 | medium |
| Task I (and any other helper that isn't a builder, reviewer or command-only) | helper (merging needs judgment) | Opus 5.5 | high |
| Names reviewer, code reviewer, the reviewer of any hand-set pin | reviewer | Opus 5.5 | xhigh |

Set model and reasoning explicitly on every launch. At most 5 builders at once. A helper that reports it is stuck is relaunched one level up, never down. Each subagent gets: Global Constraints, Shared formats, its own task text, the spec path and the research file(s) its task names. Never send a message to a running workflow agent (it forks a duplicate); wait for it to finish.

---

## Wave 0

**Gate (lead, before launching anything):** no "Sort grid by distance" builder (or any other builder on these paths) is running, and `git status --porcelain -- tools/scanner/catalog/keys.json app/src/main/java/com/grindrplus/core/grindr/K.kt tools/scanner/recipes tools/scanner/data app/src/main/resources/grindrplus/tables app/src/main/java/com/grindrplus/hooks/AssignmentsInterceptor.kt app/src/main/java/com/grindrplus/hooks/DistanceSortedGrid.kt app/src/main/java/com/grindrplus/hooks/grid` prints nothing. If either fails, wait; don't start. Then record `git rev-parse HEAD` as **the commit before Wave 0** (Task 0a's "before" state and Task F's review base; `95a86df` or later) and copy `tools/scanner/catalog/keys.json` to `C:/Users/nbetc/AppData/Local/Temp/d2628b/T0a/keys.json` before launching 0a and 0b (0b-catalog edits the real one at the same time). At that commit `tables/149389.json` is at revision 4 (it includes the grid work's three optional okhttp keys `lib.okhttp.request.newBuilder`, `lib.okhttp.requestBuilder.url`, `lib.okhttp.requestBuilder.build`, pinned on 26.0.1) and `tables/201109.json` at revision 2 (those three unresolved).

### Task 0a: Split `deferred.json` (helper, commands only)

**Files:**
- Create: `tools/scanner/recipes/{boost,notify,calls}.json`
- Delete: `tools/scanner/recipes/deferred.json`
- Scratch: `C:/Users/nbetc/AppData/Local/Temp/d2628b/T0a/`

**Interfaces — Produces:** the three files; together they hold exactly the 45 recipes of `deferred.json`, each once, unchanged. No code change (the scanner reads every `*.json` in the folder).

- [ ] **Step 1: Frozen catalog.** The lead has already put the catalog of the commit before Wave 0 at `$T/keys.json`; check it exists and don't copy it again (Task 0b-catalog may have changed the real one already). Every scan in this task uses `$T/keys.json` and the `scan1` lock.
- [ ] **Step 2: Scan before:** `scan --bundle "$B1" --catalog $T/keys.json --recipes tools/scanner/recipes --out $T/before1` and `scan --bundle "$B2" --catalog $T/keys.json --recipes tools/scanner/recipes --pins tools/scanner/data/201109/pins.json --out $T/before2`.
- [ ] **Step 3: Split** with a scratch script: keys starting with `notifications.` or `update.` → `notify.json` (4); `chat.individualChatNavViewModel` → `calls.json` (2); everything else (`boost.`, `home.`, `ctor.homeScreenBottomNavigationUiModel`, `browse.`, `anchor.g1.homeRestart*`) → `boost.json` (39). Any other key: stop and report. Canonical recipe-file format.
- [ ] **Step 4: Check counts** (4 + 2 + 39 = 45, no key twice) and **scan after** into `$T/after1`, `$T/after2` with the same commands: `table.json`, `fingerprints.json` and `report.md` byte-identical to `before1` / `before2`.
- [ ] **Step 5: Report** counts and the byte-identity result. Tests: none (Step 4 is the proof).

### Task 0b-scanner: the `calledBy` condition (builder)

Research to read: spec section S2; `calls.md` 1.3 (the `calledBy` code and tests). Where a research file differs from this plan, follow the plan.

**Files (disjoint from Task 0a and 0b-catalog):** modify `tools/scanner/src/main/kotlin/com/grindrplus/tools/scanner/recipe/Conditions.kt` (and `RecipeEngine.kt` / `dex/*` only if `calledBy` needs a lookup that isn't there); test `tools/scanner/src/test/kotlin/com/grindrplus/tools/scanner/ConditionsTest.kt`.

**Interfaces — Produces:** condition `data class CalledBy(val method: String, val paramCount: Int?, val returns: TypeRef?)`, JSON `{"calledBy": {"method": "<method key>", "paramCount": n, "returns": T}}` or `{"calledBy": "<method key>"}`; allowed in class and method recipes; adds `method` (and `returns`' key, if any) to the recipe's refs; matches when the method found for that key invokes this method directly (class form: any method of the class), after the optional shape filters. A reference line at the top of `Conditions.kt` in the style of the others (`calls.md` 1.3 has the text and a code sketch).

- [ ] **Step 1: Write tests** (not run): `ConditionsTest.calledByClassForm` (a class with one method that the caller invokes matches; a class the caller doesn't call doesn't), `.calledByMethodForm`, `.calledByShapeFilterDropsOtherCallee` (caller calls two methods of one class; `paramCount: 3` / `returns` keeps only one), `.calledByMissingCallerFails` (the caller key isn't found → no match; the recipe waits as "Recipe needs X"), `.calledByBadShapeIsAnError` (unknown field, wrong type, use in a field recipe → error naming file and key).
- [ ] **Step 2: Implement** `calledBy`. Don't touch the catalog, `K`, pins, tables, recipe files or any hook.
- [ ] **Step 3: Report** the signature, every file changed, and any place where `calls.md`'s sketch didn't fit the scanner's real types.

### Task 0b-catalog: test rule, `GrindrUnit`, catalog and `K` (builder)

Research to read: spec sections S1, S3 and "Per feature"; `notify.md` 1c ("Catalog-gate problem"); `chat.md` 1.3 ("Shared helper") and the key lists of `chat.md` 1.3 / 2.3, `browse.md` 1.3 / 2.3, `calls.md` 1.3 / 2.3. Where a research file differs from this plan (optional flags, either groups, recipe file), follow the plan: e.g. `notify.md` 1c says to make all Notification-alerts keys optional with no either group, and several research files put recipes in `deferred.json`; the table below and the W-package recipe files win.

**Files (disjoint from Task 0a and 0b-scanner):**
- Modify (scanner test): `tools/scanner/src/test/kotlin/com/grindrplus/tools/scanner/BaselineRecipesTest.kt`.
- Modify (app test): `app/src/test/java/com/grindrplus/core/grindr/CatalogConsistencyTest.kt`.
- Create (app): `app/src/main/java/com/grindrplus/utils/GrindrUnit.kt`; test `app/src/test/java/com/grindrplus/utils/GrindrUnitTest.kt`.
- Modify (data/code): `tools/scanner/catalog/keys.json` (keys, either groups, optional flips, hints, owners), `app/src/main/java/com/grindrplus/core/grindr/K.kt` (add only; existing constants, including the grid work's, stay as committed).

**Interfaces — Produces:**
- `fun grindrUnit(classLoader: ClassLoader): Any?` — loads `kotlin.Unit` through `classLoader` (no init), returns its single static field whose type is that class, else `null`; never throws.
- Test rule ("not in 26.0.1"): a key with no 149389 pin that is optional **or** a later member (index ≥ 1) of any either group. Used by `CatalogConsistencyTest.notIn2601` and `BaselineRecipesTest`'s `notIn26`. Task I's 149389 table script uses the same rule.
- Catalog and `K` (name = key split on `.`, camelCase → UPPER_SNAKE, joined with `_`): every key, group and flag in the table below. Hints: plain words from the research file named in the last column; new keys that don't exist on 26.0.1 start with "newer builds only: ".

| package | add (kind; optional?) | either groups (26.0.1 key first) | change |
|---|---|---|---|
| W1 Chat terminal | `chat.outgoingMessageSender` (class), `.send` (method), `.send.message` (arg), `chat.outgoingMessage.content`, `.senderId`, `.recipientId`, `chat.outgoingMessageContent.body`, `chat.outgoingMessageBody.text` (fields); none optional | 8: with `chat.messageHandler`, `.sendMessage`, `.sendMessage.metaData`, `chat.messageMetaData.chatMessage`, `chat.messageContent.sender`, `.recipient`, `chat.chatMessage.content`, `chat.messageContent.body` (pairing as in spec section 1) | — (`chat.md` 1.3) |
| W1 Expiring media | 11 required + 11 optional keys of spec section 2 | 11, pairing exactly as `chat.md` 2.3's table | — (`chat.md` 2.3) |
| W2 Disable boosting | `boost.rightNowMicrosFabUiModel.isBoostFabClickEnabled` (field), `boost.onDemandRowsState` (class), `.boost`, `.rightNow`, `.roam` (fields); all optional | — | 19 keys → optional (spec section 3 list); hints unchanged (`browse.md` 1.3) |
| W2 Disable shuffle | — | — | all 13 `browse.shuffleUiState*` / `browse.viewState*` keys → optional (`browse.md` 2.3) |
| W3 Notification alerts | `notifications.rePromptCheck` (class), `.shouldAsk` (method), not optional; `notifications.permissionPrefs` (class), optional | 2: `[notifications.reminderManager, notifications.rePromptCheck]`, `[notifications.reminderManager.showWarning, notifications.rePromptCheck.shouldAsk]`, owners `["Notification Alerts"]` | none (both old keys stay required) (`notify.md` 1c, hints as written there) |
| W3 Old version dialog | — | — | hints of `update.appUpgradeManager`, `.showDeprecatedVersionDialog` as `notify.md` 2c; both stay optional |
| W4 Video calls | `chat.videoCallLauncher` (class), `.start` (method), optional; `chat.videoCallChatCheck` (class), `.hasChatted` (method), not optional | 2: `[chat.individualChatNavViewModel, chat.videoCallChatCheck]`, `[chat.individualChatNavViewModel.isTalkBefore, chat.videoCallChatCheck.hasChatted]`, owners `["Video calls"]` | — (`calls.md` 1.3) |
| W4 Online indicator | `presence.onlineUntilCheck` (class), `.isOnline` (method), `.isOnline.onlineUntil` (arg), not optional; `.isOnline.profileId` (arg), optional | 3: with `presence.onlineIndicatorUtils`, `.shouldShowOnlineIndicator`, `.shouldShowOnlineIndicator.lastSeen`, owners `["Online indicator"]` | `presence.profileUtilsV2`, `.onlineText`, `.onlineText.onlineUntilThreshold` → optional (`calls.md` 2.3) |
| W5 Assignments interceptor | `lib.okhttp.realCall` (class), `lib.okhttp.realCall.runChain` (method), not optional | 2: `[lib.okhttp.interceptor, lib.okhttp.realCall]`, `[lib.okhttp.chain, lib.okhttp.realCall.runChain]`, owners `["Assignments interceptor"]` | `lib.okhttp.mediaType`, `lib.okhttp.mediaTypeCompanion` → optional; `network.webSocketClientImpl` owners → `["Keep Alive WebSocket"]` |

Owners of each new key: the feature named in its row (`Notification Alerts` with that exact capitalisation). `K` constants exactly as listed in the research files (`chat.md` 1.3 / 2.3, `browse.md` 1.3, `notify.md` 1c, `calls.md` 1.3 / 2.3) plus `LIB_OKHTTP_REAL_CALL`, `LIB_OKHTTP_REAL_CALL_RUN_CHAIN`.

- [ ] **Step 1: Write tests** (not run):
  - `CatalogConsistencyTest.newerEitherMemberIsNotIn2601` (every later either member with no 149389 pin is `unresolved`, `""`, `manual` in `149389.json`), `.eitherFirstMemberIsPinnedOn2601` (every group's first member has a 149389 pin and is resolved there); `notIn2601` uses the new rule. `BaselineRecipesTest`: `notIn26` uses the new rule (read the catalog's `either` list).
  - `GrindrUnitTest.findsUnitByShape` (the test JVM's own class loader → returns `kotlin.Unit`), `.noKotlinGivesNull` (a class loader that can't see `kotlin.Unit` → `null`, no exception).
- [ ] **Step 2: Implement** `GrindrUnit.kt`, the test-rule change, the catalog registrations and the `K` constants above. Don't touch `Conditions.kt`, pins, tables, recipe files or any hook.
- [ ] **Step 3: Self-check** with a scratch script: every new catalog key has a `K` constant and vice versa; every either group obeys the catalog rules (2+ keys, none optional, owners own every member, at most one group per key per owner); canonical JSON; every catalog entry that existed at the commit before Wave 0 is unchanged except the listed optional flips, hints and owner change.
- [ ] **Step 4: Report** the signature, every file changed, and the full list of keys added/changed with `K` names.

**Lead after Wave 0:** compile check; `:tools:scanner:installDist`; smoke scan of both bundles (with `scan1`) with the repo catalog and the split recipes → every key that existed before keeps its value and status from Task 0a's `after1` / `after2` (new keys are unresolved, "No recipe"; `features` may differ only by the optional flips, the owner change and the either groups); commit by path (`tools/scanner/recipes`, `tools/scanner/src`, `tools/scanner/catalog/keys.json`, `app/src/main/java/com/grindrplus/utils/GrindrUnit.kt`, `app/src/main/java/com/grindrplus/core/grindr/K.kt`, the test files); then copy `tools/scanner/recipes` as committed to `C:/Users/nbetc/AppData/Local/Temp/d2628b/recipes-wave0/` (the base of every package check) and empty `scanlock/`.

---

## Wave 1: five work packages

Every package: builder, Opus 5.5 medium. Edits only its own files (table below). Writes recipes straight into its own recipe file (every key is registered). Runs the package check. Writes its hand-off. Expected values below come from the research scans; a different value is a stop-and-report, not a fix.

| pkg | recipe files | app files (under `app/src/main/java/com/grindrplus/`) | new files / tests |
|---|---|---|---|
| W1 | `chat.json` | `hooks/ChatTerminal.kt`, `hooks/ExpiringMedia.kt`, `manager/settings/SettingsViewModel.kt` (one new switch only) | — |
| W2 | `boost.json` | `hooks/DisableBoosting.kt`, `hooks/DisableShuffle.kt` | — |
| W3 | `notify.json` | `hooks/NotificationAlerts.kt`, `hooks/DisableUpdates.kt` | `hooks/notify/PermissionKind.kt`; test `app/src/test/java/com/grindrplus/hooks/notify/PermissionKindTest.kt` |
| W4 | `calls.json`, `unlimited.json` (add the four `presence.onlineUntilCheck*` recipes only) | `hooks/EmptyCalls.kt`, `hooks/OnlineIndicator.kt` | `hooks/calls/CallerCheck.kt`, `hooks/presence/OnlineWindow.kt`; tests `app/src/test/java/com/grindrplus/hooks/calls/CallerCheckTest.kt`, `.../hooks/presence/OnlineWindowTest.kt` |
| W5 | `network.json` (add only) | `hooks/AssignmentsInterceptor.kt` (`init()` only) | `hooks/okhttp/{ChainHook, OkhttpShape, ResponseLine, ChainResult}.kt`; tests `app/src/test/java/com/grindrplus/hooks/okhttp/{OkhttpShapeTest, ResponseLineTest, ChainResultTest}.kt` |

Nobody edits in Wave 1: `keys.json`, `K.kt`, pins, tables, `utils/**`, `GrindrPlus.kt`, `utils/MediaUtils.kt`, `hooks/DistanceSortedGrid.kt`, `hooks/grid/**`, `core/connections/**`, `tools/bundler/**`, `.github/**`, `manager/**` (except W1's one switch). **Constructor hooks** (W1, W2; `hookConstructor` hooks every constructor of the class): change inputs or fields only when the constructor's input count and the type at each changed position are as expected (today each of `cjc`, `zfy`, `ExpiringPhotoStatusResponse`, `syl` has exactly one constructor); otherwise leave everything alone.

### W1: Chat terminal and Expiring media

Research: `chat.md` (all).

**Interfaces — Consumes:** Task 0b `grindrUnit`, `K.CHAT_OUTGOING_*`, `K.CHAT_MESSAGE_BODY_*`, `K.CHAT_EXPIRING_*`, `K.CTOR_EXPIRING_*`, `K.CTOR_VIDEO_PLAYBACK_*`, `K.CHAT_VIDEO_PLAYBACK_METADATA`, `K.CHAT_MESSAGE_WITH_BODY_BODY`. **Produces:** `ExpiringMedia.savedOrSave(mediaId: Long, url: String?, type: MediaType): String?` (private; the saved copy's `file://` address, else starts one download per media and returns `null`; `handleGetUrl` stays as is).

Keys and values (26.0.1 / 26.28.0):

| key | 149389 | 201109 |
|---|---|---|
| `chat.outgoingMessageSender` / `.send` / `.send.message` | "" | `ys7` / `i` / `0` |
| `chat.outgoingMessage.content` / `.senderId` / `.recipientId` | "" | `f` / `c` / `d` |
| `chat.outgoingMessageContent.body`, `chat.outgoingMessageBody.text` | "" | `a`, `f` |
| `chat.messageWithBody.body` | "" | `b` |
| `chat.messageBody.messageId` / `.mediaId` / `.url` / `.viewsRemaining` | "" | `a` / `d` / `e` / `n` |
| `chat.expiringImageBubbleMapper` / `.map` / `.map.message` | "" | `bjc` / `a` / `0` |
| `chat.expiringVideoBubbleMapper` / `.map` / `.map.message` | "" | `pfy` / `a` / `0` |
| `chat.expiringImageMetadata`, `ctor.expiringImageMetadata.viewingDuration` / `.signedUrl` | "" | `cjc`, `0` / `1` |
| `chat.videoPlaybackMetadata`, `ctor.videoPlaybackMetadata.mediaId` / `.signedUrl` | "" | `zfy`, `1` / `3` |
| `chat.expiringMessageRefresher` / `.refresh` / `.refresh.messageId` | `uo.c` / `a` / `1` (baseline pins) | `g9m` / `r` / `1` |
| `ctor.expiringPhotoStatusResponse.available` / `.total` | `0` / `1` (baseline pins) | `0` / `1` |
| every existing Chat terminal / Expiring media key | unchanged | unchanged (resolved ones stay; the rest stay unresolved) |

- [ ] **Step 1: Recipes** in `chat.json`: the 13 Chat-terminal recipes of `chat.md` 1.3 (5 `anchor.ct.*` helper anchors) and the 29 Expiring-media recipes of `chat.md` 2.3 (22 keys + 7 `anchor.em.*` helper anchors), exactly as written there.
- [ ] **Step 2: `ChatTerminal.kt`:** move today's `init()` body word for word into `private fun initOld()`; `init()` = `if (GrindrNames.has(K.CHAT_MESSAGE_HANDLER_SEND_MESSAGE)) { initOld(); return }`, else the new path of `chat.md` 1.3: `grindrUnit(...)` or one log line and stop; BEFORE hook on `outgoingMessageSender.send`; null message → return (Grindr's own resume); text null → not a text message; prefix check as today; ids from the two `long` fields via `getLongField`, passed as `CommandHandler(ownId, otherId)` (same order as 26.0.1); handled → `setResult(unit)`. Whole body in try/catch.
- [ ] **Step 3: `ExpiringMedia.kt`:** move today's `init()` body into `initOld()`; `init()` = `if (GrindrNames.has(K.CHAT_EXPIRING_IMAGE_BODY_GET_URL)) { initOld(); return }; initChatV2()`. `initChatV2()` per `chat.md` 2.3 sketch: `hookBubble(...)` for both mappers: find the message as the `.map.message` input when that optional key resolves, else the mapper's first input whose class owns the `chat.messageWithBody.body` field, else log one plain line ("Expiring media: bubble unlock is off in this Grindr version") and leave that part off (never a silent return); first record `usedUp[messageId] = (original viewsRemaining ?: 0) <= 0` (only when `messageId` is known), then set `viewsRemaining` to `Int.MAX_VALUE` on the body object, note messageId → mediaId in a `ConcurrentHashMap`, start saving photos when the link is known; constructor hooks on `ExpiringImageMetadata` (viewing time → `TimeUnit.DAYS.toMillis(365)`, large but safe against later clock additions; link → saved copy when the opening message's media is saved) and `VideoPlaybackMetadata` (link → saved copy, or Grindr's link plus a save when "Save chat videos" is on); the refresher skip (return Grindr's `Unit`) only when `has(...refresh.messageId)`, Grindr's `Unit` is known, `usedUp[messageId] == true` **and** a saved copy exists (`MediaUtils.getMediaFileUrl` for image or video); every other open goes to the server as on 26.0.1, so the sender sees "viewed" and the count goes down, and the constructor hook still shows the saved copy; the status-response constructor inputs → `Int.MAX_VALUE` only when both arg keys resolve. Constructor hooks follow the input-count/type rule above. Every optional key guarded with `has()`; every hook body in try/catch.
  - Photos are saved as soon as their bubble shows up, as on 26.0.1 today (default, owner may change).
  - Chat videos are saved when played only while the new switch "Save chat videos" is on; it is on by default (default, owner may change). Config key `save_chat_videos`, read only on this new path (26.0.1 ignores it). In `SettingsViewModel.kt` add one `SwitchSetting` next to the other hook switches: title "Save chat videos", description "Newer Grindr only: keep a copy of each chat video you play", default `true`.
- [ ] **Step 4: Package check** with every key in `chat.json` plus the 30 new keys. **Hand-off** `handoff-W1.json` with `pins149389` = the five baseline pins (reasons: "26.0.1 baseline: the class that calls the single-message GET" for the three refresher keys; "26.0.1 baseline: constructor (int available, int total)" for the two status inputs).

Tests: none new (recipes are covered by `BaselineRecipesTest` and `SecondSampleTest`; the hook logic is Xposed-bound). Brings back: Chat terminal; Expiring media (opening a used-up item from the saved copy needs the phone check).

### W2: Disable boosting and Disable shuffle

Research: `browse.md` (all).

Keys and values:

| key | 149389 | 201109 |
|---|---|---|
| `boost.fabUiModel` / `.isVisible` | `com.grindrapp.android.boost2.presentation.model.FabUiModel` / `isVisible` (unchanged) | `rsc` / `a` |
| `boost.rightNowMicrosFabUiModel` / `.isFabVisible` | `com.grindrapp.android.rightnow.presentation.model.RightNowMicrosFabUiModel` / `isFabVisible` (unchanged) | `dgr` / `d` |
| `boost.rightNowMicrosFabUiModel.isBoostFabClickEnabled` | "" | `f` |
| `boost.onDemandRowsState` / `.boost` / `.rightNow` / `.roam` | "" | `syl` / `a` / `b` / `c` |
| the 19 now-optional boost/home keys, the 13 shuffle keys | unchanged | "" |

- [ ] **Step 1: Recipes** in `boost.json`: change `boost.fabUiModel` to `{"string": "FabUiModel(isVisible="}` and `boost.rightNowMicrosFabUiModel` to `{"string": "RightNowMicrosFabUiModel(progressUiState="}` (kind stays `readable`); add the five recipes of `browse.md` 1.3. Everything else unchanged.
- [ ] **Step 2: `DisableBoosting.kt`** per `browse.md` 1.3: same order; drawer, radar, bottom bar and tooltip parts each behind `has()` with one "…not in this Grindr version, skipping that part" line; `SmallPersistentVector` lookup moved inside the bottom-bar guard; the FAB block unchanged; the Right Now block sets `isBoostFabVisible` only when present and the first resolved of `isClickEnabled` / `isBoostFabClickEnabled`; new last block nulls `boost`, `roam` and `rightNow` (default for Nick's question 3) after the `OnDemandRowsState` constructor, following the constructor input-count/type rule (only when the constructor and the three fields look as expected). Do not touch the radar roam field on 26.28.0 (it can't be null there).
- [ ] **Step 3: `DisableShuffle.kt`** per `browse.md` 2.3: the guard at the top (one log line, return) and a `has(K.BROWSE_VIEW_STATE)` guard around the second block; everything else unchanged.
- [ ] **Step 4: Package check** with every key in `boost.json` plus the five new keys. **Hand-off** `handoff-W2.json` (no pins).

Tests: none new (`BaselineRecipesTest`, `SecondSampleTest`, `NoLiteralsTest` cover it). Brings back: Disable boosting (the parts that exist), Disable shuffle (nothing to do).

### W3: Notification alerts and the "old version" dialog

Research: `notify.md` (all). Where it differs from this plan (optional flags, either groups, recipe file), follow the plan: the Notification-alerts keys use the either groups of Task 0b-catalog, and recipes go into `notify.json`, not `deferred.json`.

**Produces:** `object PermissionKind { fun isNotifications(arg: Any?): Boolean }` — `(arg as? Enum<*>)?.name == "NOTIFICATIONS"`; plain Kotlin, no Xposed.

Keys and values:

| key | 149389 | 201109 |
|---|---|---|
| `notifications.reminderManager` / `.showWarning` | `cy.g` / `a` (unchanged) | "" |
| `notifications.permissionPrefs` | "" | `zwm` |
| `notifications.rePromptCheck` / `.shouldAsk` | "" | `hf7` / `a` |
| `update.appUpgradeManager` / `.showDeprecatedVersionDialog` | `rz.v` / `b` (unchanged, now by the new recipes) | `j42` / `a` |

- [ ] **Step 1: Recipes** in `notify.json`: add the three `notifications.*` recipes of `notify.md` 1c; replace the two `update.*` recipes with those of `notify.md` 2c.
- [ ] **Step 2: `NotificationAlerts.kt`:** `if (has(reminderManager) && has(showWarning))` → today's hook unchanged; `else if (has(rePromptCheck) && has(shouldAsk))` → BEFORE hook on `shouldAsk`, `if (PermissionKind.isNotifications(param.args().firstOrNull())) param.setResult(java.lang.Boolean.FALSE)`; else one "not found in this Grindr version, skipping" line. Defaults for Nick's question 7: notifications only; the first-time ask is not touched.
- [ ] **Step 3: `DisableUpdates.kt`:** only the stale comment, find/replace exactly as `notify.md` 2c. No logic change.
- [ ] **Step 4: Tests:** `PermissionKindTest.onlyNotificationsIsAnswered` (a test enum with `NOTIFICATIONS`, `LOCATION`, `CAMERA` → true only for `NOTIFICATIONS`), `.nullOrOtherTypeIsNotAnswered` (`null`, a String `"NOTIFICATIONS"`, an `Int` → false).
- [ ] **Step 5: Package check** with every key in `notify.json` plus the three new keys. **Hand-off** `handoff-W3.json` (no pins; the `update.*` baseline pins already exist).

Brings back: Notification alerts, the "old version" dialog.

### W4: Video calls and Online indicator

Research: `calls.md` (all). Where it differs from this plan (optional flags, either groups, recipe file), follow the plan: video-call recipes go into `calls.json`, not `deferred.json`. Needs Task 0b-scanner's `calledBy` in the installed CLI. The `presence.onlineUntilCheck*` recipes (shapes only) and `chat.videoCallChatCheck` (a single `calledBy`) are right on 26.28.0 but could accept a different method on a later build: say so in the hand-off `notes` so the names reviewer re-checks their evidence on every new version.

**Produces:**
- `object CallerCheck { fun nearestGrindrCaller(frames: List<String>, skip: String): String?; fun nearestGrindrCaller(skip: String): String? }` — the first class name in `frames` that is not `skip` and doesn't start with any of `java.`, `javax.`, `jdk.`, `sun.`, `libcore.`, `dalvik.`, `android.`, `androidx.`, `com.android.`, `kotlin.`, `kotlinx.`, `de.robv.`, `org.lsposed.`, `io.github.libxposed.`, `LSPHooker`, `com.grindrplus.`; the second form reads `Thread.currentThread().stackTrace`.
- `object OnlineWindow { const val GRINDR_WINDOW_MS = 600_000L; fun isBelievable(onlineUntilMs: Long): Boolean; fun isOnline(nowMs: Long, onlineUntilMs: Long, settingMs: Long, windowMs: Long = GRINDR_WINDOW_MS): Boolean }` — `isBelievable` = `onlineUntilMs >= 1_000_000_000_000L` (a real clock time; guards against the two `Long` inputs ever being swapped); `isOnline` = `nowMs <= onlineUntilMs - windowMs + settingMs`.

Keys and values:

| key | 149389 | 201109 |
|---|---|---|
| `chat.individualChatNavViewModel` / `.isTalkBefore` | `to.p1` / `P` (unchanged) | "" |
| `chat.videoCallLauncher` / `.start` | `no.v` / `invokeSuspend` (baseline pins) | `wq6` / `invokeSuspend` |
| `chat.videoCallChatCheck` / `.hasChatted` | `to.p1` / `P` (baseline pins) | `xte` / `b` |
| `presence.onlineIndicatorUtils` / `.shouldShowOnlineIndicator` / `.lastSeen` | `nf0.u1` / `a` / `0` (unchanged) | "" |
| `presence.onlineUntilCheck` / `.isOnline` / `.isOnline.onlineUntil` / `.isOnline.profileId` | "" | `zyc` / `w` / `0` / `1` |
| `presence.profileUtilsV2` / `.onlineText` / `presence.profileUtilsV2.onlineText.onlineUntilThreshold` | unchanged | "" |

- [ ] **Step 1: Recipes:** the four video-call recipes of `calls.md` 1.3 into `calls.json`; the four `presence.onlineUntilCheck*` recipes of `calls.md` 2.3 into `unlimited.json` (append only; no other change to that file).
- [ ] **Step 2: `EmptyCalls.kt`** per `calls.md` 1.3: the 26.0.1 branch = today's hook, then `return`; missing new keys → one "Skipping video calls on empty chats" line; else BEFORE hook on `videoCallChatCheck.hasChatted` that sets `java.lang.Boolean.TRUE` only when `CallerCheck.nearestGrindrCaller(skip = <check class>) == <launcher class>` (default for Nick's question 6: Grindr's in-chat prompt is left alone).
- [ ] **Step 3: `OnlineIndicator.kt`** per `calls.md` 2.3: replace only the `else { logi(...) }` of the first block with the `else if` branch (needs `.isOnline` and `.onlineUntil`); null `onlineUntil`, `!OnlineWindow.isBelievable(onlineUntil)`, or the own profile → leave Grindr's answer; otherwise `setResult(OnlineWindow.isOnline(System.currentTimeMillis(), onlineUntil, savedDurationMillis))`. The own id (`GrindrPlus.myProfileId`) is parsed to a `Long` once and cached, not on every call (this runs for every profile on screen). When the optional `.profileId` is missing, still hook and skip only the own-profile check, with one log line saying so. The other two blocks unchanged (default for Nick's question 5: move the cut-off).
- [ ] **Step 4: Tests:** `CallerCheckTest.firstGrindrFrameIsTheCaller` (`[java.lang.Thread, com.grindrplus.x, de.robv.y, LSPHooker_1, xte, wq6, kotlin.z]`, skip `xte` → `wq6`), `.modAndFrameworkFramesAreSkipped`, `.checkClassItselfIsSkipped`, `.noGrindrFrameGivesNull`; `OnlineWindowTest.tenMinutesIsGrindrsOwnRule` (setting = window → `now <= onlineUntil`), `.shorterSettingEndsSooner` (3 min: online at `onlineUntil - 8 min`, not at `onlineUntil - 6 min`), `.longerSettingLastsLonger` (20 min: online at `onlineUntil + 9 min`), `.smallNumberIsNotATime` (a profile-id-sized number → not believable; a 2026 clock time → believable).
- [ ] **Step 5: Package check** with every key in `calls.json`, the presence keys of `unlimited.json` and the eight new keys. **Hand-off** `handoff-W4.json` with `pins149389` = the four video-call baseline pins (reasons as `calls.md` 1.3).

Brings back: Video calls, Online indicator (duration only; the window assumption is a phone check).

### W5: Assignments interceptor

Research: `assign.md` (all), spec section 9, `2628/roles-fix-report.md` (the shape-checked, never-throwing reflection pattern to copy).

**Interfaces — Produces** (all plain Java reflection, no Xposed types, so they are unit-testable):
- `class OkhttpShape private constructor(...) { companion object { fun of(responseClass: Class<*>, bodyClass: Class<*>): OkhttpShape? } fun body(response: Any): Any?; fun withBody(response: Any, newBody: Any): Any; fun newBody(text: String, contentType: Any?): Any; fun contentType(body: Any): Any?; fun string(body: Any): String }` — `of` returns `null` unless: exactly one instance field of `responseClass` has type `bodyClass`; exactly one public no-input method of `responseClass` returns a type that has exactly one non-final instance field of type `bodyClass` (or a subtype) and exactly one no-input method returning `responseClass`; `bodyClass` has a static `create(String, X)` where `X` is the return type of `contentType()`; `string()` exists. All members are found once here and made accessible.
- `object ResponseLine { data class Parsed(val code: Int, val address: String, val path: String, val host: String); fun parse(text: String?): Parsed? }` — from okhttp's `Response{protocol=…, code=…, message=…, url=…}`: code between `, code=` and `, message=`; address = text after the **last** `, url=` minus the closing `}`; host and raw path by plain string cuts that never throw (host = between `://` and the first `/`, `?` or `#`, without any `user@` and `:port`; path = from that `/` up to `?` or `#`, `/` when empty), so characters okhttp leaves unencoded (`{ } | ^` and the backtick) are fine; anything else → `null`. No `java.net.URI`.
- `object ChainResult { sealed interface Outcome { object Keep; data class Replace(val response: Any); data class Fail(val error: java.io.IOException) }; fun after(thrown: Throwable?, response: Any?, rewrite: (response: Any, markRead: () -> Unit) -> Any?, log: (String) -> Unit): Outcome; fun textAfterRewrite(text: String, change: (String) -> String, log: (String) -> Unit): String }` — today's `bodyTouched` rule: `thrown != null` or `response == null` → `Keep` (Grindr's own error or result passes through untouched). `rewrite` calls `markRead()` just before it starts reading the body. Before `markRead()`: anything thrown, of any type → `Keep` plus one log line; `null` → `Keep`. After it: a response → `Replace`; `null` → `Fail(IOException)` (the body is gone, so Grindr's response can't be kept); an `IOException` thrown → `Fail` with that same object; anything else → `Fail` wrapping it. `textAfterRewrite`: empty text or a `change` that throws → the original text (one log line), so a read body is always rebuilt, as `handleResponse` does today.
- `object ChainHook { class Tools(...); fun install(classLoader: ClassLoader, tools: Tools) }` — the 26.28.0 path (Xposed-bound, no unit tests). `Tools` carries what it reuses from `AssignmentsInterceptor`, passed in from `init()` as function references and values: `noteGrindrAnswer`, `markAppSettledOnce`, `rewriteCascade`, `modifyAssignments`, `isDumpMode`, `assignmentPaths`, `dumpPaths`, `dumpKeywords`. Nothing in `AssignmentsInterceptor.kt` is renamed or made non-private for it.

Keys and values (checked with the real scanner, scratch catalog, both bundles):

| key | 149389 | 201109 |
|---|---|---|
| `lib.okhttp.realCall` | `okhttp3.internal.connection.RealCall` (baseline pin) | `xvp` |
| `lib.okhttp.realCall.runChain` | `getResponseWithInterceptorChain$okhttp` (baseline pin) | `j` |
| `lib.okhttp.request` / `.response` / `.responseBody` | `okhttp3.Request` / `okhttp3.Response` / `okhttp3.ResponseBody` (unchanged) | `hjq` / `brq` / `hrq` (unchanged) |
| `lib.okhttp.interceptor`, `lib.okhttp.chain`, every okhttp member key | unchanged | unchanged ("" where unresolved today) |

- [ ] **Step 1: Recipes** in `network.json`:
```json
{"key": "anchor.ok.realChain", "kind": "class", "where": [{"string": " must call proceed() exactly once"}, {"hasMethod": {"params": [{"key": "lib.okhttp.request"}], "returns": {"key": "lib.okhttp.response"}}}]}
{"key": "anchor.ok.realChainInit", "kind": "method", "owner": "anchor.ok.realChain", "where": [{"name": "<init>"}]}
{"key": "lib.okhttp.realCall", "kind": "class", "where": [{"string": "Already Executed"}, {"hasFieldType": {"key": "lib.okhttp.request"}}, {"calls": "anchor.ok.realChainInit"}]}
{"key": "lib.okhttp.realCall.runChain", "kind": "method", "owner": "lib.okhttp.realCall", "where": [{"paramCount": 0}, {"returns": {"key": "lib.okhttp.response"}}, {"calls": "anchor.ok.realChainInit"}]}
```
  Evidence for the hand-off: the chain anchor is okhttp's own `RealInterceptorChain` (26.0.1) / `owp` (26.28.0), one constructor each; `runChain` is called only by the call's waiting `execute` (26.28.0 `xvp.g`, "Already Executed") and the background runner (`uvp.run`, a `Runnable`), so it runs exactly once per call; the AppLovin, FaceTec and mbridge okhttp copies have their own request types and don't match.
- [ ] **Step 2: `AssignmentsInterceptor.kt`: `init()` only.** `if (okhttpReady()) injectHttpInterceptor() /* today, untouched */ else if (has(K.LIB_OKHTTP_REAL_CALL) && has(K.LIB_OKHTTP_REAL_CALL_RUN_CHAIN) && has(K.LIB_OKHTTP_RESPONSE) && has(K.LIB_OKHTTP_RESPONSE_BODY)) ChainHook.install(<Grindr's class loader>, ChainHook.Tools(...)) else logi(<today's off line>)`; the WebSocket 403 part unchanged. Every other line of the file stays exactly as committed (`git diff` of the file touches only `init()` and, if needed, one import line).
- [ ] **Step 3: `hooks/okhttp/ChainHook.kt`.** `install()`:
  - load the call, response and body classes; `OkhttpShape.of(...)` → null: one plain log line ("Assignments interceptor is off: this Grindr version's network library didn't look as expected"), stop;
  - bind exactly one method: name = `runChain`, no inputs, return type == the response class (else log and stop), hook it AFTER;
  - in the hook: `ChainResult.after(param.throwable(), param.getResult(), { response, markRead -> rewrite(response, markRead) }, log)` → `Replace` → `setResult`; `Fail` → `setThrowable(error)`; `Keep` → nothing;
  - `rewrite`: `ResponseLine.parse(response.toString())` (null → return null); `tools.noteGrindrAnswer(host, code)`; cascade → `tools.markAppSettledOnce()`; interesting-path rule as `handleResponse` with the new-path set (`tools.assignmentPaths` plus `/public/v1/assignments`, kept in `ChainHook`); 2xx with a body only; then `markRead()`, read the text, `ChainResult.textAfterRewrite(text, { cascade → tools.rewriteCascade, dump mode → raw dump lines as today, else tools.modifyAssignments })`, rebuild with `OkhttpShape.withBody(response, newBody(changedText, contentType))`, always, even when the text didn't change.
  - The new path never calls `gridAnswer`, `sendGrid`, `readAhead` or `readGridAnswer` (the 26.0.1 "Sort grid by distance" text path, gated by `DistanceSortedGrid.handlesTextGrid`, stays byte-for-byte; on 26.28.0 the grid sort runs from the grid service).
- [ ] **Step 4: Tests:**
  - `ChainResultTest.grindrErrorPassesThroughUntouched` (`thrown` set → `Keep`, `rewrite` never called), `.failureAfterBodyReadIsIOException` (rewrite throws `IllegalStateException` after `markRead()` → `Fail` with an `IOException` whose cause is it; an `IOException` stays the same object), `.anyFailureBeforeMarkReadKeepsResponse` (an `IOException`, a `RuntimeException` and an `Error` thrown before `markRead()` → `Keep`, one log line each), `.nullAfterMarkReadIsFail`, `.rewriteErrorAfterReadRebuildsOriginalText` (`textAfterRewrite` with a throwing `change` → original text), `.uninterestingPathIsNotRead` (rewrite returns null without `markRead()` → `Keep`).
  - `OkhttpShapeTest` with fake classes shaped like 26.28.0's (a response with one body field and `q()` returning a builder with one settable body field and `a()` returning the response; a body class with static `create(String, FakeMediaType)`, `contentType()`, `string()`): `.readyOnOkhttpLikeShapes` (rebuild gives a new response with the new body), `.twoBodyFieldsIsNotReady`, `.missingStaticCreateIsNotReady`, `.finalBuilderBodyFieldIsNotReady`.
  - `ResponseLineTest.parsesCodeAndAddress` (with path and host), `.emptyMessage`, `.commaInMessage` (`message=Bad, Request`), `.braceInQueryGivesPathAndHost` (`url=https://h/p?q={a}|^}` → host `h`, path `/p`), `.garbageGivesNull`.
- [ ] **Step 5: Package check** with every key in `network.json` plus the two new keys. **Hand-off** `handoff-W5.json` with `pins149389` = the two baseline pins (reasons: "26.0.1 baseline: okhttp's call class (calls the chain's constructor, holds Already Executed)" and "26.0.1 baseline: its method that runs the interceptor chain").

Brings back: Assignments interceptor (flag overrides, grid clean-up) on 26.28.0; the airplane-mode phone check is the real proof.

---

## Wave 2

### Task I: Integration (helper, Opus 5.5 high)

**Files:** `tools/scanner/catalog/keys.json` and `app/src/main/java/com/grindrplus/core/grindr/K.kt` (hand-off corrections only, if any), `tools/scanner/data/149389/{pins.json, fingerprints.json, report.md}`, `tools/scanner/data/201109/{table.json, fingerprints.json, report.md}` (`pins.json` only if a hand-off sends a 201109 pin, expected none), `app/src/main/resources/grindrplus/tables/{149389.json, 201109.json}`, plus the app files named in hand-off `edits` (expected none).

**Interfaces — Consumes:** `handoff-W1..W5.json`, Task 0b's registrations. **Produces:** the merged shared files and a report.

- [ ] **Step 1: Catalog and K corrections** from hand-offs (`catalog`, `k`); a remove of a key still used in code (grep `K.<NAME>`): stop and report. Two packages asking for the same key: stop and report.
- [ ] **Step 2: Edits** from hand-offs (exact find/replace; a find that doesn't match exactly once: stop and report).
- [ ] **Step 3: Pins.** `149389/pins.json` += the 11 baseline pins (W1: 5, W4: 4, W5: 2), `"by": "baseline"`. Any `pins201109` (none expected): only with two pieces of evidence in the reason, confirmed by a fresh independent reviewer (Opus 5.5 xhigh) before Step 7, with `"by"` recording that honestly; otherwise leave it out and report it. Nick is not asked to judge names.

"Before" in Steps 4–7 means the commit before Wave 0: `tables/149389.json` revision 4 (with the grid work's three optional okhttp keys `lib.okhttp.request.newBuilder`, `lib.okhttp.requestBuilder.url`, `lib.okhttp.requestBuilder.build`, pinned there) and `tables/201109.json` revision 2 (those three unresolved). All scans use the full shared recipe folder and `scan1`.
- [ ] **Step 4: 26.0.1 scans first.** No pins: every key with a recipe = its 149389 pin; "not in 26.0.1" keys unresolved (`BaselineRecipesTest`'s rule). With pins (after Step 3), into scratch: this scan's `features` is the reference for Step 5. Write `fingerprints.json` and `report.md` to `tools/scanner/data/149389/`.
- [ ] **Step 5: 26.0.1 table.** Rebuild `149389.json` the way the last round did (scratch script from catalog + 149389 pins): pinned keys `resolved`/`manual`; keys "not in 26.0.1" by the Task 0b rule `unresolved`/`manual`/`""` with note "Not in this Grindr version"; `features` from the scanner's `Features.of` rule (don't hand-roll a third copy; take Step 4's with-pins scan as the reference); `revision` 5 (from 4); `schema` 1 (every group lists its first member and there are no `text` entries; if the computed schema isn't 1, stop and report); `scanner` stays `"baseline"`. Check with a script against the revision-4 table: **every entry that existed before has the same value and status** (the three grid okhttp keys included); for each owner present before, `features` = old keys minus the now-optional or re-owned ones (Disable boosting 23 → 4, Disable shuffle gone, Online indicator minus the three `profileUtilsV2` keys, Assignments interceptor minus `mediaType`, `mediaTypeCompanion`, `webSocketClientImpl`; Chat terminal, Expiring media, Notification Alerts, Video calls, Sort grid by distance and every other owner unchanged); `features.core` = today's list. Then: the Step 4 with-pins scan's entry values = the rebuilt `149389.json`, and its `features` byte-identical to it.
- [ ] **Step 6: 26.28.0 scan WITHOUT `--previous`** (`--pins tools/scanner/data/201109/pins.json`). Compare with the union of every `expected201109` (keys in no hand-off keep their value and status from the revision-2 table, the three grid okhttp keys included). Run once more WITH `--previous tools/scanner/data/149389` into scratch: every `resolved`/`fingerprint` entry there that isn't in the no-`--previous` table → stop and report (expected: none). Write `table.json`, `fingerprints.json`, `report.md` (from the no-`--previous` run) to `tools/scanner/data/201109/`.
- [ ] **Step 7: 26.28.0 built-in table.** If no hand-set pin is waiting for its reviewer: copy `tools/scanner/data/201109/table.json` to `app/src/main/resources/grindrplus/tables/201109.json` (`revision` 3 (from 2), `schema` 2); run the scan workflow's core check (the `missing_core` jq from `.github/workflows/grindr-scan.yml`, read-only) on it: must be empty. Confirm in the report that no baked or published table has a higher revision already (149389 ≥ 5, 201109 ≥ 3). **Nothing is published to the download server until Nick has done the phone checks.**
- [ ] **Step 8: Report:** the features that now run on 26.28.0 and those still off (from `report.md`), counts (by recipe / by hand / not found), every pin added, every correction or edit applied, the revision check.

Tests: none new (Task F runs everything). **Lead after Task I:** compile check, commit by path.

---

## Wave 3

### Task F: Final checks and review

- [ ] **Step 1 (lead): Build** `assembleDebug :tools:scanner:installDist :tools:bundler:installDist` → `BUILD SUCCESSFUL`.
- [ ] **Step 2 (lead): All tests once:** `testDebugUnitTest :tools:common:test :tools:scanner:test :tools:bundler:test` with both bundles present (so `BaselineRecipesTest` and `SecondSampleTest` run). Fix failures (fix helper, test-first where a test can show it), then rerun only the failed classes.
- [ ] **Step 3 (helper, commands only, Sonnet 5.5 medium): Scans** (with `scan1`) with the freshly built CLI into `C:/Users/nbetc/AppData/Local/Temp/d2628b/F/`:
  - 26.0.1 without pins: every key with a recipe = its `149389/pins.json` value; "not in 26.0.1" keys unresolved.
  - 26.0.1 with pins: every entry's value = `tables/149389.json`.
  - 26.28.0 with pins, **no `--previous`**: `table.json` byte-identical to `tools/scanner/data/201109/table.json` and (entries and features) to `tables/201109.json`; run twice, byte-identical outputs.
  - Report pass/fail per check and the 26.28.0 counts. No fixes.
- [ ] **Step 4: Reviews** (two fresh reviewers, Opus 5.5 xhigh, in parallel):
  - **Names reviewer:** every new or changed 26.28.0 value against its evidence (recipe uniqueness on both bundles, the research's two anchors); every recipe change still gives the 26.0.1 value; nothing brought back by a look-alike; the `--previous` scratch scan adds nothing; for the shape-only `presence.onlineUntilCheck*` recipes and the single-`calledBy` `chat.videoCallChatCheck`, the evidence that exactly the intended method matched (to be re-checked on every new Grindr version).
  - **Code reviewer:** the whole diff (`git diff <the commit before Wave 0 recorded at the gate>..HEAD` plus the working tree) against the Review Focus list: every new path runs only where the 26.0.1 name is missing, and today's bodies are word for word; every new hook body catches its errors; constructor hooks check input count and types; the Assignments 26.28.0 path (only `IOException` leaves it, no Proxy, only `init()` changed in `AssignmentsInterceptor.kt`, grid-sort lines untouched); the Expiring media skip only for used-up items with a saved copy; any new wait uses `HumanDelay`; early answers are Grindr's own types; no Grindr code or text in the repo; plain wording; no AI attribution.
- [ ] **Step 5: One fix pass** (fix helpers, Opus 5.5 medium), each fix test-first where a test can show it; rerun only the affected tests and scans; if a recipe or pin changed, Task I Steps 5–7 are rerun for the affected tables.
- [ ] **Step 6 (lead): Commit** by path. No push (needs Nick's explicit OK).
- [ ] **Step 7: Phone checks for Nick** (manual, 26.28.0 with the built-in table, then a quick pass on 26.0.1): the list in the spec, "Phone checks". On 26.0.1 the same features behave exactly as before.

## Not planned (infeasible on 26.28.0, see the spec)

- Disable boosting: the radar boost button and the side drawer (Grindr removed them); the after-boost restart animation (cosmetic, no stable anchor); removing the Store & Profile tab (it now holds your profile; would need rebuilding a renamed list type).
- Disable shuffle: nothing to switch off (Grindr removed shuffle and the two banners).
- Online indicator: the feature-flag part and the "Online now" threshold part (gone in Grindr).
- Assignments interceptor: reusing today's Proxy interceptor (would crash on network errors); the WebSocket 403 log line (log only).
- Expiring media: a separate expiring-video kind (all chat videos are limited now).

## Review fixes applied (2026-12-18)

1. Critical, grid work in the same files: gate before Wave 0 (no grid builder running, the listed paths clean), base commit recorded for Task 0a and Task F; W5's 26.28.0 path moved to new `hooks/okhttp/ChainHook.kt`, so only `init()` of `AssignmentsInterceptor.kt` changes; Task I checks against 149389 rev 4 (with the grid's three okhttp keys) and 201109 rev 2.
2. Important, `ChainResult`: today's `bodyTouched` rule via `markRead()`; any failure before it keeps the response; null after it fails; read bodies always rebuilt; path/host by string cuts in `ResponseLine`; four new tests.
3. Important, refresher skip: only when the item was used up before the mod changed it and a saved copy exists; opens with views left reach the server as on 26.0.1.
4. Important, shared recipe folder: package checks scan a scratch copy of the Wave 0 recipes with only their own files swapped in; Task I scans the shared folder.
5. Minor, viewing time: `TimeUnit.DAYS.toMillis(365)` instead of `Long.MAX_VALUE`.
6. Minor, constructor hooks: change inputs or fields only when input count and types are as expected.
7. Minor, Online indicator risk line: corrected in the spec (the answer also reaches analytics/paywall data, same as 26.0.1).
8. Minor, swapped inputs: `OnlineWindow.isBelievable` (below 1e12 → Grindr's answer), own id cached as a `Long`, new test.
9. Minor, research vs plan: one line in Global Constraints and in Task 0b-catalog, W3, W4.
10. Minor, counts and names: 29 Expiring-media recipes; full key `presence.profileUtilsV2.onlineText.onlineUntilThreshold`.
11. Minor, missing `.profileId`: still hook, skip only the own-profile check, one log line.
12. Minor, bubble message input: fall back to the input that owns `chat.messageWithBody.body`, else one log line saying that part is off.
13. Minor, shape-only and single-`calledBy` recipes: W4 notes it; the names reviewer re-checks their evidence on every new version.
14. Minor, hand-set pins: confirmed by an independent reviewer with an honest `"by"`, not by Nick.
15. Minor, Task I order: 26.0.1 scans (Step 4) now come before the table rebuild (Step 5).
16. Minor, scan cap: `scan1` lock with 3 `mkdir` slots under `d2628b/scanlock/`.
17. Minor, phone checks and Wave 0: two phone checks added in the spec (online dot agrees across screens; grid sort plus Assignments interceptor together); the lead copies `keys.json` before 0a/0b; Task 0b split into 0b-scanner and 0b-catalog.
- Owner defaults (not review findings): photos saved when their bubble shows up; chat videos behind the new "Save chat videos" switch, on by default; both "default, owner may change". The model table and the "tests once at the end" rule were checked and are unchanged in substance.

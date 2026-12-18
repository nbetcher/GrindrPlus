# Grindr 26.28.0 Support Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** GrindrPlus starts and works on Grindr 26.28.0 (version code 201109), all features at once except the ones Grindr redesigned (Disable boosting, Disable shuffle, Notification alerts, the Disable-updates "old version" dialog, Video calls, plus the parts found redesigned in research: most of Profile details, Unlock Explorer, probably Quick block, Unlimited profiles' old browse-grid parts). Grindr 26.0.1 (149389) behaves exactly as today.

**Architecture:** Names stay in per-version tables built by the scanner. New this round: an "either of these names" rule in the catalog that the scanner resolves while it writes the table (so every existing checker keeps working unchanged), two small recipe conditions (`readBy`, `usedAsMethodAnnotationValue`), a hand-set catalog kind `text`, version paths in the mod that run only where a 26.0.1 name is missing, and a database path that talks to Grindr's own bundled SQLite through its native methods. Recipes are first split into area files so eight packages can work at once on separate files; one integration step alone edits the shared files.

**Tech Stack:** as the migration plan (Kotlin 2.0.0, AGP 8.10.1, JDK 17 from Android Studio's JBR, dexlib2/smali, org.json in tools, JUnit 4). No new libraries.

**Spec:** `docs/superpowers/specs/2026-12-17-grindr-26-28-support-design.md` (on top of `docs/superpowers/specs/2026-12-17-grindr-version-migration-design.md`). Research every task reads for its own area: `.superpowers/sdd/2026-12-17-grindr-version-migration/recon-2628.md`, `.superpowers/sdd/2026-12-17-grindr-version-migration/2628/{core,database,libraries,split}.md`.

## Global Constraints

- Repo `F:/Dev/GrindrPlus`, branch `connection-layer`, local only. Grindr package `com.grindrapp.android`.
- Bundles (read-only, never copied into the repo): 26.0.1 = `F:/Dev/GrindrPlus/com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_6fdec45ac310df6a13d0957e00497841_apkmirror.com.apkm`; 26.28.0 = `D:/Nearby Sharing/Grindr_26.28.0.aspk`.
- Scanner command (Git Bash): `JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" JAVA_OPTS=-Xmx4g F:/Dev/GrindrPlus/tools/scanner/build/install/scanner/bin/scanner show|find|scan ...`. Scratch output only under `C:/Users/nbetc/AppData/Local/Temp/d2628/<task id>/`. Scripts in scratch run with `python -I`.
- **Unsure means unresolved.** A recipe resolves only on exactly one match. Never pin a 26.28.0 name without two independent pieces of evidence (for example a printed label plus a caller), both written in the pin's `reason`; such pins carry `"by": "lead (to be checked by Nick)"`. A redesigned part (its class is gone) stays off: no hunting for look-alikes.
- **No similarity fallback in anything that ships (review fix I1, lead's call).** The scanner's `RecipeEngine.fallBack`/`lookAlike` accepts the closest look-alike at ≥80% similarity when `--previous` is given and a recipe matched 0 or 2+ candidates, recording `"via": "fingerprint"`. That is exactly how a wrong name could reach the table once this round resolves many owner classes (album, tap, chat models) and their members start finding look-alikes. **Rule: the committed `tools/scanner/data/201109/table.json` and the shipped `tables/201109.json` are built WITHOUT `--previous`, so no similarity hit is ever committed. `SecondSampleTest` scans without `--previous` too.** Package checks additionally run the 26.28.0 scan WITH `--previous` and list in the hand-off what the fallback would add for the package's keys (evidence only); nothing from the fallback is ever accepted silently (Task I Step 6, names reviewer).
- **The `{"namePrefix": …}` class condition is NOT added this round (lead's call).** okhttp/Retrofit runtime classes are found by a recipe only where exactly one class matches on both versions; otherwise per-version pins with two anchors (`libraries.md` has the values). The Retrofit-annotation condition `{"usedAsMethodAnnotationValue": "<path>"}` IS in scope (it is needed either way).
- **26.0.1 must not change.** Code: `if (GrindrNames.has(oldKey)) <today's path> else <new path>`, or `GrindrValues.read/write` (getter first). Recipes: every key still resolves on 26.0.1, without pins, to exactly its value in `tools/scanner/data/149389/pins.json`. A new key that doesn't exist on 26.0.1 is optional and stays unresolved there. A literal replaced by a key gets a 26.0.1 pin equal to that literal.
- **Prefer skipping over rebuilding** for small or cosmetic hook parts: guard with `GrindrNames.has(...)`, and ask in the hand-off for the key to become optional.
- **No Grindr code or text** in any repo file beyond class/member names and the kinds of text recipes already use (API paths, printed `label=` text, HTTP header names, Grindr's database file/table names).
- Canonical JSON everywhere (keys sorted, 2-space indent, `\n`, trailing newline). Recipe files: `json.dumps({"recipes": [...sorted by key...], "schema": 1}, indent=2, sort_keys=True, ensure_ascii=False) + "\n"`.
- **Tests (owner's standing rule):** every task writes its tests while building; nobody runs tests until Task F, which runs everything once and then reruns only failures.
- **Gradle:** only the lead runs Gradle, except where a task says otherwise (none does). Command: `JAVA_HOME="C:\\Program Files\\Android\\Android Studio\\jbr" PATH="${PATH//\"/}" ./gradlew --no-daemon "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" <tasks>`. Compile check = `assembleDebug :app:compileDebugUnitTestKotlin :tools:common:compileTestKotlin :tools:scanner:compileTestKotlin :tools:bundler:compileTestKotlin`.
- **Git:** subagents never run git commands that write (read-only `git diff --stat` / `git status` are fine). Builders never commit. The lead commits each wave by path, messages without AI attribution lines. Nothing is pushed without Nick's explicit approval.
- **Files:** a task edits only the files it lists. A change needed in another task's file goes into the task's hand-off file (packages) or report (Tasks 0, 1a/1b, I) as an exact edit.
- **Five builders share one working tree and one recipe folder; here is how they don't collide (review fix I2).**
  1. Every foreseeable late key is registered in Task 1b up front (okhttp members, `lib.okhttp.certificatePinner`, `lib.kotlinx.flowKt`/`.mapLatest`, the auth-header-interceptor keys), so no builder's scan trips `KeySpace`'s "recipe for a name not in the catalog".
  2. A builder never writes a recipe for a key that is not yet in the catalog into the shared `tools/scanner/recipes` folder. Any remaining late-key recipe stays in the builder's scratch `late-recipes.json`; the builder scans with a **scratch recipe folder** assembled from the other packages' files via `git show <Task 1b commit>:tools/scanner/recipes/<file>` plus its own files from the working tree plus its scratch late file. The hand-off format carries a `"recipes"` list that Task I merges into the right area file.
  3. The "only my files changed" check is `git diff --stat -- <the package's own paths>` **plus** a self-reported list of every file the builder changed, all of which must be in the package's list. A diff that is scoped to the package's paths cannot be broken by the other packages' concurrent edits.
- Plain wording in anything Nick reads (reports, log lines, hand-off `notes`, pin reasons).
- No phone runs in this plan; the phone checks at the end are for Nick.

## Shared formats (new this round)

**Catalog `either`** (`tools/scanner/catalog/keys.json`, optional top-level list next to `keys`): `{"keys": ["<26.0.1 name>", "<newer name>", ...], "owners": ["..."]}`. For each listed owner, the table's `features` lists the first member that is resolved (status `resolved`, value not empty); if none is, all members. Rules: 2+ distinct catalog keys, none optional; every group owner is an owner of every member; a key is in at most one group per owner.

**Catalog kind `text`**: a hand-set text value (no recipe). Its hint must start with `pin-only: `. The scanner accepts its pin only if some class in the app's code holds exactly that text.

**New recipe conditions** (Task 1a adds them to the reference at the top of `Conditions.kt`):
- `{"readBy": "<method key>"}` (F): the method found for that key reads this field, directly or by calling a one-line getter of this field's class that returns it (the call may name the class or an interface it lists).
- `{"usedAsMethodAnnotationValue": "text"}` (C): some method anywhere in the app carries an annotation whose type is this class and whose value is exactly the text.

**Hand-off file** (one per package, the only way to ask for shared-file changes): `.superpowers/sdd/2026-12-17-grindr-version-migration/2628/handoff-P<n>.json`, canonical JSON:
```json
{
  "catalog": {"add": [ {catalog entry} ], "change": [ {"key": "...", "optional": true, "hint": "..."} ], "either": [ {"keys": [], "owners": []} ], "remove": ["key"]},
  "edits": [ {"file": "app/src/main/java/...", "find": "exact old text", "replace": "new text", "why": "plain words"} ],
  "evidence": {"<key>": "26.28.0 evidence in plain words (two anchors for any pin)"},
  "expected149389": {"<key>": "<value, or \"\" for not in 26.0.1>"},
  "expected201109": {"<key>": "<value, or \"\" for stays unresolved>"},
  "fallbackAdds201109": {"<key>": "<value the similarity fallback adds when scanned WITH --previous, or \"\">"},
  "k": {"CONSTANT_NAME": "key"},
  "notes": "plain-language summary for the integrator and Nick",
  "package": "P<n>",
  "pins149389": [ {"by": "baseline", "key": "...", "reason": "26.0.1 baseline: ...", "value": "..."} ],
  "pins201109": [ {"by": "lead (to be checked by Nick)", "key": "...", "reason": "...", "value": "..."} ],
  "recipes": {"<area file name>.json": [ {recipe for a late key only} ]},
  "redesigned": ["key", "..."]
}
```
`expected201109` lists every key in the package's recipe files plus its new keys. `fallbackAdds201109` (review fix I1) lists what the similarity fallback would resolve for the package's keys when the 26.28.0 scan is run WITH `--previous` — evidence for the names reviewer; the committed table is built without it. `recipes` (review fix I2) holds any late-key recipe the builder could not write into the shared folder (because the key was not registered in Task 1b); Task I merges each into the named area file. `edits` is for another package's app file only (applied by Task I). A package may add one more list, `"ifNickSaysPartial"` (catalog `change` entries applied only if Nick chooses that option; P4 uses it for Profile details — see Nick's answer 3, "run the parts that still work").

**Package check** (every package runs it on both bundles; `<n>` = package number):
```bash
SC=F:/Dev/GrindrPlus/tools/scanner/build/install/scanner/bin/scanner
export JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" JAVA_OPTS=-Xmx4g
B1="F:/Dev/GrindrPlus/com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_6fdec45ac310df6a13d0957e00497841_apkmirror.com.apkm"
B2="D:/Nearby Sharing/Grindr_26.28.0.aspk"
T=C:/Users/nbetc/AppData/Local/Temp/d2628/P<n>
# CAT  = the repo catalog, or a scratch copy with the hand-off's catalog changes applied.
# RCP  = tools/scanner/recipes, or a scratch recipe folder (Global Constraints: late-key rule) when the
#        package has a late-key recipe not yet in the catalog.
# KEYS = comma list: every catalog key in the package's recipe files plus its new keys.
CAT=...; RCP=...; KEYS=...
"$SC" scan --bundle "$B1" --catalog "$CAT" --recipes "$RCP" --keys "$KEYS" --out "$T/v1"                               # no pins
"$SC" scan --bundle "$B2" --catalog "$CAT" --recipes "$RCP" --pins "$T/pins201109.json" --keys "$KEYS" --out "$T/v2"   # committed-table rule: no --previous
"$SC" scan --bundle "$B2" --catalog "$CAT" --recipes "$RCP" --pins "$T/pins201109.json" --previous F:/Dev/GrindrPlus/tools/scanner/data/149389 --keys "$KEYS" --out "$T/v2prev"  # I1: what the similarity fallback would add
python -I "$T/compare.py" "$T/v1/table.json" "$T/want149389.json" && python -I "$T/compare.py" "$T/v2/table.json" "$T/want201109.json"
```
`$T/pins201109.json` = `tools/scanner/data/201109/pins.json` plus the package's proposed pins (scratch copy). Diff `$T/v2/table.json` against `$T/v2prev/table.json`: every key whose value or status differs (a `"via": "fingerprint"` hit) goes into the hand-off's `fallbackAdds201109` (I1); the builder never pins such a value without its own two anchors. `compare.py` (scratch):
```python
import json, sys
t = json.load(open(sys.argv[1]))["entries"]; want = json.load(open(sys.argv[2]))
bad = [f"{k}: want {v!r}, got {t.get(k, {}).get('value')!r} ({t.get(k, {}).get('status')})"
       for k, v in sorted(want.items()) if (t.get(k, {}).get("value") or "") != v]
print("\n".join(bad) or "all match"); sys.exit(1 if bad else 0)
```
Pass: (1) 26.0.1: every non-pin-only key of the package = its `pins.json` value (new keys: `expected149389`; keys not in 26.0.1: `""`); (2) 26.28.0 (no `--previous`): every key = `expected201109`; no key that resolved before the package changes value unless `evidence` says why the old value was wrong; (3) a full scan (no `--keys`) of each bundle still loads (against the scratch recipe folder when a late-key recipe is in play); (4) `git diff --stat -- <the package's own paths>` shows only the package's own files, and the builder's self-reported list of changed files is a subset of the package's list (I2).

## Review Focus

1. **The either rule picks the same name in the table and in the code, and never weakens a gate.** The first member found is the one listed; none found keeps the owner off; 26.0.1's `features` for existing owners keep today's keys; every built-in table is start-up complete; the single `Features.of` is the only copy of the rule (`TableWriter.write`'s `either` parameter is required, no default — M1). Tests: Task 1a `TableWriterTest.eitherListsFirstResolvedMember`, `.eitherListsSecondWhenFirstMissing`, `.eitherListsAllWhenNoneFound`, `.eitherLeavesOtherOwnersAlone`; `CatalogTest.eitherOwnerMustOwnEveryMember`; Task 1b `CatalogConsistencyTest.everyTableCoversEveryCatalogKey`, `.everyBuiltInTableIsCoreReady`.
2. **Start-up on 26.28.0 can't be stopped early, and a look-alike method can't beat the right field.** Nothing before the attach hook throws — the `spoofSignatures` and `sslUnpinning` calls in `XposedLoader.handleLoadPackage` (P1 owns that file) and every hook inside `spoofSignatures`/`sslUnpinning` are each in a `Guard.step`; the token/roles getter keys match only "the getter of that field"; the 26.28.0 roles header is replaced only when Grindr already set it, never added (`RolesHeaderTest.rewritesOnlyWhenPresent`, P5). Tests: Task 1a `GuardTest.failingStepIsLoggedAndTheRestRun`, `.aThrowingLoggerDoesNotEscape` (I3), `ConditionsTest.readByDirectFieldRead`, `.readByThroughGetterOnInterface`, `.readByIgnoresNonPureGetter`; Task 1b `GrindrNamesTest.firstResolvedFollowsOrder`; `BaselineRecipesTest.everyKeyMatchesTheBaseline` (26.0.1 still `w`/`D`).
3. **The phone's SQLite never touches Grindr's files; the bundled path is used only with all native names known, one connection at a time, and only on the pinned files.** Tests: Task 1b `DatabaseEngineTest` (all 8 input combinations — M8c — including `requeryComesFirst`, `bundledNeedsAllNativeNames`, `unknownEngineRefusesInsteadOfPhoneSqlite`); P8 `BundledSqlTest.insertSqlAndBindOrder`, `.updateBindsValuesThenWhereArgs`, `.quotesIdentifiers`, `.nullStringNeverReachesNative` (M8a), `DatabasePlaceTest.requeryIgnoresPlace`, `.bundledPlaceMapsToKey`, `.tablesByFileUsesOnlyPinnedFiles` (I7); Task 1a `RecipeEngineTest.textPinMustBeInCode`.
4. **GET, POST, PUT and DELETE are told apart by use, never by order.** Tests: Task 1a `ConditionsTest.usedAsMethodAnnotationValueMatchesOnlyThatType`, `DexIndexTest.methodAnnotationValuesGroupsByType`; P1 `RetrofitNamesTest.verbsComeFromTable`; `BaselineRecipesTest` (26.0.1 gives `retrofit2.http.*`).
5. **26.0.1 is unchanged, nothing ships via the similarity fallback, and an older build can't install a 26.28.0 table.** Tests: `BaselineRecipesTest.everyKeyMatchesTheBaseline` (keys not in 26.0.1 must stay unresolved), `CatalogConsistencyTest.everyBaselineEntryResolved`, `.pinsMatchTable` (relaxed per M2), Task 1a `SecondSampleTest.committed201109TableMatchesScan` (scans WITHOUT `--previous`, I1); Task 1b `SchemaVersionTest.oldBuildRefusesSchema2`, `.parseAcceptsSchema1And2` (I6); Task I's literal-to-key script.

---

## Execution waves

| Wave | Work | Agents (at most 5 builders at a time) | Needs |
|---|---|---|---|
| 0a | Task 0 split the recipe files | 1 helper, commands only | — |
| 0b | Task 1a scanner + its tests | 1 builder; then the lead: compile check, `:tools:scanner:installDist`, smoke scan, commit | Task 0 |
| 0c | Task 1b app helpers, DB step 0, schema 2, app tests, catalog + `K` registrations | 1 builder (may be the same agent after 1a); then the lead: compile check, commit | Task 1a |
| 1 | Packages P1–P8 | 5 builders: A = P1 then P2, B = P3, C = P5, D = P4 + P6, E = P8 then P7 | Task 1a + 1b + new scanner CLI |
| — | Lead confirms with Nick the hand-set 26.28.0 names (D3's five plus any new `lead (to be checked by Nick)` pins) before the 201109 table ships — the END gate, Nick's answer 6 | — | wave 1 hand-offs |
| 2 | Task I integration | 1 helper; then the lead: compile check, commit | all hand-offs |
| 3 | Task F final checks and review | lead (Gradle), 1 helper (commands only), 2 reviewers, fix helpers | Task I |

A package is the unit of ownership, not of agents: if builder A, D or E runs long, the lead may launch its second package as its own builder (files stay disjoint). P2 waits for P1's annotation keys (same agent, in order). P7 runs after P8 in agent E only to balance load. **Nick's design questions are all answered up front (2026-12-17; see spec "Decisions"), so builders do not wait on a mid-run ask (review fix I4). The only remaining Nick step is the END confirmation of the hand-set names, which gates only whether the 201109 table ships, not what builders write.**

### Models and reasoning (Nick's answer 5, this run)

Nick: "efficient, but not capped too much — 5 builders at once is fine." His standing 4-agent note is overridden for this run (recorded as Nick's call). About 13 agents in all (8 packages on 5 builders + Task 0 + Task I + 2 reviewers + fix helpers) is accepted.

| Agent | Kind | Model | Reasoning |
|---|---|---|---|
| Task 0 | helper, commands only | Sonnet 5.5 | medium |
| Task F scans | helper, commands only | Sonnet 5.5 | medium |
| Task 1a, Task 1b, P1–P8 | builder (implementation) | Opus 5.5 | medium |
| Fix helpers after review | builder (implementation) | Opus 5.5 | medium |
| Task I | helper (merging needs judgment) | Opus 5.5 | high |
| Reviewers (names, code) | reviewer | Opus 5.5 | xhigh |

Set model and reasoning explicitly on every launch. Fix helpers are implementation work, so they are Opus 5.5 **medium** this run (Nick's answer 5 overrides the standing "review/verify/fix at xhigh" note — recorded as Nick's call; review fix M11). A helper that reports it is stuck is relaunched one level up, never down. **Cap concurrent full-bundle scans at about 3** (each scanner run takes ~4 GB; the machine has 31 GB, and the lead's Gradle also needs ~4 GB — M11). Each subagent gets: Global Constraints, Shared formats, its own task text, the spec path and the research file(s) its task names.

---

## Wave 0

### Task 0: Split the recipe files by area (helper, commands only)

**Files:**
- Create: `tools/scanner/recipes/{albums,antiblock,chat,core,deferred,libraries,network,profile-details,profiles,services,small-features,unlimited}.json`
- Delete: `tools/scanner/recipes/group-1.json`, `group-2.json`, `group-3.json`
- Scratch: `C:/Users/nbetc/AppData/Local/Temp/d2628/T0/` (script, before/after scans)

**Interfaces — Produces:** the 12 files above; together they hold exactly the 389 recipes of today, each once. No code change (the scanner reads every `*.json` in the folder).

- [ ] **Step 1: Scan before.** With the installed CLI and today's recipes: `scan --bundle "$B1" --catalog tools/scanner/catalog/keys.json --recipes tools/scanner/recipes --out $T/before1` (no pins) and `scan --bundle "$B2" ... --pins tools/scanner/data/201109/pins.json --previous tools/scanner/data/149389 --out $T/before2`.
- [ ] **Step 2: Split** with a scratch script. Each recipe goes to the file of the **first** rule whose prefix its key starts with; `anchor.*` recipes go by the anchor list below. Any key that matches no rule or anchor: stop and report it, don't guess.

| order | file | key starts with |
|---|---|---|
| 1 | `deferred.json` | `boost.`, `home.bottomNavigation`, `home.tooltipLambda`, `ctor.homeScreenBottomNavigationUiModel`, `browse.shuffleUiState`, `browse.viewState`, `notifications.`, `update.`, `chat.individualChatNavViewModel` |
| 2 | `unlimited.json` | `usersession.userSession.rolesUpdated` |
| 3 | `core.json` | `usersession.userSession`, `device.deviceInfo`, `http.`, `location.` |
| 4 | `libraries.json` | `retrofit.` |
| 5 | `services.json` | `auth.service`, `chat.restService`, `phrases.`, `profile.restService`, `albums.service`, `chat.addSavedPhrase` |
| 6 | `albums.json` | `albums.` |
| 7 | `unlimited.json` | `profile.profileViewState.isChatPaywalled`, `profile.profileViewState.getShouldLockQuickbar`, `profile.profile.isBlockable`, `profile.profile.component60`, `paywall.`, `binding.`, `ads.`, `upsell.`, `featureFlags.`, `usersession.feature`, `taps.`, `presence.`, `settings.`, `ctor.distanceUiState`, `androidx.` |
| 8 | `antiblock.json` | `block.individualUnblockViewModel`, `chat.deleteConversationPlugin`, `chat.inboxDeleteConversations`, `chat.conversationDeleteNotification`, `ctor.conversationDeleteNotification`, `network.serverNotification` |
| 9 | `network.json` | `network.webSocket`, `thirdParty.safeDk` |
| 10 | `profiles.json` | `chat.chatArgs`, `chat.chatActivityV2Companion`, `chat.directConversationMetaData`, `home.homeActivity` |
| 11 | `chat.json` | `chat.` |
| 12 | `profile-details.json` | `profile.barProfile`, `profile.profileBarView`, `profile.profileBarBinding`, `profile.distanceUtils`, `profile.profileViewState`, `block.`, `profile.profileViewHolder`, `profile.profileViewBinding` |
| 13 | `profiles.json` | `profile.`, `cascade.`, `browse.profileTagCascadeFragment`, `browse.onProfileClicked`, `store.` |
| 14 | `small-features.json` | `ban.`, `auth.`, `ctor.bannedArgs`, `device.utility`, `session.`, `thirdParty.fyber`, `thirdParty.playCore`, `config.`, `browse.browseExploreMapActivity`, `ageVerification.` |

  Anchors:
  - `albums.json`: `anchor.g3.albumBodyUiData.isViewable`, `anchor.g3.albumClickEvent.isViewable`, `anchor.g3.fullScreenUiState.contentToPaywall`, `anchor.g3.spankBankPaywallContent`, `anchor.g3.spankBankPaywallContent.albumId`, `anchor.g3.spankBankPaywallContent.paywallUrls`
  - `antiblock.json`: `anchor.g1.conversationDeleteNotificationIds`, `anchor.g3.serverNotification.notificationId`, `.payload`, `.refValue`, `.status`, `.typeValue`
  - `chat.json`: `anchor.g1.chatMessage`, `anchor.g1.chatMessageContent`, `anchor.g1.chatMessageMetaData`, `anchor.g1.expiringImageBody.duration`, `anchor.g1.expiringImageBody.viewsRemaining`, `anchor.g1.expiringPhotoStatusResponse.available`, `anchor.g1.expiringPhotoStatusResponse.total`, `anchor.g1.expiringVideoBody.maxViews`, `anchor.g1.expiringVideoBody.viewsRemaining`
  - `core.json`: `anchor.g3.userSession.profileIdText`
  - `deferred.json`: `anchor.g1.homeRestartCollector`, `anchor.g1.homeRestartCollectorInit`, `anchor.g1.homeRestartLambdaInner`, `anchor.g1.homeRestartLambdaInnerInit`
  - `profile-details.json`: `anchor.g2.blockedProfilesAdapter`, `anchor.g2.profileBarBinding`, `anchor.g2.profileViewBinding`, `anchor.g2.profileViewState.height`, `anchor.g2.profileViewState.weight`
  - `profiles.json`: `anchor.g2.cacheState.items`, `anchor.g2.cachedProfile.isPartialProfile`, `anchor.g2.cachedProfile.upsellType`, `anchor.g2.profile.profileId`, `anchor.g2.profileWithPhoto.profile`
  - `services.json`: `anchor.g1.authLoginEmail`, `anchor.g2.addSavedPhraseRequest`, `anchor.g2.chatRestService.addSavedPhrase`, `.deleteSavedPhrase`, `.incrementPhraseFrequency`, `anchor.g3.albumsService.getAlbum`, `.getAlbumsShares`, `.removeAlbumShares`, `.viewAlbum`
  - `small-features.json`: `anchor.g1.httpExceptionResponse`
  - `unlimited.json`: `anchor.g1.chatInterstitialEmitter`, `anchor.g1.chatInterstitialEmitterInit`, `anchor.g1.profile.isBlockable`, `anchor.g1.profileViewState.isChatPaywalled`, `anchor.g2.alertDialogBuilder`, `anchor.g2.assignment`, `anchor.g2.inserts.mpuFree`, `anchor.g2.inserts.mpuXtra`, `anchor.g2.profileViewState.shouldLockQuickbar`, `anchor.g2.tap.isViewable`, `anchor.g2.tapsInboxEntity.isViewable`, `anchor.g2.upsellsV8.mpuFree`, `anchor.g2.upsellsV8.mpuXtra`

- [ ] **Step 3: Check counts.** Recipes per file must be: albums 69, antiblock 21, chat 35, core 10, deferred 45, libraries 4, network 9, profile-details 48, profiles 38, services 26, small-features 24, unlimited 60 (total 389); no key in two files. A different count: stop and report (the split is wrong, not the table).
- [ ] **Step 4: Scan after** with the same two commands into `$T/after1`, `$T/after2`. `table.json`, `fingerprints.json` and `report.md` must be byte-identical to `before1` / `before2`.
- [ ] **Step 5: Report** the counts, the byte-identity result and the scan folders. The lead commits: `git commit -m "Scanner recipes: one file per area" -- tools/scanner/recipes`.

Tests: none (Step 4 is the proof).

### Task 1a: Scanner and its tests (builder) — M12 split, scanner files only

Research to read: `core.md` sections 1–2, `database.md` section 4.4, `libraries.md` part 2, `split.md` sections 2 and 4.3.

**Files (disjoint from Task 1b):**
- Modify (scanner): `tools/scanner/src/main/kotlin/com/grindrplus/tools/scanner/{Scan.kt, io/Catalog.kt, io/TableWriter.kt, report/ReportWriter.kt, recipe/Conditions.kt, recipe/RecipeEngine.kt, recipe/Recipe.kt, dex/DexIndex.kt}`; create `io/Features.kt`.
- Modify (scanner tests): `tools/scanner/src/test/kotlin/com/grindrplus/tools/scanner/{CatalogTest, TableWriterTest, ReportWriterTest, ConditionsTest, RecipeEngineTest, DexIndexTest, BaselineRecipesTest}.kt`; create `SecondSampleTest.kt`.

**Interfaces — Produces:**
- `data class EitherGroup(val owners: List<String>, val keys: List<String>)`; `Catalog.loadEither(path: Path, keys: List<CatalogKey>): List<EitherGroup>` (absent list = none; violations → `IllegalArgumentException` naming the group). `Catalog.load` keeps its signature; `KINDS` gains `"text"`; a `text` key whose hint doesn't start with `pin-only: ` is refused.
- `object Features { fun of(catalog: List<CatalogKey>, either: List<EitherGroup>, entries: Map<String, ResolvedEntry>): SortedMap<String, List<String>> }` — optional keys never gate; either rule as in Shared formats (core.md 1.3 has the code).
- `TableWriter.write(..., either: List<EitherGroup>)` — the `either` parameter is **required, no `= emptyList()` default** (review fix M1), so no caller can skip the rule silently; builds `features` with `Features.of`. `ReportWriter` builds "Switched off on this version" from `Features.of` and adds a short list "Not needed here (another name stands in)". `Scan.run` loads the groups once and passes them to both.
- Conditions `ReadBy(method: String)` (field recipes only, JSON `readBy`) and `UsedAsMethodAnnotationValue(value: String)` (class recipes only); `KeyLookup` gains `fun methodInfos(key: String): List<MethodInfo>?` and `fun methodAnnotationValues(className: String): Set<String>`; `RunState` implements both; `DexIndex` gains `fun methodAnnotationValues(type: String): Set<String>` (precomputed once). Update the reference comment at the top of `Conditions.kt`. **No `{"namePrefix": …}` condition this round (lead's call).**
- `RecipeEngine.checkPin`: kind `text` → accepted only if some `ClassInfo.strings` holds exactly the value, else "A person set this name, but it failed a check: the app's code holds no text "…"". A recipe of kind `text` stays an error (Recipe `KINDS` unchanged).

- [ ] **Step 1: Write tests** (not run) — the scanner cases from the list below (`CatalogTest`, `TableWriterTest`, `ReportWriterTest`, `ConditionsTest`, `DexIndexTest`, `RecipeEngineTest`, `BaselineRecipesTest`, `SecondSampleTest`). `BaselineRecipesTest` reads the catalog as Task 1b will leave it, but it is only run at Task F, so order is fine.
- [ ] **Step 2: Implement** the scanner changes above. Don't touch pins, `149389.json`, any recipe file, `keys.json`, or any app file.
- [ ] **Step 3: Report** final scanner signatures and every scanner file changed.

**Lead after Task 1a:** compile check; `:tools:scanner:installDist`; smoke scan of both bundles with Task 0's commands → every pre-existing key's entry equals Task 0's `after1` / `after2` (no catalog keys added yet, so `features` is unchanged); commit by path (`tools/scanner/src`).

### Task 1b: App helpers, DB step 0, schema 2, app tests, catalog + `K` (builder) — after Task 1a

Research to read: `core.md` sections 1 and 2, `database.md` sections 4.1–4.4, `libraries.md` part 1 and 2, `split.md` sections 2 and 4.2–4.3.

**Files (disjoint from Task 1a):**
- Modify (app): `app/src/main/java/com/grindrplus/core/grindr/{GrindrNames.kt, K.kt, NameTable.kt}`, `app/src/main/java/com/grindrplus/core/DatabaseHelper.kt` (step 0 only); create `app/src/main/java/com/grindrplus/utils/{GrindrValues.kt, Guard.kt}`, `app/src/main/java/com/grindrplus/core/db/DatabaseEngine.kt`.
- Modify (schema 2, review fix I6 / lead's call): `app/src/main/java/com/grindrplus/core/grindr/NameTable.kt` (parse), `manager/.../installation/steps/BakeNameTableStep.kt`, `tools/bundler/.../Publish.kt`, and the bundler's `BundleVerifier`.
- Modify (app tests): `app/src/test/java/com/grindrplus/core/grindr/{GrindrNamesTest, CatalogConsistencyTest}.kt`; create `app/src/test/java/com/grindrplus/core/db/DatabaseEngineTest.kt`, `app/src/test/java/com/grindrplus/utils/GuardTest.kt`, `app/src/test/java/com/grindrplus/core/grindr/SchemaVersionTest.kt`.
- Modify (data): `tools/scanner/catalog/keys.json` (register the planned keys and the either groups only; no pins, no tables).

**Interfaces — Produces:**
- `GrindrNames.firstResolved(vararg keys: String): String?` (first resolved key in the order given).
- `object GrindrValues { fun read(obj: Any, getterKey: String, fieldKey: String): Any?; fun write(obj: Any, setterKey: String, fieldKey: String, value: Any?) }` (getter/setter key first, then field; neither → `MissingGrindrName(getterKey)`; core.md 1.6).
- `object Guard { fun step(label: String, log: (String) -> Unit, block: () -> Unit): Boolean }` — runs `block`, catches any `Throwable`, logs "Skipped <label>: <message>" and returns `false`. **The log call is itself wrapped so a throwing logger cannot escape the guard** (review fix I3). Pure Kotlin (no Xposed), so it is unit-testable. Used for every early hook that must never stop start-up.
- `object DatabaseEngine { enum class Choice { REQUERY, BUNDLED, OFF_UNKNOWN_BUNDLED, OFF_UNKNOWN }; fun choose(requeryPresent: Boolean, bundledNamesKnown: Boolean, bundledPresent: Boolean): Choice }` — requery first; bundled only when all native names are known; otherwise off. Never a phone-SQLite choice. The test covers all 8 input combinations (review fix M8c).
- `DatabaseHelper.open()` (step 0): requery branch first and unchanged; bundled detection = `androidx.sqlite.driver.bundled.BundledSQLiteDriver` **or** `androidx.sqlite.driver.bundled.BundledSQLiteConnectionKt` loads; `bundledNamesKnown = false` for now (P8 wires it); `FrameworkHandle` is no longer reachable from `open()` (delete it); refusals: "The mod doesn't know this Grindr version's database yet; database access is off" / "Couldn't tell which SQLite Grindr uses; database access is off".
- **Schema 2 (review fix I6 / lead's call C):** a name table that uses this round's new features (any `text`-kind entry, or any `either` group whose member listed in `features` is NOT that group's first, 26.0.1, member — i.e. the table really needs this round's new code; plan re-check fix). The rebuilt 149389 table lists every group's first member and has no text entries, so it stays schema 1 is stamped `"schema": 2`. The new `NameTable.parse`, `HookGate`/`BakeNameTableStep`, `BundleVerifier` and bundler `Publish` accept schema **1 and 2**. Builds compiled before this round must fail closed on a schema-2 table: Task 1b first **verifies** that the current `NameTable.parse` rejects an unknown/newer schema; if it silently ignores `schema`, that is fixed here so old builds refuse schema 2 (otherwise the publish-only release rule in I6 is the only protection — note it in the report). Tables that use none of this round's new features stay `"schema": 1` and install on old builds as today. This is how an older build can never pick up a 26.28.0 table and run the bundled-database path without the step-0 safety fix.
- Catalog registrations (all in `keys.json`, sorted; a `K.kt` constant for each, name = key split on `.`, camelCase → UPPER_SNAKE, joined with `_`). Hints come from the named research section. Owners of `lib.retrofit.*`: the hooks whose files call the `RetrofitUtils` function that needs that name (grep the call sites, including through `hookService`); start from `split.md` 4.2.

| key | kind | owners | optional | for |
|---|---|---|---|---|
| `usersession.userSession.authTokenFlowField` | field | core | no | P1 |
| `usersession.userSession.rolesStringField` | field | Enable unlimited, core | no | P1 |
| `lib.retrofit.retrofit`, `lib.retrofit.get`, `.post`, `.put`, `.delete` | class | per call sites | no | P1 |
| `lib.retrofit.retrofit.create` | method | per call sites | no | P1 |
| `lib.retrofit.response` | class | Unlimited albums | yes | P1/P3 |
| `lib.gms.mapView`, `lib.gms.cameraUpdateFactory`, `lib.gms.onMapReadyCallback` (and any other GMS map class `LocationSpoofer.kt` names that 26.28.0 lacks) | class | Location spoofer | yes | P1 |
| `lib.playCore.appUpdateInfo` (class), `.updateAvailability`, `.isUpdateTypeAllowed` (method) | | Disable updates | no | P2 |
| `albums.paywalledAlbum.albumId`, `.paywallUrls` | field | Unlimited albums | no | P3 |
| `albums.albumBodyUiData.isViewableField`, `albums.albumClickEvent.isViewableField` | field | Unlimited albums | no | P3 |
| `albums.fullScreenUiState.contentToPaywall` | field | Unlimited albums | yes | P3 |
| `profile.profile.localUpdatedTime`, `.remoteUpdatedTime` | field | Unlimited profiles | no | P4 |
| `upsell.inserts.mpuFree`, `.mpuXtra`, `upsell.upsellsV8.mpuFree`, `.mpuXtra`, `taps.tap.isViewableField` | field | Feature granting | no | P5 |
| `lib.androidx.alertDialogBuilder` (class), `.show` (method) | | Feature granting | no | P5 |
| `network.serverNotification.typeValue`, `.refValue` | field | Anti Block | no | P6 |
| `chat.expiringImageBody.duration`, `.viewsRemaining`, `chat.expiringVideoBody.maxViews`, `.viewsRemaining` | field | Expiring media | no | P6 |
| `lib.okhttp.clientBuilder`, `.interceptor`, `.chain`, `.mediaType`, `.mediaTypeCompanion`, `.responseBody`, `.response`, `.request` | class | Assignments interceptor | no | P7 |
| `lib.okhttp.certificatePinner` (class), `lib.okhttp.httpUrl` (class), `lib.okhttp.requestBuilder` (class), `lib.okhttp.responseBuilder` (class) | class | Assignments interceptor | yes | P7 |
| okhttp **member** keys (review fix M13, lead's call C — the member rewrite is in this round). See the member table below. | method/field | Assignments interceptor | varies | P7 |
| `http.authHeaderInterceptor` (class), `http.authHeaderInterceptor.addHeaders` (method) | — | Enable unlimited | no | P1 recipe; P5 uses (roles gap) |
| `lib.kotlinx.flowKt` (class), `lib.kotlinx.flowKt.mapLatest` (method) | — | Unlimited profiles | no | P4 (register now to avoid a late key — I2) |
| `db.bundledSqlite.driverNatives`, `.connectionNatives`, `.statementNatives`, `.libraryLoader` | class | as `database.md` 4.3 | yes | P8 |
| `db.userFile`, `db.chatsFile`, `db.notesFile`, `db.notesTable` | text | as `database.md` 4.3 | yes | P8 |

**okhttp member keys to register now** (review fix M13 / `libraries.md` 1a; owner Assignments interceptor; the 26.0.1 value is the literal member name, so each gets a 149389 baseline pin; 26.28.0 is resolved by P7 — recipe where one match on both, else pin with two anchors; member keys stay optional so the whole interceptor fails closed if one can't be settled):

| key | kind | 26.0.1 value | 26.28.0 | how P7 settles |
|---|---|---|---|---|
| `lib.okhttp.clientBuilder.addInterceptor` | method | `addInterceptor` | `a` | shape `(interceptor)Builder` on `lib.okhttp.clientBuilder` |
| `lib.okhttp.clientBuilder.interceptors` | method | `interceptors` | P7 | the `List`-returning no-arg method |
| `lib.okhttp.clientBuilder.certificatePinner` | method | `certificatePinner` | P7 | the method taking `lib.okhttp.certificatePinner` |
| `lib.okhttp.chain.request` | method | `request` | P7 | no-arg returning `lib.okhttp.request` |
| `lib.okhttp.chain.proceed` | method | `proceed` | `b` | takes `lib.okhttp.request`, returns `lib.okhttp.response` |
| `lib.okhttp.request.url` | method | `url` | `a` | no-arg returning `lib.okhttp.httpUrl` |
| `lib.okhttp.request.newBuilder` | method | `newBuilder` | P7 | no-arg returning `lib.okhttp.requestBuilder` |
| `lib.okhttp.requestBuilder.header` | method | `header` | P7 | takes two `String`, returns `lib.okhttp.requestBuilder` |
| `lib.okhttp.requestBuilder.build` | method | `build` | P7 | no-arg returning `lib.okhttp.request` |
| `lib.okhttp.httpUrl.encodedPath` | method | `encodedPath` | P7 | no-arg `String` on `lib.okhttp.httpUrl` |
| `lib.okhttp.httpUrl.host` | method | `host` | P7 | no-arg `String` on `lib.okhttp.httpUrl` |
| `lib.okhttp.response.code` | method | `code` | P7 | no-arg `int` on `lib.okhttp.response` |
| `lib.okhttp.response.body` | method | `body` | P7 | no-arg returning `lib.okhttp.responseBody` |
| `lib.okhttp.response.newBuilder` | method | `newBuilder` | P7 | no-arg returning `lib.okhttp.responseBuilder` |
| `lib.okhttp.mediaTypeCompanion.get` | method | `get` | `m` | takes `String`, returns `lib.okhttp.mediaType` |

Members whose name is kept on 26.28.0 stay string literals in code, no key: `Interceptor.intercept`, `ResponseBody.string/bytes/contentType/contentLength`, and the static `ResponseBody.create` (now a static on `lib.okhttp.responseBody`, not on a `Companion` — the code calls the static directly). `libraries.md` 1a has the evidence.

  Hint changes: `usersession.userSession.authTokenFlow` and `.rolesString` get the core.md 2.2 hints (`authTokenFlow` loses its `pin-only: ` prefix; P1 writes its recipe).
  Either groups (8): the ones in `split.md` 4.2. The roles group's owners are registered `["core"]` only here; **Task I adds `Enable unlimited` to that group only if the roles-gap mechanism's keys resolved** (spec section 2.9 / "For Nick: roles gap"): `http.authHeaderInterceptor.addHeaders` resolved on 26.28.0 **and** `lib.okhttp.request.newBuilder`/`lib.okhttp.requestBuilder.header`/`.build` resolved. If they did not, Enable unlimited stays off on 26.28.0 — a table-level choice, not code (Nick's instruction 4).

The scanner-test cases live in Task 1a (`CatalogTest.eitherGroupsAreRead`, `.eitherOwnerMustOwnEveryMember`, `.eitherKeyInTwoGroupsForOneOwnerIsRefused`, `.eitherOptionalMemberIsRefused`, `.textKeyNeedsPinOnlyHint`, **and three new catalog cases per M12: a group with fewer than 2 keys, a duplicate key, an unknown key**; `TableWriterTest.eitherListsFirstResolvedMember`, `.eitherListsSecondWhenFirstMissing`, `.eitherListsAllWhenNoneFound`, `.eitherLeavesOtherOwnersAlone`; `ReportWriterTest.switchedOffUsesEitherRule`, `.notNeededListShowsStandIns`; `ConditionsTest.readByDirectFieldRead`, `.readByThroughGetterOnClass`, `.readByThroughGetterOnInterface`, `.readByIgnoresNonPureGetter`, `.usedAsMethodAnnotationValueMatchesOnlyThatType`; `DexIndexTest.methodAnnotationValuesGroupsByType`; `RecipeEngineTest.textPinMustBeInCode`, `.textPinFoundResolves`; `BaselineRecipesTest.everyKeyMatchesTheBaseline` — an optional key with no 26.0.1 pin is "not in 26.0.1" and must stay **unresolved** without pins, pin-only keys including every `text` key are skipped as today; `SecondSampleTest.committed201109TableMatchesScan` — scan the 26.28.0 bundle (env `GRINDR_SAMPLE_BUNDLE`, default `D:\Nearby Sharing\Grindr_26.28.0.aspk`; `Assume`-skipped when absent) with `tools/scanner/data/201109/pins.json` and **without `--previous`** (review fix I1); `table.json` must be byte-identical to `tools/scanner/data/201109/table.json`.)

- [ ] **Step 1: Write tests** (not run):
  - `GrindrNamesTest.firstResolvedFollowsOrder` (both resolved → first; first unresolved → second; none → null).
  - `CatalogConsistencyTest`: `everyTableCoversEveryCatalogKey` now covers **every** table under `app/src/main/resources/grindrplus/tables/` and computes the expected `features` with the either rule from that table's own entries; `everyBaselineEntryResolved` accepts `"status": "unresolved", "via": "manual", "value": ""` for exactly the optional keys with no 149389 pin; `pinsMatchTable` **relaxed per M2** — for 149389 the pinned keys plus the "not in 26.0.1" keys equal the table keys, and for 201109 only "every pin's value equals the table value" (do not assert every entry is pinned); new `everyBuiltInTableIsCoreReady` (every `features.core` key resolved with a value).
  - `DatabaseEngineTest` — **all 8 combinations** of (requeryPresent, bundledNamesKnown, bundledPresent) (review fix M8c), including `requeryComesFirst` (requery + bundled → `REQUERY`), `bundledNeedsAllNativeNames` (bundled present, names unknown → `OFF_UNKNOWN_BUNDLED`), `unknownEngineRefusesInsteadOfPhoneSqlite` (nothing present → `OFF_UNKNOWN`); no combination ever yields a phone-SQLite choice.
  - `GuardTest.failingStepIsLoggedAndTheRestRun` (three steps, the second throws `NoClassDefFoundError` → first and third run, one "Skipped" line, the second returns `false`), `.aThrowingLoggerDoesNotEscape` (review fix I3 — the `log` lambda throws; `step` still returns `false` and does not propagate).
  - `SchemaVersionTest.parseAcceptsSchema1And2` (new `NameTable.parse` accepts both), `.oldBuildRefusesSchema2` (the pre-round parse path rejects schema 2 — asserts the fail-closed behaviour this task relies on; review fix I6).
- [ ] **Step 2: Implement** the app, schema-2 and catalog changes above. Don't touch pins, `149389.json`, any recipe file, or any scanner `src` file (Task 1a owns those).
- [ ] **Step 3: Report** final signatures, every file changed, the full list of registered keys with `K` names, and whether the current `NameTable.parse` already fails closed on schema 2 (if not, what was changed).

**Lead after Task 1b:** compile check; smoke scan of both bundles with Task 0's commands → for every key that existed before this round, the entry must equal Task 0's `after1` / `after2` (new keys may be unresolved; `features` may differ only by new keys and the either groups); commit by path (the app files listed, `tools/scanner/catalog/keys.json`).

---

## Wave 1: eight packages

Every package: builder, Opus 5.5 medium. Edits only its own files (table below). Runs the package check. Writes its hand-off. Rules in Global Constraints apply, plus:
- **Library anchors:** recipes that use library types renamed on 26.28.0 (`kotlin.coroutines.Continuation`, `SuspendLambda`, `FlowCollector`, `ViewBinding`, `ViewModel`, `ContinuationImpl`, `retrofit2.http.*`, `okhttp3.*`, kotlinx flows, `RecyclerView$Adapter/$ViewHolder`, `androidx.lifecycle.Observer`, `FragmentActivity`, `AlertController$AlertParams`) drop those conditions and anchor on Grindr's own text, labels, shapes or other found keys. No shared recipes for kotlin internals.
- **Renamed readable classes** (`split.md` / R4: `albums.albumBodyUiData`, `albums.albumClickEvent`, `albums.freshData`, `albums.fullScreenUiState`, `albums.onFreshItemClicked`, `profile.profileWithPhoto`, `taps.tap`, `taps.tapsInboxEntity`, and `chat.chatArgs`, which moved package): **Nick answered yes (answer 2), and the kind stays `readable` — only the recipe changes (review fix I5).** The package writes a recipe on the class's own printed text (e.g. the class whose `toString` starts with the old name) that still gives the exact old name on 26.0.1. Do **not** change the catalog kind to `class`: the scanner already accepts a `class` recipe on a `readable` key, and `readable` keys never take the similarity fallback (`fallBack` returns unresolved for them), so keeping `readable` is what keeps a look-alike from winning. No catalog or 149389 kind changes; nothing for Task I to undo here.
- **Hooked getters with no getter left:** either an "after every constructor, set the field" path on the new path only, with written evidence that Grindr builds the object through a constructor (and the either group in the hand-off), or skip the part (`has()` guard; optional in the hand-off).
- **A feature that needs a key in `deferred.json`:** guard that part with `has()` and ask for the key to become optional; don't edit `deferred.json`.
- **Owner class in another package's file:** a member recipe may name it; test with a scratch pin. Never edit that file.

### Who owns what

| pkg | recipe files | app files (under `app/src/main/java/com/grindrplus/`) | new files / tests |
|---|---|---|---|
| P1 | `core.json`, `libraries.json` | `XposedLoader.kt` (review fix I3), `core/http/Interceptor.kt`, `utils/RetrofitUtils.kt`, `utils/SuspendResultUtils.kt` (only if needed), `hooks/LocationSpoofer.kt`, `hooks/AntiDetection.kt`, `hooks/SignatureSpoofer.kt` | `utils/RetrofitNames.kt`; test `app/src/test/java/com/grindrplus/utils/RetrofitNamesTest.kt` |
| P2 | `services.json`, `small-features.json` | `hooks/{BanManagement, LocalSavedPhrases, ChatIndicators, ProfileViews, DisableAnalytics, DisableUpdates, FlushSession}.kt` | — |
| P3 | `albums.json` | `hooks/UnlimitedAlbums.kt`, `hooks/albums/**`, `persistence/mappers/AlbumMapper.kt` | — |
| P4 | `profile-details.json`, `profiles.json` | `hooks/{ProfileDetails, QuickBlock, UnlimitedProfiles}.kt`, `core/Utils.kt`, `commands/Profile.kt` | — |
| P5 | `unlimited.json` | `hooks/{EnableUnlimited, FeatureGranting, OnlineIndicator, UnlockExplorer}.kt` | — |
| P6 | `chat.json`, `antiblock.json` | `hooks/{ChatTerminal, ExpiringMedia, AntiBlock}.kt`, `GrindrPlus.kt`, `hooks/antiblock/**` except `BlockAlerts.kt` | — |
| P7 | `network.json` | `hooks/AssignmentsInterceptor.kt`, `hooks/SSLUnpinning.kt` | `hooks/network/GrindrOkHttp.kt` (optional helper) |
| P8 | `database.json` (new) | `core/DatabaseHelper.kt`, `core/http/Client.kt`, `commands/Database.kt`, `hooks/antiblock/BlockAlerts.kt` | `core/db/**` (except `DatabaseEngine.kt`); tests `app/src/test/java/com/grindrplus/core/db/{BundledSqlTest, DatabasePlaceTest}.kt` |

Nobody edits this round: `deferred.json`, `hooks/{DisableBoosting, DisableShuffle, NotificationAlerts, EmptyCalls, WebSocketAlive}.kt`, `core/CoroutineHelper.kt` (left untouched — lead's call C), `manager/**`, `bridge/**`, `ui/**`, `tools/bundler/**`, `.github/**`, **except the schema-2 files Task 1b owns** (`manager/.../BakeNameTableStep.kt`, `tools/bundler/.../Publish.kt`, the bundler's `BundleVerifier`), and every file Task 1a, Task 1b or Task I owns.

### P1: Start-up and shared libraries

Research: `core.md` 2, `libraries.md` 1b–1d and part 2, `split.md` 5.1.

**Interfaces — Consumes:** Task 1a `readBy`, `usedAsMethodAnnotationValue`; Task 1b `GrindrNames`, `Guard`, registered `K` constants. **Produces** (P2, P3 and P5 rely on these):
- `RetrofitUtils.hookCreate(stage: HookStage = HookStage.AFTER, callback: <today's hook callback type>)` — hooks the method `K.LIB_RETROFIT_RETROFIT_CREATE` of class `K.LIB_RETROFIT_RETROFIT`, **binding the exact parameter list `(java.lang.Class)` so only that overload is hooked, never `hookAllMethods` across look-alikes (review fix M3)**. `RETROFIT_NAME` is removed (P2 changes its four call sites). `isGET/isPOST/isPUT/isDELETE/findPOSTMethod/hookService/createServiceProxy/createSuccess` keep their signatures; inside a service proxy these must never throw — `RetrofitNames.verbOf` uses `has()` and returns `null` (M3).
- `object RetrofitNames { fun verbOf(annotationClassName: String): String? }` — `"GET"`, `"POST"`, `"PUT"`, `"DELETE"` from the table's `lib.retrofit.*` values, else `null`. No Xposed, so it is unit-testable. `RetrofitUtils` uses it.
- Recipes for `http.authHeaderInterceptor` (class) and `.addHeaders` (method) — the roles-gap anchor P5 consumes. The class is the one holding the const strings `L-Grindr-Roles` and `L-Device-Info`; the method is the one on it holding `L-Grindr-Roles`. Verified unique on both bundles: 26.0.1 `zr.c`/`a`, 26.28.0 `umf`/`a` (a class implementing okhttp's `Interceptor` whose `(Request): Request` method adds the auth headers). Do **not** name `okhttp3.Interceptor`/`okhttp3.Request` in the recipe (renamed on 26.28.0); anchor on the two Grindr header strings only.

- [ ] **Step 1: Core recipes** (`core.md` 2.4): anchors `anchor.g3.authHeaders` / `.add`; field recipes with `readBy`; getter recipes on `returnsField`; **promote the anchors to the catalog keys `http.authHeaderInterceptor` / `.addHeaders`** (same recipe shape) so the roles-gap hook can reach the method. Expected 26.0.1: `D`, `p`, `w`, `D`, `zr.c`, `a`; 26.28.0: `B`, `n`, unresolved, unresolved, `umf`, `a`.
- [ ] **Step 2: `Interceptor.kt`** (the mod's OWN okhttp client) per `core.md` 2.7 (method if resolved, else field; 26.0.1 path unchanged). **Roles-gap, mod side:** when the roles getter key is absent (26.28.0) and Enable unlimited is active, the mod's interceptor sends `L-Grindr-Roles: []` rather than the field value (the field holds faked roles on 26.28.0). Read the "active" flag from a small shared holder that `EnableUnlimited` sets (P5 requests this via its hand-off `edits` on `Interceptor.kt`); on 26.0.1 the getter hook already yields `[]`, so this path does not change 26.0.1. See spec section 2.9.
- [ ] **Step 3: Start-up guards — `XposedLoader.kt` and the functions it calls (this is the start-up blocker on 26.28.0; review fix I3).** `XposedLoader.handleLoadPackage` calls `spoofSignatures(lpparam)` then `sslUnpinning(lpparam)` and only then registers the `Application.attach` hook. Wrap **both calls** in `Guard.step` (register the attach hook first so it runs even if a guard logs), so an argument evaluated for a `findClass(...)` or a clone-only hook can't throw out of `handleLoadPackage`. Pre-attach, the mod's `Logger` has no output yet, so these guards log with `XposedBridge.log` (or `android.util.Log`). Inside `hooks/SignatureSpoofer.kt` wrap each hook (each Firebase class, `ly.img.android.c#d`, the two Facebook hooks, `firebase.messaging.Metadata`) in its own `Guard.step`. Check each on 26.28.0 with `scanner show` and list in the hand-off which are skipped there (known: `FirebaseInstallationServiceClient`, `ConfigRealtimeHttpClient`, `firebase.messaging.Metadata` are missing; `ly.img.android.c` has no `d`). Don't add keys here: this code runs before the table loads. (`SSLUnpinning.kt` gets the same treatment in P7.) `hooks/AntiDetection.kt`: guard each Crashlytics/Sift part the same way.
- [ ] **Step 4: Retrofit.** Annotation recipes in `libraries.json` (`libraries.md` part 2 anchors). `lib.retrofit.retrofit` / `.create`: a recipe only if one resolves to exactly one class on both bundles (for example: a method `(java.lang.Class) → java.lang.Object` that calls `java.lang.reflect.Proxy#newProxyInstance(...)`, cross-checked), otherwise pin-only (catalog hint change in the hand-off) with 26.0.1 baseline pins `retrofit2.Retrofit` / `create` and 26.28.0 pins `ntq` / `a` with two anchors each. `lib.retrofit.response` (recipe in P1's `libraries.json` — review fix M7): recipe if unique on both, else leave unresolved on 26.28.0 (optional). `RetrofitUtils.kt` reads every name from the table.
- [ ] **Step 5: `LocationSpoofer.kt`:** map picker only when `GrindrNames.has(K.LIB_GMS_MAP_VIEW)` (and the other map keys); otherwise the typed-coordinates path. `name` recipes for the `lib.gms.*` keys (resolve on 26.0.1, unresolved on 26.28.0). Spoofing itself untouched.
- [ ] **Step 6: Tests:** `RetrofitNamesTest.verbsComeFromTable` (table with 26.28.0-style values → `verbOf("qhm") == "POST"`, `verbOf("retrofit2.http.POST") == null`; with 26.0.1 values → `verbOf("retrofit2.http.GET") == "GET"`).
- [ ] **Step 7: Package check** with keys of `core.json`, `libraries.json` and the new `usersession.*`, `lib.retrofit.*`, `lib.gms.*` keys. Expected 26.28.0: `core.md` 2.5 (core complete with D3's pins), `lib.retrofit.get/post/put/delete` = `o5e`/`qhm`/`shm`/`p79`.
- [ ] **Step 8: Hand-off** `handoff-P1.json`.

Brings back: the mod starts; Retrofit plumbing for P2/P3; location features (already found).

### P2: Retrofit services and small features (after P1, same agent)

Research: `split.md` 5.2, `libraries.md` part 2 (consuming side), `recon-2628.md` rows for these features.

- [ ] **Step 1: Services** in `services.json`: service classes by verb + path, e.g. `{"hasMethodAnnotation": {"type": {"key": "lib.retrofit.post"}, "value": "v3/me/prefs/phrases"}}`; endpoint methods by `{"annotation": {"type": {"key": "lib.retrofit.get"}, "value": "..."}}`; args by position on those methods. Includes `albums.service` and its four args (P3's code uses them), `auth.service`, `chat.restService`, `phrases.restService`, `profile.restService`.
- [ ] **Step 2: Call sites:** replace `findClass(RETROFIT_NAME).hook("create", HookStage.AFTER) { ... }` with `RetrofitUtils.hookCreate { ... }` in `ChatIndicators.kt`, `LocalSavedPhrases.kt`, `ProfileViews.kt`, `DisableAnalytics.kt`.
- [ ] **Step 3: Ban management:** `auth.service` (+ `loginEmail.request`), `device.utility` (+ `androidId`); `auth.loginEmailRequest` is pin-only: propose a 26.28.0 pin only with two anchors.
- [ ] **Step 4: Disable updates (lead's call C: run its other parts on 26.28.0; the upgrade-dialog names become optional).** `config.appConfiguration` (+ `.appVersion`), the Play-core update service (+ `requestUpdateInfo`); `DisableUpdates.kt` uses the `lib.playCore.*` keys (registered in Task 1b, `small-features.json` holds the recipes — review fix M7) instead of literal names. The "old version" dialog part (`update.appUpgradeManager`, `.showDeprecatedVersionDialog`) is guarded with `has()`; the hand-off asks for both keys to become optional (only the dialog is deferred).
- [ ] **Step 5: Flush session** (`session.refreshSessionUseCases` + `execute`): find by shape/callers or list as redesigned. **Disable analytics:** `thirdParty.fyberNetwork` (+ `send`); guard each literal SDK class in `DisableAnalytics.kt`. **Maps key prompt:** recipe for `browse.browseExploreMapActivity` (its code is in `GrindrPlus.kt`, P6's file: any code change goes in `edits`).
- [ ] **Step 6: Package check** with all keys of `services.json`, `small-features.json` and `lib.playCore.*`. **Hand-off** `handoff-P2.json`.

Tests: none new (recipes are covered by `BaselineRecipesTest` and the Task F scans).
Brings back: Ban management, Local saved phrases, Chat indicators, Profile views, Disable updates (without the dialog), Disable analytics, Flush session (if found), Maps key prompt.

### P3: Albums

Research: `core.md` 3.1 row 4 and 3.2, `split.md` 5.3, R4 renamed-class list.

- [ ] **Step 1: Classes:** renamed album classes (`ry0`, `sy0`, `sud`, `z1e`, `ftd` are leads, not answers) by their own printed text (Nick's answer 2: keep kind `readable`, write a text recipe on the key — review fix I5); `albums.albumBody`, `freshContent`, `freshPaywallStatus*`, `spankBankAlbum*` by labels. `py0` is unconfirmed: prove what it is or leave unresolved.
- [ ] **Step 2: Paywalled album:** promote the `anchor.g3.spankBankPaywallContent.albumId/.paywallUrls` recipes to `albums.paywalledAlbum.albumId/.paywallUrls`; point the getter recipes' `returnsField` at them; `UnlimitedAlbums.kt` reads with `GrindrValues.read`.
- [ ] **Step 3: Hooked getters** (`core.md` 3.2): `albums.album.getAlbumViewable` and `albums.albumBody.isViewable`: the constructor hooks already set the field, so skip the getter hook when missing; `albumBodyUiData.isViewable` / `albumClickEvent.isViewable`: "after constructor, set `…isViewableField`" on the new path only, with evidence; `fullScreenUiState.getContentToPaywall` (cosmetic, needs a renamed kotlinx empty map): skip when missing. Hand-off: either groups for checked pairs, optional flags for skipped ones.
- [ ] **Step 4: `AlbumBackup` response handling:** `isHttpResponse` checks `K.LIB_OKHTTP_RESPONSE` / `K.LIB_RETROFIT_RESPONSE` names when resolved, else "not an HTTP response". **`codeOf` must not call `code()` by its literal name (review fix M6): that member is renamed on 26.28.0.** Read the response code through P7's `K.LIB_OKHTTP_RESPONSE_CODE` member key when it is resolved; when it isn't, do not return early on a recognised response (treat the code as unknown rather than losing the response). Both the class key and the code member key live in P7's `network.json`; P3 reads them via `K` and tests with a scratch pin.
- [ ] **Step 5: Package check** with every `albums.*` key in `albums.json` and the new album keys. **Hand-off** `handoff-P3.json`.

Brings back: Unlimited albums (with P1's Retrofit keys and P2's `albums.service*`).

### P4: Profiles (Unlimited profiles, Profile command, Profile details, Quick block)

Research: `split.md` 2 item 1 and 5.4, `core.md` 3.1 row 5, 3.3, 3.4.

- [ ] **Step 1: Research first (keep it short):** for `ProfileViewState`, `ProfileBarView`, `ProfilesViewModel`/profile view holder, `DistanceUtils`, `ServerDrivenCascade*`, record "renamed (found, with evidence)" or "redesigned (gone)" in the hand-off.
- [ ] **Step 2: Unlimited profiles:** `profileRepo` (+ `getProfilesWithPhotosFlow` + arg), `profileWithPhoto` + `getProfile`, `isProfileClickAllowed`; timestamps through `GrindrValues.write` (either groups registered). Skip when missing: `store.upsellBottomBarView.show(.view)`, `cascade.*`, `cascade.cachedProfileSimpleName`, `browse.onProfileClickedLambda` (the old browse grid; "disable profile swipe" then does nothing on 26.28.0). `FlowKt.mapLatest`: use the registered keys `lib.kotlinx.flowKt`/`.mapLatest` (Task 1b registered them, so **not** a late key — review fix I2 / M7). A recipe only if one match on both; otherwise a 26.28.0 pin with two anchors, else skip that step.
- [ ] **Step 3: Profile command** (`core/Utils.kt`, `commands/Profile.kt`): `chat.chatArgs` (moved package), `chat.chatActivityV2Companion`, `profile.profileType(.favorites)`, `profile.referrerType(.notification, .unifiedCascade)`, `profile.profilesActivityCompanion`; check the `ChatArgs` constructor shape (a version path if it changed).
- [ ] **Step 4: Profile details and Quick block (Nick's answer 3: run the parts that still work; the rest waits for the redesign round).** Mark the gone names optional so the working parts run: guard the parts that still exist (blocked-list names, maybe distance) with `has()`, and in the hand-off's `catalog.change` make the redesigned/gone profile-detail and quick-block keys optional. The shared key `profile.profileViewState` is **P5's to make optional** (pre-assigned per review fix M5) — P4 does not touch it. Put the optional flips for the parts P4 would need as a separate `"ifNickSaysPartial"` list only where a part is purely cosmetic and Nick might still want it off; the default this round is to run whatever resolves. Quick block: `block.blockViewModel` (`kq3` is a lead) and view-holder keys; likely redesigned (leave off, list under `redesigned`).
- [ ] **Step 5: Package check** with every key of `profile-details.json`, `profiles.json` and the new timestamp keys. **Hand-off** `handoff-P4.json`.

Brings back: Unlimited profiles (without the browse-grid parts), Profile command. Profile details, Quick block: likely not.

### P5: Enable unlimited, Feature granting, Online indicator, Unlock Explorer

Research: `core.md` 2.9 and 3.2–3.3, `split.md` 2 items 1–2 and 5.5, spec section 2.9 and "For Nick: roles gap", final-review note on the Store tab index.

**Consumes (roles gap):** P1's `http.authHeaderInterceptor` / `.addHeaders` keys and P7's `lib.okhttp.request.newBuilder` / `lib.okhttp.requestBuilder.header` / `.build` member keys.

- [ ] **Step 1: Roles — gap-free substitution (spec section 2.9, review of Nick's instruction 4).** Recipe `usersession.userSession.rolesUpdated` (`core.md` 2.9; 26.0.1 `W`, 26.28.0 `I`) and `.roles` arg. `EnableUnlimited.kt`:
  - Keep the `rolesUpdated` BEFORE hook that fakes the roles argument (internal unlimited) — bind the exact parameter list `(java.util.List)` so only that overload is hooked (review fix M3).
  - Roles header to Grindr: when `has(rolesString)` (26.0.1), keep today's getter hook → `[]`. When the getter is gone (26.28.0), **do not reset the field** (that leaves the cross-thread window core.md 2.9 warns about, and it would also blank the field for the internal roles readers). Instead hook `http.authHeaderInterceptor.addHeaders` (`umf.a(Request): Request`, Grindr's own auth-header okhttp interceptor) with an AFTER hook and rewrite the returned request's `L-Grindr-Roles` header to `[]` via `lib.okhttp.request.newBuilder` → `lib.okhttp.requestBuilder.header` → `.build`. This substitutes at the single point the header is built, per request, on the calling thread, with no shared-field mutation → gap-free, and it leaves the field holding the faked roles that the internal gates read (exactly 26.0.1's behaviour). The builder must first confirm (scanner/dexdump) that `umf.a` reads the roles field directly with no session getter to hook; if a session getter turns up, hook that instead.
  - **Replace, never add (plan re-check):** the AFTER hook first reads the request's existing `L-Grindr-Roles` header and rewrites it to `[]` only when it is present; requests Grindr sends without that header (anonymous/session endpoints) leave unchanged. Test: `RolesHeaderTest.rewritesOnlyWhenPresent` (present → `[]`; absent → untouched; other headers untouched).
  - The mod's own client is covered in P1 Step 2 (its interceptor sends `[]` when active).
  - **Gate:** the roles group's owners stay `["core"]` unless the three keys above resolve on 26.28.0 (Task I adds `Enable unlimited` only then — table-level, per Nick's instruction 4). If the okhttp member keys can't be settled by P7, Enable unlimited stays off on 26.28.0; say so in the hand-off and spec "For Nick: roles gap".
- [ ] **Step 2: Store tab (review fix M4):** `EnableUnlimited.kt` removes the Store tab. Do **not** hard-code position 4 on an unverified version: identify the tab by a stable signal it carries (its label/text or a found key), or guard the removal behind a named key that is unresolved on 26.28.0 until verified, so it never runs where position 4 isn't confirmed to be Store. State the chosen signal in the hand-off.
- [ ] **Step 3: Chat paywall:** Grindr's models now print a fixed "not paywalled", so skip that hook when missing. **P5 owns the optional flip of the shared key `profile.profileViewState`** (pre-assigned per review fix M5 — P4 does not touch it): the hand-off asks for `profile.profileViewState.isChatPaywalled` and, if needed for Enable unlimited to run on 26.28.0, `profile.profileViewState` itself to become optional for this owner.
- [ ] **Step 4:** `paywall.utils` (+ `startStoreActivity`, `startGlobalChatStore` and args; `ipu` was wrong in an earlier try), ViewBindings `binding.cascadeFragment/drawerProfileFragment/homeActivity`, ads (`persistentBannerContainer`, `chatInterstitialsCollector`; `interstitialEventOnInterstitialDismissed` is pin-only: two anchors or nothing).
- [ ] **Step 5: Feature granting:** `featureFlags.isEnabled` (+ `check`, `flag.getKey`), `usersession.feature.isGranted`, `taps.tap`/`taps.tapsInboxEntity`, MPU and tap "viewable" hooked getters (Wave 1 rule), `androidx.alertDialogBuilder.params` and `lib.androidx.alertDialogBuilder(.show)` — recipes in `unlimited.json` (review fix M7) (`AlertDialog$Builder` is missing by name on 26.28.0 per `split.md` 2: find with evidence or skip that part).
- [ ] **Step 6: Online indicator:** `presence.onlineIndicatorUtils` (+ method + arg), `presence.profileUtilsV2` (+ `onlineText` + arg); labels survive.
- [ ] **Step 7: Unlock Explorer:** `getShouldLockQuickbar` has no label anywhere on 26.28.0 → redesigned, list it; no code change.
- [ ] **Step 8: Package check** with every key of `unlimited.json` and P5's new keys. **Hand-off** `handoff-P5.json`.

Brings back: Feature granting, Online indicator; Enable unlimited on 26.28.0 via the gap-free header substitution (Step 1), provided the auth-header-interceptor and okhttp request-builder keys resolve. Not Unlock Explorer.

### P6: Chat terminal, Expiring media, Anti-block

Research: `core.md` 3.1 row 3 and 3.2, `split.md` 2 items 4–6 and 5.6.

- [ ] **Step 1: Server notifications** (`GrindrPlus.kt` `setupServerNotificationHook`): promote the `anchor.g3.serverNotification.typeValue/.refValue` recipes to the new field keys, point the getter recipes' `returnsField` at them; read with `GrindrValues.read`; the guard becomes the four direct keys plus `GrindrNames.firstResolved(getter, field) != null` for each pair.
- [ ] **Step 2: Anti-block:** delete-conversation plugin and inbox delete (`ig2`/`o9e` are leads), `block.individualUnblockViewModel(.unblock)` (renamed ViewModel; evidence or unresolved).
- [ ] **Step 3: Chat terminal:** `ChatMessage` → `lt6`, `MessageContent` → `v47` (leads, by label), the metadata class, `chat.messageHandler.sendMessage` + `metaData` arg by shape.
- [ ] **Step 4: Expiring media:** `chat.expiringVideoBody` (`y97` is a lead), image/video counters as hooked getters (Wave 1 rule), `chat.expiringImageBodyUiData(.hasViewsRemaining)`.
- [ ] **Step 5: Package check** with every key of `chat.json`, `antiblock.json` and P6's new keys. **Hand-off** `handoff-P6.json` (block alerts' database part is P8's).

Brings back: Anti Block, Chat terminal, Expiring media.

### P7: Grindr's okhttp (Assignments interceptor, SSL unpinning guard) — after P8, same agent

Research: `libraries.md` 1a and its Part 1 design.

- [ ] **Step 1: Classes** in `network.json`: each `lib.okhttp.*` class key by okhttp's own library text plus `{"not": {"inPackage": "<vendor package>"}}` for every vendor copy `scanner find` shows (AppLovin, mbridge, any other), chained where it helps (`{"hasFieldType": {"key": "lib.okhttp.certificatePinner"}}`-style links inside one copy). Accept a recipe only where it matches exactly one class on **both** bundles, giving `okhttp3.*` on 26.0.1 (lead's call C); otherwise a per-version pin with two anchors (`libraries.md` lists the 26.28.0 values and anchors). **No `{"namePrefix": …}` condition (lead's call C).**
- [ ] **Step 2: Members (lead's call C — the member rewrite is IN this round).** The member keys are **already registered in Task 1b** (review fix M13 — see the okhttp member table there), so they are not late keys. Resolve each on 26.28.0: a recipe where one match on both (by return/param shape against the resolved class keys), else a pin with two anchors. 26.0.1 baseline value = today's literal (each gets a 149389 baseline pin in the hand-off). Read field-or-method like `GrindrValues` where a member became a field. Kept names (`intercept`, `string`, `contentType`, `contentLength`, static `ResponseBody.create`) stay literals, no key. These keys also back P3's album-backup response code (M6) and P5's roles-gap header rewrite (`lib.okhttp.request.newBuilder`/`requestBuilder.header`/`.build`) — resolve those three especially, since Enable unlimited on 26.28.0 depends on them.
- [ ] **Step 3: `network.webSocketClientImpl`** (used by the interceptor; `f0z` is a lead) and what the interceptor needs of it. The other `network.webSocket*` and SafeDK keys belong to Keep Alive WebSocket, which is switched off in the mod: leave them.
- [ ] **Step 4: `SSLUnpinning.kt`:** wrap each of its three hooks in `Guard.step` so a missing class never stops start-up in debug builds. No keys (it runs before the table loads); on 26.28.0 only the system TrustManager part works.
- [ ] **Step 5:** If any member can't be settled with evidence, leave its key unresolved: Assignments interceptor then stays off on 26.28.0 (that is the correct outcome, not a failure).
- [ ] **Step 6: Package check** with every key of `network.json` and the `lib.okhttp.*` keys. **Hand-off** `handoff-P7.json`.

Brings back: Assignments interceptor (medium-low confidence).

### P8: Database (Grindr's bundled SQLite)

Research: `database.md` (all). Task 1a did the `text` kind; Task 1b did step 0 and `DatabaseEngine`.

**Interfaces — Consumes:** Task 1b `DatabaseEngine`, `K.DB_*`. **Produces:**
- `DatabaseHelper.Place { USER, CHATS, NOTES }`; `query/insert/update/delete/execute(..., place: Place = Place.USER)`; `notesTable(): String`; `tablesByFile(): Map<String, List<String>>` (`database.md` 4.5).
- Pure helpers in `core/db/` (no Android or Xposed types): `BundledSql` (SQL text plus ordered binds for insert/update/delete from `List<Pair<String, Any?>>`; identifier quoting; Boolean → 0/1), a column-type mapping (1 long, 2 double, 3 text, 4 blob, 5 null), and the `Place` → key mapping.

- [ ] **Step 1: Recipes** `database.json` exactly as `database.md` 4.3; the four text pins and their evidence go in the hand-off (`pins201109`, "to be checked by Nick"). No 149389 pins (not in 26.0.1).
- [ ] **Step 2: Bundled handle** per `database.md` 4.5: natives by exact name and types from the three `*Natives` key classes (Grindr's class loader); library-loaded check via `nativeThreadSafeMode()` and, if needed, running the `libraryLoader` class's static start-up once; refuse thread-safe mode 0; open flags 0x1 / 0x2, never create; busy timeout 3000; `MatrixCursor` results; insert/update/delete as SQL with `last_insert_rowid()` / `changes()`; insert returns -1 on error; statements and connection closed in `finally`, pointer zeroed first; one process-wide lock on this path only; the table-exists check before the first use of each file. **Opens only the three pinned files** `db.userFile`/`db.chatsFile`/`db.notesFile` (de-duplicated), never a name taken from `databaseList()` (review fix I7). **Never pass `null` to a native that takes a `String`** (sql or a bound text) — a JNI null crashes Grindr natively; bind nulls with `nativeBindNull`, and refuse a null sql (review fix M8a). **No Java file handle** (`RandomAccessFile` etc.) is ever opened on a bundled-path database file — closing any handle drops SQLite's locks (review fix M8b; the requery path's `isWalFile` stays as is on 26.0.1).
- [ ] **Step 3: Engine choice and main-thread rule:** `bundledNamesKnown` = all three `*Natives` keys resolved; `DatabaseEngine.choose` decides. A bundled call on the main thread **moves off the main thread or refuses** (the lock plus the 3000 ms busy wait can stall for seconds) — not merely a warning (review fix M8d).
- [ ] **Step 4: Callers** (`database.md` 4.6): `BlockAlerts` chats from `Place.CHATS`; `Client` notes via `notesTable()` and `Place.NOTES`; `commands/Database.kt` per file — `list_databases` may still print file names (no open), but `/lts`/`tablesByFile()` and `/lt` open only the pinned files, never every name from `databaseList()` (review fix I7); keep today's single-list output when there is one file, so 26.0.1 looks the same.
- [ ] **Step 5: Tests:** `BundledSqlTest.insertSqlAndBindOrder`, `.updateBindsValuesThenWhereArgs`, `.deleteWithoutWhere`, `.quotesIdentifiers`, `.booleanBindsAsLong`, `.columnTypesMapToReaders`, `.nullStringNeverReachesNative` (M8a); `DatabasePlaceTest.requeryIgnoresPlace`, `.bundledPlaceMapsToKey`, `.tablesByFileUsesOnlyPinnedFiles` (review fix I7).
- [ ] **Step 6: Package check** with the 8 `db.*` keys (26.0.1: all unresolved; 26.28.0: the four classes by recipe, the four texts by the proposed pins — Nick confirmed the four database names are set by hand per version, answer 1). **Hand-off** `handoff-P8.json`.

Brings back: block alerts' chat names and "blocked by me", block/unblock and notes copies (Profile command, Quick block, Favorites and blocks import), `/lts` and `/lt`. Not the favourite command's local copy.

---

## Wave 2

### Task I: Integration (helper, Opus 5.5 high)

**Files:** `tools/scanner/catalog/keys.json`, the area recipe files (merging hand-off `recipes`), `app/src/main/java/com/grindrplus/core/grindr/K.kt`, `tools/scanner/data/149389/{pins.json, fingerprints.json, report.md}`, `tools/scanner/data/201109/{pins.json, table.json, fingerprints.json, report.md}`, `app/src/main/resources/grindrplus/tables/149389.json`, plus the app files named in hand-off `edits`. (`app/src/main/resources/grindrplus/tables/201109.json` is written in Task F after the code review passes — review fix M9.)

**Interfaces — Consumes:** every `handoff-P*.json` (including their `recipes` and `fallbackAdds201109`), Task 1a/1b's registrations, Nick's answers (all given 2026-12-17; passed in by the lead). **Produces:** the merged shared files and a report.

- [ ] **Step 1: Catalog, recipes and K.** Apply each hand-off's `catalog.add/change/either/remove`, `k`, and merge each `recipes` entry into its named area file (review fix I2). Expected optional flips (so nobody is surprised): cascade keys, `browse.onProfileClickedLambda`, `cascade.cachedProfileSimpleName`, `store.upsellBottomBarView.show(.view)`, `profile.profileViewState.isChatPaywalled`, `update.appUpgradeManager(.showDeprecatedVersionDialog)`, the gone profile-detail / quick-block names (Nick's answer 3: run the parts that work, so the gone ones go optional), the hooked getters each package skipped. **Nick's answer 2:** there are **no readable→class kind changes** to apply (review fix I5 — only recipes changed; `readable` stays). **Roles group owner:** add `Enable unlimited` to the roles `either` group **iff** the roles-gap keys resolved on 26.28.0 — `http.authHeaderInterceptor.addHeaders`, `lib.okhttp.request.newBuilder`, `lib.okhttp.requestBuilder.header`, `.build` all have values (spec 2.9 / "For Nick: roles gap"); otherwise leave it `["core"]` and report that Enable unlimited stays off on 26.28.0. The shared `profile.profileViewState` optional flip comes from **P5 only** (review fix M5); if P4 also sent it, that is the "two packages asking for the same key" stop-and-report. A remove of a key still used in code (grep `K.<NAME>`): stop and report.
- [ ] **Step 2: Edits.** Apply each `edits` entry (exact find/replace; a find that doesn't match exactly once: stop and report). Includes P5's edit to `Interceptor.kt` for the roles-gap flag (P1's file).
- [ ] **Step 3: Pins.** `149389/pins.json` += every `pins149389` (`"by": "baseline"`). `201109/pins.json` += every `pins201109`. A pin whose reason doesn't give two pieces of evidence: leave it out and report it.
- [ ] **Step 4: 26.0.1 table.** Rebuild `149389.json` with a scratch script from the catalog and 149389 pins: every pinned key `resolved`/`manual`; every optional key with no 149389 pin `unresolved`/`manual`/`""` with note "Not in this Grindr version"; `features` by `Features.of` (the single reference — review fix M1; do not hand-roll a third copy of the either rule); `revision` 3; `schema` 2 only if the table has a `text` entry or an `either` group listing a non-first member (it won't for 149389 — must stay 1; review fix I6 + re-check), else 1; `scanner` stays `"baseline"`. Check with a script: for each owner present before, the new `features` = old keys + new keys only; `features.core` = today's list. **Confirm and report that no baked or published 149389 table has `revision` ≥ 3 already** (review fix M10 — `NameTableLoader.choose` takes the higher revision, and the new 149389 table needs this round's new keys).
- [ ] **Step 5: 26.0.1 scans.** No pins: every key with a recipe = its 149389 pin, and keys not in 26.0.1 unresolved (`BaselineRecipesTest`'s rule). With pins: entry values = `149389.json`, **and the `features` the scan writes are byte-identical to the rebuilt `149389.json`** (review fix M1 — `Features.of` is the one reference, so Step 4 and the scan must agree). Write `fingerprints.json` and `report.md` to `tools/scanner/data/149389/`.
- [ ] **Step 6: 26.28.0 scan — committed table built WITHOUT `--previous` (review fix I1).** `--pins tools/scanner/data/201109/pins.json` (no `--previous`), so no similarity look-alike enters the committed `table.json`. Compare with the union of every `expected201109` (keys in no hand-off keep their value from before this round). Then run once more **with** `--previous tools/scanner/data/149389` into a scratch folder and list every entry that is `resolved`/`fingerprint` there: each must be backed by a hand-off's `fallbackAdds201109` **and** written evidence, or **stop and report** — never accept a similarity hit into anything that ships. Write `table.json`, `fingerprints.json`, `report.md` (from the no-`--previous` run) to `tools/scanner/data/201109/`.
- [ ] **Step 7: Literal-to-key check** (26.0.1 zero change): a scratch script walks `git diff <Task 1b commit>..HEAD` plus the working tree for the wave-1 app files and pairs each removed Grindr or library literal with the `K` key that replaced it in the same hunk; every pair must satisfy `149389 pin == literal`. Mismatches: report as exact edits for a fix helper (don't guess).
- [ ] **Step 8: Prepare (do not yet write) `tables/201109.json`.** Confirm the gate: (a) every `features.core` key resolved; (b) no phone-SQLite path in the tree — grep finds **no** `FrameworkHandle` **and no** `android.database.sqlite.SQLiteDatabase` in `DatabaseHelper.kt` or `core/db/**` (review fix M8e); (c) the lead passed Nick's END confirmation of the hand-set names (Nick's answer 6). Pins Nick did not confirm are removed from `201109/pins.json` (moved to a scratch list in the report) and Step 6 is rerun; confirmed pins get `"by": "Nick"`. **The file itself is written after Task F's code review passes (review fix M9), not here** — Task I only records that the gate (a)–(c) holds (or what is missing). A schema-2 table is stamped `"schema": 2` (I6); the release rule stands: no 201109 table is published to the Grindr server until Nick confirms (and never while a pre-round build without the step-0 fix could install it).
- [ ] **Step 9: Report** to the lead: counts (by recipe / set by hand / not found / changed) for 26.28.0, the features that run and the ones switched off (from `report.md`), whether the roles gap was closed (roles-gap keys resolved?), every pin by "lead (to be checked by Nick)" still open, every edit applied, the M10 revision check.

Tests: none new (Task F runs everything). **Lead after Task I:** compile check, then commit by path (not `tables/201109.json` — that waits for Task F).

---

## Wave 3

### Task F: Final checks and review

- [ ] **Step 1 (lead): Build** `assembleDebug :tools:scanner:installDist :tools:bundler:installDist` → `BUILD SUCCESSFUL`.
- [ ] **Step 2 (lead): All tests once:** `testDebugUnitTest :tools:common:test :tools:scanner:test :tools:bundler:test` with both bundles present (so `BaselineRecipesTest` and `SecondSampleTest` run). Fix failures (fix helper), then rerun only the failed classes.
- [ ] **Step 3 (helper, commands only, Sonnet 5.5 medium): Scans** with the freshly built CLI, into `C:/Users/nbetc/AppData/Local/Temp/d2628/F/` (cap concurrent scans at ~3 — Nick's answer 5):
  - 26.0.1 without pins: every key with a recipe = its `149389/pins.json` value; keys not in 26.0.1 unresolved.
  - 26.0.1 with pins: every entry's value = `app/src/main/resources/grindrplus/tables/149389.json`.
  - 26.28.0 with pins and **no `--previous`** (review fix I1): `table.json` byte-identical to `tools/scanner/data/201109/table.json`; run twice, byte-identical outputs.
  - Report pass/fail per check and the 26.28.0 counts. No fixes.
- [ ] **Step 4: Reviews** (two fresh reviewers, Opus 5.5 xhigh, in parallel):
  - **Names reviewer:** every 26.28.0 value new or changed this round, against its evidence (recipe uniqueness on both bundles, every pin's two anchors); every recipe change still gives the 26.0.1 pin; no redesigned part brought back by a look-alike; **every `via: fingerprint` value in the `--previous` scratch scan** (review fix I1). Uses the scanner CLI (read-only scratch output).
  - **Code reviewer:** the whole diff against the Review Focus list; every new path runs only where a 26.0.1 name is missing; database thread/lock/close rules **and the pinned-files-only rule (I7)**; the roles-gap header rewrite mutates no shared field; nothing before the attach hook can throw (`XposedLoader`, I3); schema-2 fail-closed (I6); no Grindr code or text in the repo; plain wording.
- [ ] **Step 5: One fix pass** (fix helpers, Opus 5.5 **medium** — Nick's answer 5 overrides the standing xhigh note; review fix M11), each fix test-first where a test can show it; rerun only the affected tests and scans.
- [ ] **Step 6 (lead): Write the 26.28.0 built-in table now that the code review passed (review fix M9).** If Task I's gate (a)–(c) held, copy `tools/scanner/data/201109/table.json` to `app/src/main/resources/grindrplus/tables/201109.json` (revision 1; `schema` 2 if it uses this round's new features — I6). Then run the scan workflow's core check (the `missing_core` jq from `.github/workflows/grindr-scan.yml`) on it: must be empty. If the gate did not hold, do not write it and report what is missing. **Never publish it to the Grindr server until Nick confirms** (release rule, review fix I6).
- [ ] **Step 7 (lead): Commit** by path. No push (Nick's standing rule; a push needs his explicit OK).
- [ ] **Step 8: Phone checks for Nick** (manual, on 26.28.0 with the built-in table; nothing here is automated):
  - The mod starts (no "not supported" dialog); the status dialog lists the switched-off features expected from the report.
  - Log in, receive a notification (the skipped signature-spoof hooks).
  - `/lts` lists the tables of three files; `/lt blocks` works; block someone with Quick block or the profile command, then `/lt blocks` shows the row; Grindr still opens chats afterwards.
  - Block alerts shows names; albums open; saved phrases add/delete; location spoofing.
  - On 26.0.1: a quick pass of the same list shows no change.

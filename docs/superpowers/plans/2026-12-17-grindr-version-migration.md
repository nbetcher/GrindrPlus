# Grindr Version Migration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One GrindrPlus build that runs on every Grindr release that has an approved name table, plus the scanner that makes those tables, the bundle tool that fetches, checks and stores Grindr on Nick's server, the manager changes that install from that server, and the GitHub automation that ties it together.

**Architecture:** Every Grindr-specific name becomes a key, looked up in a per-version JSON table read once at launch. Two new JVM command-line modules (`tools/scanner`, `tools/bundler`) share a small library (`tools/common`) that the app also uses for APK facts. Recipes are JSON data files, so three agents can write recipes at once against one prebuilt scanner. The manager downloads verified bundle zips (APKs plus the approved table) over HTTPS and bakes the table into the patched app.

**Tech Stack:** Kotlin 2.0.0, AGP 8.10.1, JDK 17; dexlib2 + smali (`com.android.tools.smali:smali-dexlib2` / `:smali`, newest 3.0.x, pinned in `libs.versions.toml`); apksig (`com.android.tools.build:apksig:8.10.1` for the tools; the app keeps the copy inside `app/libs/lspatch.jar`); ARSCLib 1.3.5 (already used); sshj (`com.hierynomus:sshj`, newest release, pinned); BouncyCastle `bcpkix-jdk18on` 1.80 (test certificates only); org.json (tools only); OkHttp 4.12 (app, already used); apkeep (external binary); GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-17-grindr-version-migration-design.md`

## Global Constraints

- Grindr package `com.grindrapp.android`; official signing certificate SHA-1 `823f5a17c33b16b4775480b31607e7df35d67af8`.
- Reference bundle (26.0.1 / 149389): `F:\Dev\GrindrPlus\com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_6fdec45ac310df6a13d0957e00497841_apkmirror.com.apkm`. Local only, git-ignored, never committed or uploaded. Tests that need it read env `GRINDR_REF_BUNDLE` (default: that path) and skip themselves (JUnit `Assume.assumeTrue`) when the file is absent.
- Second sample (26.28.0): `D:\Nearby Sharing\Grindr_26.28.0.aspk`.
- Unsure means unresolved: no guessed names; ties are unresolved, never broken by order.
- Same inputs give byte-identical outputs: canonical JSON everywhere (keys sorted, 2-space indent, `\n` line ends, trailing newline, no timestamps, no absolute paths).
- Nothing Grindr-related in public places: no commits, no workflow artifacts, no log lines with file contents. Secrets only in GitHub Actions secrets, never echoed.
- Server: CI uploads over SFTP with key auth; the phone downloads over HTTPS with basic auth, normal certificate checks, no hostname-verifier or trust overrides. Only `published/` is served over HTTPS; `staging/` never is.
- Server address and credentials on the phone live only in manager-private storage, never in the settings file shared with Grindr (`Config`).
- A version becomes visible to the phone only when its zip (with the approved table inside) is in `published/` and listed in `published/index.json`. Nothing auto-merges.
- Mod launch cost: read one small JSON once.
- Plain, non-technical wording in anything shown to Nick (dialogs, toasts, report summaries, PR text).
- Supported Grindr versions = tables present. `TARGET_GRINDR_VERSION_*` goes away.
- **Tests (owner's standing rule):** every task writes its tests while building, but no task runs tests. Every "run the test" step of the normal TDD loop is moved to Task L4, which runs everything once and then reruns only failures. The only things run during the build are: the lead's compile check after each wave, and the recipe tasks running the prebuilt scanner CLI.
- **Gradle:** only the lead runs Gradle (parallel Gradle runs in one checkout fight over the build folders). Command on Nick's PC (Git Bash): `JAVA_HOME="C:\\Program Files\\Android\\Android Studio\\jbr" PATH="${PATH//\"/}" ./gradlew --no-daemon "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" <tasks>`.
- **Git:** subagents never run git commands that write. The lead commits each wave by path (`git add -- <paths> && git commit -m "<msg>" -- <paths>`). Commit messages carry no AI attribution lines. Nothing is pushed without Nick's explicit approval.
- **Subagents:** at most 5 at a time. A task edits only the files it lists; a change needed in another task's file goes into the task's report as an exact edit, and the lead applies it between waves. Each helper runs on the model and reasoning level in the "Models and reasoning" table below; set both explicitly on every launch (Agent tool `model` + `effort`).

## Shared formats (every task uses these exactly)

**Name table** — built-in copies at `app/src/main/resources/grindrplus/tables/<versionCode>.json` (Java resources, so they ship in the mod APK but not as Grindr-visible assets); inside a published zip as `name-table.json`; baked into a patched `base.apk` as `assets/grindrplus/name-table.json`.
```json
{
  "entries": {
    "albums.service": { "kind": "class", "status": "resolved", "value": "tk.a", "via": "manual" },
    "ctor.distanceUiState.hidePreciseDistance": { "kind": "arg", "status": "resolved", "value": "4", "via": "recipe" },
    "albums.album.expiresAt": { "kind": "field", "note": "Recipe matched 2 fields", "status": "unresolved", "value": "", "via": "recipe" }
  },
  "features": { "Unlimited albums": ["albums.service"], "core": ["retrofit.result.success"] },
  "grindr": { "certSha1": "823f5a17c33b16b4775480b31607e7df35d67af8", "versionCode": 149389, "versionName": "26.0.1" },
  "revision": 1,
  "scanner": "0.1.0",
  "schema": 1
}
```
`kind` ∈ `class|method|field|arg|readable`; `value` is a string (arg indexes as decimal strings; dotted class names with `$` for inner classes); `status` ∈ `resolved|unresolved|changed`; `via` ∈ `recipe|fingerprint|manual`; non-resolved entries have `"value": ""` and a plain-language `note`. `features` maps each owner (a `Hook.hookName`, or `"core"`) to its keys, copied from the catalog. If any `core` key is not resolved, the version counts as unsupported.

**Key catalog** — `tools/scanner/catalog/keys.json`: `{ "schema": 1, "keys": [ { "key": "albums.service", "kind": "class", "owners": ["Unlimited albums"], "hint": "search for 'v1/albums/red-dot'" } ] }`, sorted by `key`. Key naming: `<area>.<thing>[.<member>]`, lowerCamel segments (`albums.service`, `albums.service.getAlbum`, `albums.album.viewableUntil`, `featureFlags.isEnabled`, `ctor.distanceUiState.hidePreciseDistance`, `retrofit.result.success`). Kind `readable` = a readable `com.grindrapp.android…` class name expected to stay identical (the scanner only checks it still exists).

**Pins** — `tools/scanner/data/<versionCode>/pins.json`: `{ "schema": 1, "pins": [ { "by": "baseline", "key": "...", "reason": "...", "value": "..." } ] }`. Next to it the scanner's `fingerprints.json` and `report.md` for that version.

**Recipes** — `tools/scanner/recipes/*.json`: `{ "schema": 1, "recipes": [ { "key": "...", "kind": "class|method|field|arg", "owner": "<class key, for method/field/arg>", "method": "<method key, or \"<init>\", for arg>", "where": [ <conditions, all must hold> ] } ] }`. A condition is an object with exactly one field:
`{"string": s}`, `{"stringPrefix": s}`, `{"name": exact}`, `{"inPackage": p}`, `{"extends": T}`, `{"implements": T}`, `{"hasFieldType": T}`, `{"hasMethod": {"returns": T, "params": [T]}}`, `{"returns": T}`, `{"params": [T]}`, `{"paramCount": n}`, `{"annotation": {"type": T, "value": s}}`, `{"calls": methodKey}`, `{"toStringLabel": "viewableUntil="}`, `{"type": T}`, `{"storedToField": fieldKey}`, `{"not": condition}`, and (added in Task S3) `{"storedFromParam": {"index": n, "params": [T]}}`, `{"storedByConstructor": true}`, `{"returnsField": fieldKey}`, `{"readsField": fieldKey}`, `{"position": n}`, `{"paramName": "x"}`, `{"hasMethodAnnotation": {"type": T, "value": s}}`. `tools/scanner/src/main/kotlin/com/grindrplus/tools/scanner/recipe/Conditions.kt` is the full reference.
`T` is a Java type name (`java.lang.String`, `boolean`, `java.util.List`) or `{"key": "<class key>"}`. Class recipes test classes; method/field recipes test members of the class resolved for `owner`; arg recipes test parameter positions of `method` (`type` = the parameter's type, `storedToField` = the constructor stores it into that field).

**Bundle zip** — `grindr-<versionCode>.zip`: flat `.apk` files named `base.apk` and `split_<split name>.apk` (e.g. `split_config.arm64_v8a.apk`), plus `bundle-note.json` `{ "files": [ { "name", "sha256" } ], "schema": 1, "tableRevision": 0, "versionCode", "versionName" }`. After publishing it also holds `name-table.json`, listed in `files`, with `tableRevision` set. Entries sorted by name, fixed entry time 1980-01-01.

**Server layout** (under the folder in secret `GRINDR_SFTP_ROOT`): `staging/grindr-<code>.zip`; `published/grindr-<code>.zip`; `published/index.json` = `{ "schema": 1, "versions": [ { "file", "sha256", "size", "tableRevision", "versionCode", "versionName" } ] }`, sorted by `versionCode`. The phone's server address points at the `published/` folder.

## Review Focus

1. Under LSPatch the mod's class loader may not serve Java resources → the built-in table must still be found by opening the mod's own APK file. Test: T1 `NameTableLoaderTest.builtInFallsBackToModuleApk`.
2. One hook's key is unresolved → only that hook is off, the rest runs, the status dialog names it; a `core` key unresolved → the whole mod is off with the plain "not supported yet" message, no crash. Tests: T1 `HookGateTest.unresolvedKeySwitchesOffOnlyThatOwner`, `HookGateTest.missingCoreKeyMeansUnsupported`.
3. A server bundle that was altered or mixed up (checksum, foreign signer, table for another version, missing table) → the manager refuses before patching. Tests: M1 `BundleVerifierTest.*`.
4. A corrected table merged without raising its revision, or a publish that dies halfway → the server never lists a half-uploaded zip and refuses the same revision with different content. Tests: B2 `PublishTest.failedUploadLeavesIndexUnchanged`, `PublishTest.sameRevisionDifferentTableIsRefused`.
5. A phone whose processor or screen density has no exact split in the bundle → nearest larger density is used; no processor match stops with a plain message instead of a failed install. Tests: M2 `SplitSelectorTest.nearestLargerDensity`, `SplitSelectorTest.noMatchingAbiIsRefused`.

---

## Execution waves

| Wave | Tasks (run in parallel) | Needs |
|---|---|---|
| 0 | L0 (lead) | — |
| 1 | T1, T2, S1, B1, M1 | L0 |
| 2 | C1, C2, C3, S2, B2 | T1 + T2 (C1–C3), S1 (S2), B1 (B2) |
| 3 | R1, R2, R3, M2, W1 | S2 + T2 (R1–R3), T1 + M1 (M2), CLIs of S1/B1/B2 (W1) |
| 4 | L4 (lead) | everything |

### Models and reasoning

Four levels, lowest first: **Sonnet 5.5 at high** (the floor: mechanical work against an exact list), **Opus 5.5 at medium** (the default: building to a clear interface), **Opus 5.5 at high** (accuracy-critical or exploratory work), **Opus 5.5 at xhigh** (reviewers, fixers and the hardest logic). Nothing runs below Sonnet 5.5 at high.

| Task | Model | Reasoning | Why this level |
|---|---|---|---|
| L0, L4 | this session (lead) | — | — |
| T1 Name tables at runtime | Opus 5.5 | medium | Clear interfaces, small files |
| T2 Key catalog and 26.0.1 table | Opus 5.5 | high | One missed or misread name breaks a hook; every later task trusts this list |
| S1 Scanner core | Opus 5.5 | medium | Reading DEX into a fixed model |
| B1 Bundler sources and checks | Opus 5.5 | medium | Fixed checks and messages |
| M1 Manager server and bundle check | Opus 5.5 | medium | Fixed checks; the tests pin the refusals |
| C1, C2, C3 Hooks use keys | Sonnet 5.5 | high | Swap each literal for its key from T2's list; the zero-change check in L4 catches slips |
| S2 Recipe engine and fingerprints | Opus 5.5 | xhigh | The hardest logic: matching, margins, cross-checks, determinism |
| B2 Staging and publishing | Opus 5.5 | high | Half-finished uploads and revision rules must never show up on the phone |
| R1, R2, R3 Recipes | Opus 5.5 | high | Exploring Grindr's code to find stable anchors |
| M2 Install and clone flow | Opus 5.5 | medium | Wiring steps into an existing flow |
| W1 GitHub automation and server guide | Opus 5.5 | medium | Secrets must never leak; steps are spelled out |
| Per-task reviewer (optional, after a wave) | Opus 5.5 | xhigh | Review |
| Whole-branch reviewer (L4) | Opus 5.5 | xhigh | Review |
| Any fix helper | Opus 5.5 | xhigh | Fixes |

A helper that reports it is stuck is relaunched one level up (Sonnet high → Opus medium → Opus high → Opus xhigh), never down.

Between waves the lead: applies edits reported by the tasks, runs the compile check (`… assembleDebug :tools:common:compileTestKotlin :tools:scanner:compileTestKotlin :tools:bundler:compileTestKotlin`, no tests), fixes compile errors, and commits the wave by path. A task's subagent gets: the Global Constraints, Shared formats, its own task text, and the spec path.

---

## Wave 0

### Task L0 (lead): Scaffolding and the shared library

**Files:**
- Modify: `settings.gradle` (add `include(":tools:common")`, `include(":tools:scanner")`, `include(":tools:bundler")`), `gradle/libs.versions.toml` (plugin `kotlinJvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }`; libraries `dexlib2`, `smali`, `apksig`, `sshj`, `json`, `junit`, `bcpkix`), root `build.gradle.kts` (`alias(libs.plugins.kotlinJvm) apply false`), `app/build.gradle.kts` (`implementation(project(":tools:common")) { exclude(group = "com.android.tools.build", module = "apksig") }`; `testImplementation(testFixtures(project(":tools:common")))`).
- Create: `tools/common/build.gradle.kts` (kotlin-jvm + `java-test-fixtures`; JVM toolchain 17; deps: `apksig`, `arsclib`; test fixtures: `bcpkix`, `junit`), `tools/scanner/build.gradle.kts` and `tools/bundler/build.gradle.kts` (kotlin-jvm + `application`, `mainClass` = `com.grindrplus.tools.scanner.MainKt` / `com.grindrplus.tools.bundler.MainKt`, `implementation(project(":tools:common"))`, `json`; scanner adds `dexlib2`, `testImplementation(smali)`; bundler adds `sshj`; both `testImplementation(testFixtures(project(":tools:common")))`), empty folders `tools/scanner/{catalog,recipes,data}/` (with `.gitkeep`).
- Create: `tools/common/src/main/kotlin/com/grindrplus/tools/common/{Grindr.kt, BundleFile.kt, ApkFacts.kt, CanonicalJson.kt, BundleRejected.kt}`, `tools/common/src/testFixtures/kotlin/com/grindrplus/tools/common/TestApks.kt`
- Test: `tools/common/src/test/kotlin/com/grindrplus/tools/common/{BundleFileTest.kt, CanonicalJsonTest.kt, ApkFactsTest.kt}`

**Interfaces — Produces:**
- `object Grindr { const val PACKAGE = "com.grindrapp.android"; const val CERT_SHA1 = "823f5a17c33b16b4775480b31607e7df35d67af8" }`
- `class BundleRejected(message: String) : Exception(message)` — message is plain language, shown to Nick as is.
- `class BundleFile(val apks: List<File>)` (sorted by file name) with `companion fun open(path: File, workDir: File): BundleFile` — accepts `.zip/.apkm/.aspk/.xapk/.apks` (extracts every top-level `.apk` entry into `workDir`; other entries ignored) or a bare `.apk` (used as is); `fun base(): File` = the APK whose manifest has no `split` attribute (exactly one, else `BundleRejected("This bundle has no main APK")` / `"…more than one main APK"`).
- `data class ApkFacts(val packageName: String, val versionName: String, val versionCode: Long, val split: String?, val certSha1s: Set<String>)` with `companion fun of(apk: File): ApkFacts` (manifest through ARSCLib; signers through apksig `ApkVerifier`, lowercase hex SHA-1 of each signer certificate; an unsigned or broken signature gives an empty set).
- `object CanonicalJson { fun write(value: Any?): String }` — accepts `Map<String, *>`, `List<*>`, `String`, `Number`, `Boolean`, `null`; no org.json dependency (the app uses this module too).
- Test fixture `object TestApks { fun build(dir: File, name: String, packageName: String = Grindr.PACKAGE, versionName: String = "26.0.1", versionCode: Long = 149389, split: String? = null, key: TestKey = TestKey.A, extraAssets: Map<String, ByteArray> = emptyMap(), dexFiles: List<ByteArray> = emptyList()): File; fun sha1(key: TestKey): String }`, `enum class TestKey { A, B }` — APK with an ARSCLib-written manifest, signed with apksig using a fixed RSA key and self-signed certificate per `TestKey` (generated with BouncyCastle from a fixed seed, so the SHA-1 is stable).

- [ ] **Step 1: Commit the waiting signing setup on its own:** `git add -- .gitignore app/build.gradle.kts tools/build-release.ps1 tools/build-release.sh tools/build-release-gui.ps1 && git commit -m "Release signing: password window and build scripts" -- .gitignore app/build.gradle.kts tools/build-release.ps1 tools/build-release.sh tools/build-release-gui.ps1`
- [ ] **Step 2: Write tests:**
  - `BundleFileTest.opensBundleAndFindsBase` — zip of `TestApks` `base.apk` + `split_config.arm64_v8a.apk` (split `config.arm64_v8a`) + `icon.png` → `apks.map { it.name } == listOf("base.apk", "split_config.arm64_v8a.apk")`, `base().name == "base.apk"`.
  - `BundleFileTest.baseFoundByManifestNotName` — XAPK-style names `com.grindrapp.android.apk` + `config.arm64_v8a.apk` → `base().name == "com.grindrapp.android.apk"`.
  - `CanonicalJsonTest.sortsKeysAndEndsWithNewline` — `write(mapOf("b" to 1, "a" to listOf(true))) == "{\n  \"a\": [\n    true\n  ],\n  \"b\": 1\n}\n"`.
  - `CanonicalJsonTest.escapesStrings` — `write("a\"b\n") == "\"a\\\"b\\n\"\n"`.
  - `ApkFactsTest.readsManifestAndSigner` — `TestApks.build(..., versionCode = 7, split = "config.xhdpi", key = TestKey.B)` → `versionCode == 7L`, `split == "config.xhdpi"`, `certSha1s == setOf(TestApks.sha1(TestKey.B))`.
- [ ] **Step 3: Implement** the files above.
- [ ] **Step 4: Compile check** (no tests) and commit: `git commit -m "Add scanner, bundler and shared tool library scaffolding"` with paths `settings.gradle gradle/libs.versions.toml build.gradle.kts app/build.gradle.kts tools/common tools/scanner tools/bundler`.

---

## Wave 1

### Task T1: Name tables at runtime

**Files:**
- Create: `app/src/main/java/com/grindrplus/core/grindr/{NameTable.kt, GrindrNames.kt, NameTableLoader.kt, HookGate.kt}`
- Modify: `app/src/main/java/com/grindrplus/GrindrPlus.kt` (replace `checkVersionCodes` and every `BuildConfig.TARGET_GRINDR_*` use with table loading; reword the mismatch dialog), `utils/HookManager.kt` (skip switched-off hooks), `hooks/StatusDialog.kt` (list switched-off features), `XposedLoader.kt` (also implement `IXposedHookZygoteInit`, keep `startupParam.modulePath`, pass it to `GrindrPlus.init` as `moduleApk: File?`), `app/build.gradle.kts` (remove `grindrVersionName`, `grindrVersionCode` and both `TARGET_GRINDR_VERSION_*` `buildConfigField`s; `versionCode = 510`; `versionName = "5.1.0_$gitCommitHash"`).
- Test: `app/src/test/java/com/grindrplus/core/grindr/{NameTableTest.kt, NameTableLoaderTest.kt, HookGateTest.kt, GrindrNamesTest.kt}`

**Interfaces — Produces:**
- `data class NameEntry(val kind: String, val value: String, val status: String, val via: String, val note: String = "")`
- `class NameTable(val versionName: String, val versionCode: Long, val certSha1: String, val revision: Int, val entries: Map<String, NameEntry>, val features: Map<String, List<String>>)` with `fun isResolved(key: String): Boolean`, `fun missingFor(owner: String): List<String>` (the owner's keys that are not `resolved`, sorted; an owner absent from `features` has none), `companion fun parse(json: String): NameTable` (uses Android's `org.json`; throws `IllegalArgumentException` when `schema != 1` or a field is missing).
- `class MissingGrindrName(val key: String) : IllegalStateException("No Grindr name for $key on this version")`
- `object GrindrNames { fun install(table: NameTable); val table: NameTable?; fun name(key: String): String; fun arg(key: String): Int; fun has(key: String): Boolean }` — `name`/`arg` throw `MissingGrindrName` when no table, key absent, or not `resolved`.
- `object NameTableLoader { const val BAKED_ASSET = "grindrplus/name-table.json"; const val BUILT_IN_DIR = "grindrplus/tables/"; fun builtInJson(versionCode: Long, loader: ClassLoader, moduleApk: File?): String?; fun builtIn(versionCode: Long, loader: ClassLoader, moduleApk: File?): NameTable?; fun baked(assets: android.content.res.AssetManager): NameTable?; fun choose(baked: NameTable?, builtIn: NameTable?, versionCode: Long): NameTable? }` — `builtInJson` tries `loader.getResourceAsStream("$BUILT_IN_DIR$versionCode.json")`, then the same entry inside `moduleApk` as a zip; `builtIn` parses it; `choose` drops tables whose `versionCode` differs, returns the higher `revision`, built-in on a tie; unreadable or invalid tables count as absent (logged).
- `object HookGate { fun canRun(table: NameTable, owner: String): Boolean; fun coreReady(table: NameTable): Boolean }` (`coreReady` = `missingFor("core").isEmpty()`).

- [ ] **Step 1: Write tests:**
  - `NameTableTest.parsesSchemaOne` (the table example from Shared formats → `entries["albums.service"]!!.value == "tk.a"`, `revision == 1`), `rejectsOtherSchema` (`schema: 2` → `IllegalArgumentException`), `unresolvedKeyIsNotResolved`.
  - `NameTableLoaderTest.choosePrefersHigherRevision` (baked rev 2, built-in rev 1, same code → baked), `chooseDropsOtherVersion` (baked for 1, built-in for 2, running 2 → built-in), `tieGoesToBuiltIn`, `builtInFallsBackToModuleApk` (class loader with no resources + temp zip holding `grindrplus/tables/149389.json` → table found).
  - `HookGateTest.unresolvedKeySwitchesOffOnlyThatOwner` (features `{"A":["k1"],"B":["k2"]}`, k1 unresolved → `canRun(A) == false`, `canRun(B) == true`, `missingFor("A") == listOf("k1")`), `missingCoreKeyMeansUnsupported` (`core: ["k3"]`, k3 `changed` → `coreReady == false`).
  - `GrindrNamesTest.missingKeyThrows` (`assertThrows(MissingGrindrName::class.java) { GrindrNames.name("nope") }`), `argParsesIndex` (`"4"` → `4`).
- [ ] **Step 2: Implement** the four files.
- [ ] **Step 3: Wire up.** `GrindrPlus.init` (after `Application.attach`): running code = `packageManager.getPackageInfo(packageName, 0).longVersionCode`; `table = choose(baked(application.assets), builtIn(code, GrindrPlus::class.java.classLoader!!, moduleApk), code)`. No table, or `!coreReady` → `shouldShowVersionMismatchDialog = true`, dialog text: "This Grindr version (NAME, CODE) isn't supported yet, so GrindrPlus is off. Install a supported version from the GrindrPlus app." and stop as today. Otherwise `GrindrNames.install(table)` before any hook registers. In `HookManager.registerHooks`, before `hook.init()`: `if (!HookGate.canRun(table, hook.hookName))` → `Logger.i("Switched off on this Grindr version: ${hook.hookName} (missing ${missing.joinToString()})")` and skip. `StatusDialog` adds a section "Switched off on this Grindr version:" with one line per owner and its missing keys, and a line "Name table: revision N".
- [ ] **Step 4: Report** the final signatures and every file you changed to the lead.

### Task T2: Key catalog, 26.0.1 table and key constants

**Files:**
- Create: `tools/scanner/catalog/keys.json`, `tools/scanner/data/149389/pins.json`, `app/src/main/resources/grindrplus/tables/149389.json`, `app/src/main/java/com/grindrplus/core/grindr/K.kt`
- Test: `app/src/test/java/com/grindrplus/core/grindr/CatalogConsistencyTest.kt`
- Read only: every `.kt` under `app/src/main/java/com/grindrplus/`.

**Interfaces — Produces:** `object K { const val ALBUMS_SERVICE = "albums.service" … }` — one `const val` per catalog key; the constant name is the key upper-snake-cased (`.` → `_`, camel humps → `_`). Plus the key list grouped by source file (report), which drives C1–C3 and R1–R3.

- [ ] **Step 1: Inventory** every Grindr-specific literal in the mod: obfuscated classes (about 40, including inner names under readable packages like `com.grindrapp.android.ui.browse.v$j`), readable `com.grindrapp.android.*` classes (about 86, kind `readable`), member names passed to `hook`, `callMethod`, `callStaticMethod`, `getObjectField`, `setObjectField`, `findField`, `findMethod*` (about 33), positional indexes in `setArg(n)` / `arg(n)` / `args[n]` on Grindr methods (56), and the Grindr-side names in `RetrofitUtils`, `persistence/mappers/*`, `core/http/Interceptor.kt`, `ui/Utils.kt` and `GrindrPlus.kt`. Leave out third-party library names (`com.google.*`, `com.facebook.*`, `okhttp3.*`, `androidx.*`, `kotlin*`) unless Grindr's own obfuscated member of such a class (e.g. the AlertController field `"P"`). Leave `SignatureSpoofer`'s `"ly.img.android.c"` / `"d"` as literals (they run before the table loads); list them in the report.
- [ ] **Step 2: Write** `keys.json` (owners = the `hookName` of each hook using the key, or `"core"` for `GrindrPlus.kt`, `core/**`, `utils/**`, `persistence/**`, `ui/**`, `commands/**`, `tasks/**`; `hint` = the nearest `// search for` comment verbatim, else `""`), `pins.json` (every key with today's literal, `reason: "26.0.1 baseline from code"`, `by: "baseline"`), `149389.json` (`revision: 1`, `scanner: "baseline"`, every entry `resolved` / `manual`, `features` from owners), `K.kt`. All JSON canonical (Shared formats).
- [ ] **Step 3: Write `CatalogConsistencyTest`:** `everyConstantIsInCatalog` (reflect `K`'s fields; catalog read from `../tools/scanner/catalog/keys.json`, relative to the `app` module dir), `tableCoversEveryCatalogKey` (resource `grindrplus/tables/149389.json` keys == catalog keys), `everyBaselineEntryResolved`, `pinsMatchTable` (each pin value == table value).
- [ ] **Step 4: Report** to the lead: the key list grouped by source file, and anything you could not classify.

### Task S1: Scanner core (DEX index, files, command line)

**Files:**
- Create: `tools/scanner/src/main/kotlin/com/grindrplus/tools/scanner/{Main.kt, Scan.kt (stub, owned by S2 from wave 2), dex/Model.kt, dex/DexIndex.kt, io/Catalog.kt, io/Pins.kt, io/TableWriter.kt}`
- Test: `tools/scanner/src/test/kotlin/com/grindrplus/tools/scanner/{TestDex.kt, DexIndexTest.kt, TableWriterTest.kt, CatalogTest.kt}`

**Interfaces — Consumes:** L0 `BundleFile`, `ApkFacts`, `CanonicalJson`. **Produces:**
- Model: `data class ClassInfo(val name: String, val superName: String?, val interfaces: List<String>, val fields: List<FieldInfo>, val methods: List<MethodInfo>, val strings: Set<String>, val annotations: List<AnnotationInfo>)` (dotted names, `$` for inner); `data class FieldInfo(val name: String, val type: String)`; `data class MethodInfo(val name: String, val params: List<String>, val returns: String, val strings: Set<String>, val annotations: List<AnnotationInfo>, val invokes: Set<String> /* "owner#name(params)returns" */, val paramStores: Map<Int, String> /* constructor param index → field it is stored into */)`; `data class AnnotationInfo(val type: String, val value: String?)`; `fun ClassInfo.toStringLabels(): Map<String, String>` (`"label="` string in `toString()` → the field appended right after it).
- `class DexIndex(dexFiles: List<ByteArray>) { val classes: List<ClassInfo> /* sorted by name */; fun byName(name: String): ClassInfo?; companion fun fromBundle(b: BundleFile): DexIndex /* every classes*.dex of base() */ }`. Type names in the model are Java style (`java.lang.String`, `int`, `byte[]`).
- `data class CatalogKey(val key: String, val kind: String, val owners: List<String>, val hint: String)`; `object Catalog { fun load(path: Path): List<CatalogKey> }`; `data class Pin(val key: String, val value: String, val reason: String, val by: String)`; `object Pins { fun load(path: Path?): List<Pin> }` (null → empty).
- `data class ResolvedEntry(val kind: String, val value: String, val status: String, val via: String, val note: String = "")`; `object TableWriter { fun write(facts: ApkFacts, revision: Int, scannerVersion: String, entries: Map<String, ResolvedEntry>, catalog: List<CatalogKey>): String }`.
- `Scan.kt` stub: `object Scan { fun run(bundle: BundleFile, catalog: Path, recipesDir: Path, pins: Path?, previous: Path?, revision: Int, out: Path, onlyKeys: Set<String>? = null): Unit = TODO("S2") }`.
- CLI (`scanner <command>`; exit 0 on success even with unresolved keys, exit 2 on bad input with a plain message):
  - `scan --bundle <path> --catalog <keys.json> --recipes <dir> --out <dir> [--pins <file>] [--previous <dir holding fingerprints.json>] [--revision <n, default 1>] [--keys <k1,k2>]` → calls `Scan.run`.
  - `show --bundle <path> --class <name>` → prints that class's `ClassInfo` (fields, methods with params/returns, strings, `toString` labels).
  - `find --bundle <path> --string <text>` → prints `class#method` for every method whose strings contain `text`, sorted.

- [ ] **Step 1: Write tests.** `TestDex.kt` assembles smali text into dex bytes with the smali library: class `a.b` with string `"v1/albums/red-dot"`, field `c:Ljava/lang/Long;`, a `toString` building `"Album(viewableUntil=" + c`, a constructor `(ILjava/lang/String;Ljava/lang/Long;)V` storing param 2 into `c`; class `a.d` extending `a.b`.
  - `DexIndexTest.readsStringsFieldsAndToStringLabels` (`byName("a.b")!!.toStringLabels()["viewableUntil="] == "c"`, `strings` contains `"v1/albums/red-dot"`), `constructorParamStores` (`<init>` `paramStores[2] == "c"`), `classesSortedByName`.
  - `TableWriterTest.writesCanonicalSchemaOne` (two entries given out of order → output keys sorted; `schema == 1`; `features` built from catalog owners).
  - `CatalogTest.duplicateKeyIsRejected`.
- [ ] **Step 2: Implement** the files.
- [ ] **Step 3: Report** signatures to the lead.

### Task B1: Bundler sources, checks and repack

**Files:**
- Create: `tools/bundler/src/main/kotlin/com/grindrplus/tools/bundler/{Main.kt, Exec.kt, sources/BundleSource.kt, sources/ApkeepSource.kt, sources/AdbSource.kt, sources/FileSource.kt, BundleCheck.kt, Repacker.kt}`
- Test: `tools/bundler/src/test/kotlin/com/grindrplus/tools/bundler/{BundleCheckTest.kt, RepackerTest.kt, ApkeepSourceTest.kt, FakeExec.kt}`

**Interfaces — Consumes:** L0 (`BundleFile`, `ApkFacts`, `Grindr`, `BundleRejected`, `CanonicalJson`, `TestApks`). **Produces:**
- `open class Exec { open fun run(vararg cmd: String, dir: File? = null): String }` (stdout; throws `IllegalStateException` with the command name and exit code on non-zero, never the full arguments).
- `interface BundleSource { fun fetch(workDir: File): BundleFile }`; `class ApkeepSource(val versionName: String, val exec: Exec = Exec())` (runs `apkeep -a com.grindrapp.android@<versionName> -d apk-pure <workDir>`, opens the one downloaded file) with `companion fun latestVersionName(exec: Exec = Exec()): String` (runs `apkeep -l -a com.grindrapp.android -d apk-pure`, returns the highest version by numeric dotted compare); `class AdbSource(val exec: Exec = Exec())` (`adb shell pm path com.grindrapp.android` → `adb pull` each path); `class FileSource(val path: File)`.
- `data class BundleFacts(val versionName: String, val versionCode: Long)`; `object BundleCheck { fun verify(bundle: BundleFile, expectVersionName: String?, expectVersionCode: Long? = null, requiredAbi: String = "arm64-v8a", officialSha1: String = Grindr.CERT_SHA1): BundleFacts }` — throws `BundleRejected` with: "Not signed by Grindr: <file>", "Not Grindr: <file> is <package>", "Asked for <x> but got <y>", "The files are from different Grindr versions", "Missing the part for <abi> phones".
- `object Repacker { fun repack(bundle: BundleFile, facts: BundleFacts, out: File) }` — names `base.apk` / `split_<split>.apk`, sorted entries, fixed time, `bundle-note.json` with `tableRevision: 0`.
- CLI: `bundler fetch --version <name> --out <zip>`, `bundler phone --out <zip>`, `bundler file --in <path> --out <zip>`, `bundler latest` (prints `{"versionName": "..."}`); all accept `--abi <abi>` and print the resulting `versionName`/`versionCode` as JSON; exit 2 with the `BundleRejected` message on refusal.

- [ ] **Step 1: Write tests** (APKs from `TestApks`; `TestKey.A` plays Grindr by passing `officialSha1 = TestApks.sha1(TestKey.A)`):
  - `BundleCheckTest.rejectsForeignSigner` (one split signed with `TestKey.B` → message starts "Not signed by Grindr"), `rejectsWrongVersion` (asked `26.1.0`, got `26.0.1` → "Asked for 26.1.0 but got 26.0.1"), `rejectsMixedVersions`, `rejectsMissingAbiSplit`, `acceptsGoodBundle`.
  - `RepackerTest.noteListsEveryApkWithSha256`, `renamesXapkStyleFiles` (`com.grindrapp.android.apk` → `base.apk`), `repackIsByteIdentical` (same input twice → equal bytes).
  - `ApkeepSourceTest.latestPicksHighestVersion` (`FakeExec` returns `"26.9.1\n26.28.0\n26.10.0"` → `"26.28.0"`).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Report** signatures to the lead.

### Task M1: Manager server settings, client and bundle check

**Files:**
- Create: `app/src/main/java/com/grindrplus/manager/server/{ServerSettings.kt, ServerClient.kt, BundleIndex.kt, BundleVerifier.kt}`
- Modify: `app/src/main/java/com/grindrplus/manager/settings/SettingsViewModel.kt`, `app/src/main/java/com/grindrplus/manager/ui/SettingsScreen.kt` (new group "Grindr server": Address, User name, Password, "Test connection" button showing "Connected: N versions available" or the plain error)
- Test: `app/src/test/java/com/grindrplus/manager/server/{BundleIndexTest.kt, BundleVerifierTest.kt}`

**Interfaces — Consumes:** L0 `ApkFacts`, `Grindr`, `BundleRejected`, `TestApks`. **Produces:**
- `class ServerSettings(context: Context) { var baseUrl: String; var user: String; var password: String; val isConfigured: Boolean }` — stored in `context.getSharedPreferences("grindr_server", Context.MODE_PRIVATE)` of the manager; never in `Config`; `baseUrl` must start with `https://` (setter refuses others).
- `data class IndexEntry(val versionName: String, val versionCode: Long, val file: String, val size: Long, val sha256: String, val tableRevision: Int)`; `object BundleIndex { fun parse(json: String): List<IndexEntry> }` (sorted newest first; throws `IllegalArgumentException` on `schema != 1`).
- `class ServerClient(settings: ServerSettings, http: OkHttpClient = OkHttpClient()) { suspend fun listVersions(): List<IndexEntry>; suspend fun download(entry: IndexEntry, dest: File, onProgress: (Long, Long) -> Unit) }` — basic-auth header; `"$baseUrl/index.json"` and `"$baseUrl/${entry.file}"`; default OkHttp TLS; HTTP 401 → "The server refused the user name or password".
- `data class VerifiedBundle(val versionName: String, val versionCode: Long, val tableJson: String)`; `object BundleVerifier { fun verify(zip: File, entry: IndexEntry, workDir: File, officialSha1: String = Grindr.CERT_SHA1): VerifiedBundle }` — throws `BundleRejected` when: the zip's SHA-256 ≠ index ("The download is damaged; try again"); a file's SHA-256 ≠ the note; any APK's signer ≠ official ("Not signed by Grindr: <file>"); `name-table.json` missing ("This download has no name table"); table `versionCode`, note `versionCode` and `base.apk`'s `versionCode` not all equal ("The name table is for a different Grindr version").

- [ ] **Step 1: Write tests:** `BundleIndexTest.parsesNewestFirst`, `rejectsOtherSchema`; `BundleVerifierTest.rejectsChecksumMismatch`, `rejectsForeignSigner`, `rejectsTableVersionMismatch`, `rejectsMissingTable`, `acceptsGoodBundle` (zips built in the test from `TestApks` plus a note and table).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Report** signatures to the lead.

---

## Wave 2

### Tasks C1 / C2 / C3: Hooks use keys

Three parallel tasks with disjoint files (paths under `app/src/main/java/com/grindrplus/`):
- **C1:** `hooks/{AllowScreenshots, AntiBlock, AntiDetection, AssignmentsInterceptor, BanManagement, ChatIndicators, ChatTerminal, DisableAnalytics, DisableBoosting, DisableShuffle, DisableUpdates, EmptyCalls, EnableUnlimited, ExpiringMedia, SSLUnpinning}.kt`, `hooks/antiblock/**`
- **C2:** `hooks/{FeatureGranting, FlushSession, LocalSavedPhrases, LocationSpoofer, NotificationAlerts, OnlineIndicator, ProfileDetails, ProfileViews, QuickBlock, TimberLogging, UnlimitedAlbums, UnlimitedProfiles, UnlockExplorer, WebSocketAlive}.kt`, `hooks/albums/**`
- **C3:** `GrindrPlus.kt` (names only; T1's loading code stays), `core/**` (except `core/grindr/**`), `utils/**` (except `HookManager.kt`), `persistence/mappers/**`, `commands/**`, `ui/**`, `tasks/**`; plus `app/src/test/java/com/grindrplus/core/grindr/NoLiteralsTest.kt`

**Interfaces — Consumes:** T1 `GrindrNames.name(key): String`, `GrindrNames.arg(key): Int`, `MissingGrindrName`; T2 `K` and its key list for your files.

- [ ] **Step 1: Replace** every Grindr literal in your files with `GrindrNames.name(K.X)` / `GrindrNames.arg(K.X)`; keep the `// search for` comment next to the lookup. Look names up at use time (in `init()` or inside the hook body), never in a top-level or companion initializer that could run before `GrindrNames.install`.
- [ ] **Step 2 (C3 only): Write `NoLiteralsTest.noGrindrNamesLeftInCode`:** reads every `.kt` under `app/src/main/java/com/grindrplus/{hooks,core,utils,commands,persistence,ui,tasks}` and `GrindrPlus.kt`; fails, listing file:line, on any string literal matching `^[a-z][a-z0-9]{0,3}(\.[a-zA-Z0-9]{1,4})+(\$[a-zA-Z0-9]{1,4})*$` (obfuscated class), any `"com.grindrapp.android.` literal, or a one- or two-letter string literal as the name argument of `hook(`, `callMethod(`, `callStaticMethod(`, `getObjectField(`, `setObjectField(`, `findField(`. Allow-list: `hooks/SignatureSpoofer.kt`, and `core/grindr/K.kt`.
- [ ] **Step 3: Report** any key you needed that is not in `K` (the lead adds it to the catalog, pins, 26.0.1 table and `K`), and each place where a name was used before the table could be installed.

### Task S2: Recipe engine, fingerprints, pins and report

**Files:**
- Create: `tools/scanner/src/main/kotlin/com/grindrplus/tools/scanner/{recipe/Recipe.kt, recipe/Conditions.kt, recipe/RecipeEngine.kt, fingerprint/Fingerprints.kt, report/ReportWriter.kt}`; replace the stub `Scan.kt`.
- Test: `tools/scanner/src/test/kotlin/com/grindrplus/tools/scanner/{RecipeEngineTest.kt, FingerprintTest.kt, ScanDeterminismTest.kt}`

**Interfaces — Consumes:** S1 model, `DexIndex`, `Catalog`, `Pins`, `TableWriter`, `ResolvedEntry`, `TestDex`. **Produces:**
- `sealed interface Condition` (one data class per condition in Shared formats); `data class Recipe(val key: String, val kind: String, val owner: String?, val method: String?, val where: List<Condition>)`; `object Recipes { fun loadDir(dir: Path): List<Recipe> }` (every `*.json`, sorted by key; duplicate key or unknown condition → `IllegalArgumentException` naming the file and key).
- `data class Fingerprint(val strings: SortedSet<String>, val shape: String, val superShape: String, val fieldTypes: List<String>, val calleeShapes: SortedSet<String>)` — a shape replaces every obfuscated class name (each dotted segment ≤ 4 chars) with `*`; `class Fingerprints(val byKey: SortedMap<String, Fingerprint>) { fun toJson(): String; companion fun read(path: Path): Fingerprints }`.
- `data class EngineResult(val entries: SortedMap<String, ResolvedEntry>, val fingerprints: Fingerprints, val events: List<String>)`; `class RecipeEngine(index: DexIndex, recipes: List<Recipe>, pins: List<Pin>, previous: Fingerprints?) { fun run(catalog: List<CatalogKey>, onlyKeys: Set<String>? = null): EngineResult }`.
- `Scan.run(...)` (signature from S1) writes `table.json`, `fingerprints.json`, `report.md` into `out`; scanner version string `"0.1.0"`.

Rules the engine follows (from the spec):
1. Order: pins first (`via: manual`, still cross-checked; a failing pin → `unresolved`, note "A person set this name, but it failed a check: <why>"), then recipes in dependency order (a recipe's `owner`, `method` and `{"key"}` references resolve first; a cycle → error), then the fingerprint fallback for keys still not resolved.
2. A recipe resolves only when exactly one candidate meets every condition; 0 or 2+ → note "Recipe matched N" and fall back.
3. Fallback score = Jaccard similarity over the union of the fingerprint's features (strings, shape, super shape, field types, callee shapes, each as a tagged set item). Accept only when best ≥ 0.80, best − second ≥ 0.15, and every cross-check passes; `via: fingerprint`.
4. Cross-checks: a method/field belongs to the class resolved for `owner`; an arg index is below the parameter count and, when the recipe names a `type`, that parameter has it; a field's type matches.
5. Shape change: when the fallback's best candidate differs from the previous fingerprint in parameter count, return type or field type → `changed`, value `""`, note says what changed in plain words.
6. `readable` keys: resolved when a class with exactly that name exists; otherwise `unresolved`.
7. A recipe that resolves a pinned key to a different value → keep the pin; add event "Conflict on <key>: the recipe says <x>, the pin says <y>".
8. Iterate only sorted collections; no randomness; no timestamps.

`report.md` (plain words): counts (found by recipe / by similarity / set by a person / not found / changed), then "Switched off on this version" with each owner and its missing keys, then one line per key not found by a recipe with its note, then the events.

- [ ] **Step 1: Write tests** (synthetic dex from `TestDex`):
  - `RecipeEngineTest.uniqueMatchResolves`, `twoMatchesAreUnresolved`, `methodMustBelongToOwnerClass`, `pinWinsOverRecipeAndConflictIsReported`, `failingPinIsNotApplied`, `argIndexFromStoredToField` (`storedToField` → `"2"`), `dependencyCycleIsAnError`.
  - `FingerprintTest.fallbackNeedsClearMargin` (two near-equal candidates → `unresolved`), `fallbackAcceptsClearWinner` (`via == "fingerprint"`), `shapeChangeMarksChanged`.
  - `ScanDeterminismTest.sameInputSameBytes` (`Scan.run` twice into two folders → `table.json`, `fingerprints.json`, `report.md` byte-equal), `recipeFileOrderDoesNotMatter` (same recipes split across files in another order → same bytes).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Report** signatures, and any condition you think recipes will need that the vocabulary lacks.

### Task B2: Staging, publishing and the server index

**Files:**
- Create: `tools/bundler/src/main/kotlin/com/grindrplus/tools/bundler/{remote/Remote.kt, remote/SftpRemote.kt, Publish.kt, Index.kt}`
- Modify: `tools/bundler/src/main/kotlin/com/grindrplus/tools/bundler/Main.kt` (add `stage` and `publish`)
- Test: `tools/bundler/src/test/kotlin/com/grindrplus/tools/bundler/{PublishTest.kt, IndexTest.kt, FakeRemote.kt}`

**Interfaces — Consumes:** B1 `Repacker` note format, L0. **Produces:**
- `interface Remote : AutoCloseable { fun exists(path: String): Boolean; fun download(path: String, to: File); fun upload(from: File, path: String); fun rename(from: String, to: String); fun delete(path: String) }` (paths relative to the root; `rename` replaces an existing target).
- `class SftpRemote(host: String, port: Int, user: String, privateKey: String, knownHostsLine: String, root: String) : Remote` — sshj; the host key is checked only against `knownHostsLine`; key from memory, never written to disk.
- `data class IndexEntry(val versionName: String, val versionCode: Long, val file: String, val size: Long, val sha256: String, val tableRevision: Int)` (the app has its own copy in M1 with the same fields; the two modules share no JSON library); `object Index { fun upsert(indexJson: String?, entry: IndexEntry): String; fun revisionOf(indexJson: String?, versionCode: Long): Int? }` (sorted by `versionCode`, canonical JSON).
- `object Publish { fun stage(remote: Remote, zip: File, versionCode: Long); fun publish(remote: Remote, versionCode: Long, table: File, work: File) }`. `publish`: read the table (its `versionCode` must equal `versionCode`, else `BundleRejected("This table is for Grindr <x>, not <y>")`); take `published/grindr-<code>.zip` if present, else `staging/grindr-<code>.zip`, else `BundleRejected("Nothing staged for <code>; fetch it first")`; if the published revision equals the table's and the zip's table differs → `BundleRejected("This table changed but its revision didn't; raise \"revision\"")`; lower revision → same kind of refusal; equal and identical → no-op. Otherwise add/replace `name-table.json`, update `bundle-note.json` (`tableRevision`, file list and SHA-256s), upload as `published/grindr-<code>.zip.tmp`, rename into place, then write `published/index.json` through `index.json.tmp` + rename, then delete the staging copy.
- CLI: `bundler stage --zip <path> --version-code <n>`; `bundler publish --version-code <n> --table <path>`. Remote settings from env `GRINDR_SFTP_HOST`, `GRINDR_SFTP_PORT`, `GRINDR_SFTP_USER`, `GRINDR_SFTP_KEY`, `GRINDR_SFTP_KNOWN_HOSTS`, `GRINDR_SFTP_ROOT`; a missing one → "Missing setting GRINDR_SFTP_…" (the name, never a value).

- [ ] **Step 1: Write tests** with `FakeRemote` (in-memory map; can be told to fail on the Nth upload or rename):
  - `PublishTest.publishAddsTableAndListsVersion`, `failedUploadLeavesIndexUnchanged`, `republishWithHigherRevisionReplaces`, `sameRevisionDifferentTableIsRefused`, `samePublishTwiceChangesNothing`, `tableForOtherVersionIsRefused`, `nothingStagedIsRefused`.
  - `IndexTest.upsertKeepsSortedAndReplacesSameCode`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Report** signatures to the lead.

---

## Wave 3

Before dispatching wave 3 the lead builds the scanner once: `… ./gradlew … :tools:scanner:installDist` → `tools/scanner/build/install/scanner/bin/scanner`, and writes `BaselineRecipesTest` (below).

### Tasks R1 / R2 / R3: Recipes for every key

Three parallel tasks; the lead splits T2's key list along C1 / C2 / C3 file ownership, so each key belongs to exactly one group.
- **Files:** `tools/scanner/recipes/group-1.json` (R1), `group-2.json` (R2), `group-3.json` (R3).
- **Lead-written test (before the wave):** `tools/scanner/src/test/kotlin/com/grindrplus/tools/scanner/BaselineRecipesTest.kt` — `everyKeyMatchesTheBaseline`: scan the reference bundle with all recipes and **no pins**; every catalog key must be `resolved` via `recipe` with exactly the value in `tools/scanner/data/149389/pins.json`; failure lists each wrong key with expected and actual values. Skipped without the reference bundle.

- [ ] **Step 1: Explore** each of your keys in the reference bundle: start from the catalog `hint`, then `scanner find --bundle "$GRINDR_REF_BUNDLE" --string "<text>"` and `scanner show --bundle "$GRINDR_REF_BUNDLE" --class <name>` (set `JAVA_OPTS=-Xmx3g`).
- [ ] **Step 2: Write** one recipe per key in your group file. Prefer stable anchors (strings, Retrofit paths, `toString` labels, readable types) over obfuscated ones; vague hints become exact conditions. Use `{"key": …}` links to other keys rather than repeating a class's conditions.
- [ ] **Step 3: Check** with `scanner scan --bundle "$GRINDR_REF_BUNDLE" --catalog tools/scanner/catalog/keys.json --recipes tools/scanner/recipes --keys <your keys> --out <scratch dir>` (no `--pins`); compare each of your keys in `table.json` with `pins.json`. Repeat until all of yours resolve by recipe to the pinned value. Keys from another group that yours link to may still be missing; ask the lead for their recipe or link to a readable anchor instead.
- [ ] **Step 4: Report** keys you could not express with the condition vocabulary, with what you would need (the lead decides: extend S2's conditions, or keep the key pinned with a reason).

### Task M2: Manager install and clone flow

**Files:**
- Modify: `app/src/main/java/com/grindrplus/manager/installation/Installation.kt`, `app/src/main/java/com/grindrplus/manager/ui/InstallScreen.kt`, `app/src/main/java/com/grindrplus/manager/ui/InstallScreenViewModel.kt`
- Create: `app/src/main/java/com/grindrplus/manager/installation/steps/{OwnModStep.kt, ServerDownloadStep.kt, SelectSplitsStep.kt, SplitSelector.kt, BakeNameTableStep.kt}`
- Test: `app/src/test/java/com/grindrplus/manager/installation/{SplitSelectorTest.kt, BakeNameTableTest.kt}`

**Interfaces — Consumes:** M1 `ServerSettings`, `ServerClient`, `IndexEntry`, `BundleVerifier`, `VerifiedBundle`; T1 `NameTableLoader.BAKED_ASSET`, `NameTableLoader.builtIn`, `NameTable.parse`; L0 `ApkFacts`, `TestApks`. **Produces:**
- `OwnModStep(modFile: File)`: copies the manager's own `context.applicationInfo.sourceDir` to `modFile`. Replaces the mod download in Install and Clone; the custom install drops its mod-file picker and uses this step too. The `manifest.json` mod link is no longer read.
- `ServerDownloadStep(entry: IndexEntry, bundleFile: File, onVerified: (VerifiedBundle) -> Unit)`: `ServerClient.download` then `BundleVerifier.verify`.
- `object SplitSelector { fun keep(splits: Map<String, String?>, abis: List<String>, densityDpi: Int): List<String> }` — input: file name → manifest split name (`null` for base); keeps the base, the first split matching `abis` in order (`config.arm64_v8a` ↔ `arm64-v8a`), the density split for the phone's bucket (`ldpi` 120, `mdpi` 160, `tvdpi` 213, `hdpi` 240, `xhdpi` 320, `xxhdpi` 480, `xxxhdpi` 640; nearest larger if absent, else the largest), and every other `config.*` split (languages); result sorted. A bundle with processor splits but none matching → `BundleRejected("This Grindr download has no part for this phone's processor")`. `SelectSplitsStep(unzipFolder: File)` reads each APK's split with `ApkFacts.of` and deletes the rest.
- `BakeNameTableStep(unzipFolder: File, tableJson: () -> String?)`: adds `assets/grindrplus/name-table.json` to `base.apk` with ARSCLib (write to a temp file, close, rename — same pattern as `ApplyMapsApiKeyStep`). No table → stop with "This Grindr version (NAME, CODE) has no approved name table yet." Table `versionCode` ≠ `base.apk`'s → stop with "The name table is for a different Grindr version."
- Table source: server installs use `VerifiedBundle.tableJson`; the custom install uses `NameTableLoader.builtInJson(code, javaClass.classLoader, null)` with `code` read from the extracted `base.apk` (`ApkFacts.of`).
- Step order — server install: `CheckStorageSpace → ServerDownload → OwnMod → Extract → SelectSplits → ApplyMapsApiKey → BakeNameTable → Patch → Install`; clone: as today, with `ServerDownload`/`OwnMod` replacing the two downloads and `SelectSplits` after `Extract`, `BakeNameTable` right after `ApplyMapsApiKey`; custom: `CheckStorageSpace → OwnMod → Extract → SelectSplits → ApplyMapsApiKey → BakeNameTable → Patch → Install`.
- InstallScreen: when `ServerSettings.isConfigured`, the version list comes from `ServerClient.listVersions()` (label "Grindr <versionName>"); otherwise it shows "Add your Grindr server in Settings to install from it" and only the custom install. `manifest.json` stays untouched in the repo.

- [ ] **Step 1: Write tests:**
  - `SplitSelectorTest.keepsMatchingAbiDensityAndAllLanguages` (splits: base, `config.arm64_v8a`, `config.armeabi_v7a`, `config.x86_64`, `config.xxhdpi`, `config.xhdpi`, `config.de`, `config.ja`; abis `[arm64-v8a, armeabi-v7a]`; dpi 480 → base, arm64, de, ja, xxhdpi files), `nearestLargerDensity` (dpi 400, only `xhdpi` and `xxxhdpi` present → `xxxhdpi`), `noMatchingAbiIsRefused` (only `config.x86_64`, abis `[arm64-v8a]` → `BundleRejected`).
  - `BakeNameTableTest.addsTableAsset` (base from `TestApks` → the asset exists with the same bytes), `refusesTableForOtherVersion`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Report** the changed screens and steps to the lead.

### Task W1: GitHub automation and server setup guide

**Files:**
- Create: `.github/workflows/grindr-scan.yml`, `.github/workflows/grindr-publish.yml`, `docs/server-setup.md`
- Delete: `.github/workflows/fetch_version.yml`, `fetch_version.py`

**Interfaces — Consumes:** CLIs of S1 (`scanner scan`), B1 (`bundler latest`, `bundler fetch`), B2 (`bundler stage`, `bundler publish`); secrets `GRINDR_SFTP_HOST`, `GRINDR_SFTP_PORT`, `GRINDR_SFTP_USER`, `GRINDR_SFTP_KEY`, `GRINDR_SFTP_KNOWN_HOSTS`, `GRINDR_SFTP_ROOT`.

- [ ] **Step 1: `grindr-scan.yml`:** `schedule: cron '0 6 * * *'` + `workflow_dispatch`; `permissions: contents: write, pull-requests: write`; `concurrency: grindr-scan`; JDK 17 (Temurin); install apkeep from its GitHub release at a pinned version, checking a pinned SHA-256; build tools with `./gradlew --no-daemon :tools:scanner:installDist :tools:bundler:installDist`; every `run:` starts with `set -euo pipefail`. Flow: `bundler latest` → `bundler fetch --version <name> --out "$RUNNER_TEMP/g.zip"` → read `versionCode` from its output → if `app/src/main/resources/grindrplus/tables/<code>.json` exists, update `version.json` (same shape as today) and stop → else `scanner scan --bundle "$RUNNER_TEMP/g.zip" --catalog tools/scanner/catalog/keys.json --recipes tools/scanner/recipes --previous tools/scanner/data/<highest code that has fingerprints.json> --out "$RUNNER_TEMP/scan"` → `bundler stage --zip "$RUNNER_TEMP/g.zip" --version-code <code>` → copy `table.json` to `app/src/main/resources/grindrplus/tables/<code>.json`, `fingerprints.json` and `report.md` to `tools/scanner/data/<code>/` → branch `grindr/<code>`, commit as `github-actions[bot]`, force-push that branch only, `gh pr create` (or `gh pr edit` when it exists) titled "Support Grindr <name> (<code>)" with the counts and "Switched off" part of `report.md` as the body. Never `actions/upload-artifact`; never `set -x`; the SSH key goes in through env, not a file in the workspace.
- [ ] **Step 2: `grindr-publish.yml`:** `on: push: branches: [master], paths: ['app/src/main/resources/grindrplus/tables/**']` + `workflow_dispatch` (input `versionCode`); for each table added or changed in the push (`git diff --name-only ${{ github.event.before }} ${{ github.sha }}`): `bundler publish --version-code <code> --table <file>`; when it says nothing is staged, `bundler fetch --version <versionName from the table>` + `bundler stage` first, then publish.
- [ ] **Step 3: `docs/server-setup.md`** — plain steps Nick runs on the VPS: an SFTP-only user (chroot, key-only login, no shell) whose folder is `GRINDR_SFTP_ROOT`; folders `staging/` and `published/`; Caddy serving only `published/` over HTTPS with Let's Encrypt and basic auth (`caddy hash-password`); getting the `GRINDR_SFTP_KNOWN_HOSTS` line (`ssh-keyscan -t ed25519 <host>`); making the CI key pair (`ssh-keygen -t ed25519`), where each half goes, and each GitHub secret; what to type into the manager's "Grindr server" settings (address = `https://<domain>/`, the folder Caddy serves).
- [ ] **Step 4: Report** the files to the lead.

---

## Wave 4

### Task L4 (lead): Integration, first migration and verification

- [ ] **Step 1:** Apply the edits the tasks reported; add any missing keys (catalog, pins, 26.0.1 table, `K`); keys R1–R3 couldn't express stay pinned with a reason, or S2's vocabulary grows (with a test in `RecipeEngineTest`).
- [ ] **Step 2: Build everything:** `… ./gradlew … assembleDebug :tools:scanner:installDist :tools:bundler:installDist` → `BUILD SUCCESSFUL`.
- [ ] **Step 3: Run every test once:** `… ./gradlew … testDebugUnitTest :tools:common:test :tools:scanner:test :tools:bundler:test` → all pass (with the reference bundle present, so `BaselineRecipesTest` runs). Fix failures, then rerun only the failed classes.
- [ ] **Step 4: Zero-change check on 26.0.1** (the design's acceptance test for hooks on keys): a short script in the scratchpad walks `git diff <wave 1 commit>..HEAD` for the C1–C3 files and pairs each removed Grindr literal with the `K` key that replaced it on the same hunk; every pair must satisfy `pins.json[key] == literal`. Any mismatch is fixed and rechecked.
- [ ] **Step 5: 26.0.1 fingerprints:** `scanner scan --bundle "$GRINDR_REF_BUNDLE" … --pins tools/scanner/data/149389/pins.json --out <tmp>`; its table entries must equal `149389.json`'s values; copy `fingerprints.json` and `report.md` into `tools/scanner/data/149389/`.
- [ ] **Step 6: First migration (26.28.0):** `bundler file --in "D:\Nearby Sharing\Grindr_26.28.0.aspk" --out <tmp>/g.zip` → `scanner scan --bundle <tmp>/g.zip … --previous tools/scanner/data/149389 --out <tmp>/s`. Go through the report with Nick: pins for names a person can settle (`by: "Nick"`), logic-changed features left switched off. Save the table to `app/src/main/resources/grindrplus/tables/<code>.json` and the pins, fingerprints and report to `tools/scanner/data/<code>/`.
- [ ] **Step 7: Whole-branch review** by a fresh reviewer (Opus 5.5, xhigh) with the Review Focus list; one fix pass, each fix test-first; rerun the affected tests.
- [ ] **Step 8: Commit** by path. Pushing (which turns the workflows on), the server setup and the GitHub secrets wait for Nick.

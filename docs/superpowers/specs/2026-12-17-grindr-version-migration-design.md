# Grindr version migration: scanner, name tables and bundle pipeline

Date: 2026-12-17. Status: drafted from a design conversation with Nick (owner of the fork `nbetcher/GrindrPlus`), not yet approved.

## Intent

GrindrPlus hooks Grindr by its scrambled (obfuscated) internal names. Those names change with every Grindr release, so today the mod only works on Grindr 26.0.1 and moving to a new release means days of hand-hunting names in a decompiler. Nick wants a scripted, repeatable way to move the mod to any compatible future Grindr release that is adaptive, flexible and tolerant, yet deterministic, accurate and reliable. He also wants to stop depending on a third-party download site (the old one, `api.estopia.net`, now refuses downloads) by fetching Grindr himself and hosting it on his own server.

## Current state (facts the builder needs)

- Repo: `F:\Dev\GrindrPlus`, Kotlin, Android, branch `connection-layer`. One APK is both the manager app and the Xposed/LSPatch module (`XposedLoader` → `GrindrPlus.init`).
- Version gate: `app/build.gradle.kts` hard-codes `grindrVersionName = listOf("26.0.1")` / `grindrVersionCode = listOf(149389)` into `BuildConfig.TARGET_GRINDR_VERSION_*`; on any other version the mod shows a "Version Mismatch" dialog and stops.
- What ties the mod to one Grindr version (counted in `app/src/main/java/com/grindrplus`):
  - about 40 scrambled class names as strings (e.g. `"q30.f"`, `"tk.a"`, `"g10.a$b"`), plus scrambled inner names under readable packages (e.g. `"com.grindrapp.android.ui.browse.v$j"`);
  - about 86 readable Grindr class names (stable, but can disappear);
  - about 33 one- or two-letter method/field names passed to `hook(...)`, `callMethod`, `getObjectField`, `setObjectField`;
  - 56 positional argument indexes (`setArg(n)`, `arg(n)`) that depend on constructor/method parameter order;
  - 62 `// search for '...'` comments in 21 files: the only record of how each name was found. Some quote exact strings from Grindr's code; others are vague ("one line method returning a string").
- Known-good reference: `F:\Dev\GrindrPlus\com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_..._apkmirror.com.apkm` (144 MB APKMirror bundle: `base.apk` + 26 split APKs, signed with Grindr's official signing certificate, whose SHA-1 fingerprint is `823f5a17c33b16b4775480b31607e7df35d67af8`). Every name in today's code is correct for this version by definition. Git-ignored; never commit it.
- Second sample: `D:\Nearby Sharing\Grindr_26.28.0.aspk` (`base.apk`, `split_config.arm64_v8a.apk`, `split_config.xhdpi.apk`). Known differences from 26.0.1 include renamed model fields (e.g. album `viewableUntil` → `expiresAt`, fields renamed to `a`, `b`…) and a database-library swap (requery SQLite → androidx bundled SQLite), i.e. not only renames.
- How the manager installs today: downloads a "bundle" (a plain zip of `.apk` files, e.g. APKMirror `.apkm`) and the mod APK from URLs in `manifest.json` (points at upstream `gustarmartins`), unzips every `.apk` at the top level, adds the mod into `base.apk` with LSPatch (`PatchApkStep`, `-m modFile`, embedded), signs, and installs them together as one split install. Clone does the same with a renamed package. Only the main install has a "Custom" option (pick your own bundle and mod file).
- A daily GitHub workflow exists (`.github/workflows/fetch_version.yml` + `fetch_version.py`, which scrapes APKMirror's HTML for the latest version into `version.json`).

## Goals

1. **One mod build supports many Grindr versions.** Every Grindr-specific name lives in a per-version name table. The mod reads the table for the Grindr it runs in at launch. Supporting a new release = adding a table, not editing hook code.
2. **A scanner** that, given a Grindr bundle, produces that version's table deterministically, explains every answer, and never guesses.
3. **Feature-level tolerance.** A name that can't be settled switches off only the features that need it; the rest of the mod works.
4. **A bundle pipeline** that fetches or collects Grindr bundles, refuses anything not signed by Grindr, repacks them for the manager, and uploads them to Nick's own server.
5. **Automation on GitHub**: when a new Grindr version appears, fetch, verify, scan, upload, and propose the new table as a pull request for Nick to approve.
6. **The manager installs and clones from Nick's server** over HTTPS, and bakes the right table into each patched app.

## Non-goals

- Fixing hooks whose logic, not just names, changed (e.g. the 26.28.0 database-library swap). The scanner detects and reports these; a person fixes them.
- Running the scanner on the phone or adapting at runtime to a Grindr version that has no table.
- Rewriting compiled code at patch time to hard-wire names (considered and rejected; see Approaches).
- Hosting Grindr files publicly anywhere, including this public GitHub repo, its releases or workflow artifacts.
- Building or publishing the manager APK from CI (the existing `build_apk.yml` stays as it is).
- Supporting Grindr versions older than 26.0.1.

## Anti-goals (would make this a failure even if it "works")

- A table that contains a wrong name with no warning. Unsure must mean unresolved.
- Different output from the same input (non-determinism, order-dependent ties).
- A new table reaching the phone without Nick approving it.
- Grindr files, server address, server credentials or keys appearing in public logs, artifacts, commits or the settings file the patched Grindr can read.
- A third-party download accepted without verifying Grindr's official signature.

## Constraints

- Scanner: a Kotlin/JVM command-line tool in this repo (new Gradle module, e.g. `tools/scanner`), reading compiled Android code (DEX) directly with an established DEX-reading library (dexlib2 from smali is the expected choice); no decompiler, no network. JDK 17. Must run on Windows (Nick's PC) and Ubuntu (GitHub Actions).
- Bundle fetching uses **apkeep** (EFF, open source) with its default APKPure source; no Google account in CI.
- Server: Nick's own cloud VPS, reachable on the public internet, with a domain name and a Let's Encrypt certificate. Upload over **SFTP with SSH public-key auth** (CI, from GitHub-hosted runners). Download by the phone over **HTTPS with a user name and password** (basic auth). Normal certificate checks; no hostname-verifier overrides. Setting up the SFTP user and the HTTPS basic auth on the server is part of this project (documented steps, Nick runs them).
- The repo is public: every secret lives in GitHub Actions secrets; nothing Grindr-related is attached to workflow runs.
- Mod launch cost must stay negligible (reading one small JSON once).
- Must work under LSPatch (patched app, no root) and LSPosed (rooted, stock Grindr, no patching step).
- Repo conventions (from the owner's standing preferences): plain, non-technical wording in anything shown to Nick; tests written during the build but run all at once at the end; commits without AI attribution lines; nothing pushed without Nick's explicit approval (so the CI parts take effect only when Nick pushes).
- Build quirks on Nick's PC: use Android Studio's JBR and `-Xmx4g` for Gradle; strip the stray `"` from PATH when running unit tests from Git Bash.

## Approaches considered

**What a build supports**
1. One Grindr version per build, names rewritten in source. Simple, matches today, but every Grindr update forces a rebuild and reinstall.
2. **One build, many versions, via per-version name tables. Chosen.** One build keeps working across releases; a new release needs only a table.

**When names get resolved on the phone**
1. **Read the table at launch. Chosen.** Around a millisecond; the mod can log exactly which entry is missing; tables can be replaced without touching compiled code.
2. Hard-wire names into the mod's compiled code at patch time. Rejected: needs a DEX-rewriting library in the manager, a mistake breaks every hook at once, still needs a table path for LSPosed (no patch step), loses diagnostics, and fixing one name means re-patching (uninstalling, losing app data). No measurable speed gain.
3. Scan the APK on the phone at launch. Rejected: slow startup, and a wrong match shows up only as a crash nobody reviewed.

**How the scanner finds names**
1. Hand-written recipes per name only. Explainable and needs no old APK, but breaks when Grindr drops the text a recipe relies on.
2. Similarity matching against the last good version only. No recipes, but "closest match" can be confidently wrong.
3. **Both, with recipes in charge. Chosen.** Recipes first; saved fingerprints as a checked fallback; anything not uniquely settled and consistent is unresolved.

**Where Grindr bundles are stored and how the phone gets them**
1. Private GitHub repo (release files, read-only token on the phone). Superseded by Nick's choice of his own server.
2. Own server, phone over SFTP with its own key. Not chosen.
3. **Own server: CI uploads over SFTP (key auth); phone downloads over HTTPS with a password. Chosen by Nick.**

**How an approved table reaches the phone**
1. Only inside the manager build: one copy, but every new Grindr version needs a manager build from Nick.
2. Tables published to the server as separate files after approval.
3. **The table travels inside the Grindr bundle zip, which is published only after Nick approves the table. Chosen by Nick.** Bundle and table can't be mismatched, and no manager rebuild is needed for a new Grindr version.

## The design

### 1. Name tables

- One table per Grindr version code, a small JSON file in the repo (e.g. `app/src/main/assets/grindr/tables/149389.json`), plus that version's fingerprint file and scan report next to it (fingerprints and reports may live outside `assets` so they aren't shipped).
- A table records: Grindr version name and code, Grindr's signing certificate, the scanner version, and for each **key** (e.g. `albums.service`, `featureFlags.isEnabled`, `albums.album.viewableUntil`, `ctor.distanceUiState.hidePreciseDistance`) its kind (class, method, field, argument index, or a readable name to verify), its value, its status (`resolved` / `unresolved` / `changed`), and how it was found (`recipe` / `fingerprint` / `manual`).
- Readable names (the ~86 classes, readable method names like `getAlbumViewable`) are keys too: the scanner verifies they still exist and carry the expected shape.
- The table also lists, per hook/feature, whether it can run (all its keys resolved) and if not, which keys are missing.
- Supported Grindr versions = the tables present in the mod. This replaces `TARGET_GRINDR_VERSION_*` in `app/build.gradle.kts`.

### 2. Hooks use keys, not names

- Every hard-coded Grindr name in `hooks/**`, `core/**`, `utils/**`, `commands/**`, `persistence/mappers/**` and `GrindrPlus.kt` is replaced by a key lookup. Each hook declares the keys it needs.
- At launch the mod loads the table for the running Grindr's version code: the table baked into the patched app (section 6) and the mod's built-in table for that version, using whichever has the higher table revision (only one may exist). No table: the existing "Version Mismatch" dialog, reworded to say this Grindr version has no table yet.
- A hook whose keys aren't all resolved is skipped and logged; the long-press status dialog lists switched-off features and why.
- **Acceptance test for this step:** with the 26.0.1 table, every lookup returns exactly the name the code used before the change (zero behavior change on 26.0.1).

### 3. Scanner

- Input: a bundle (zip of APKs, `.apkm`, `.aspk`, `.xapk`) or a single `base.apk`; the recipe set; optionally the previous version's fingerprints. Output: table, fingerprints, and a human-readable report.
- **Recipes** (one per key, reviewable text in the repo) may use: strings in the code; a method's parameter and return types; superclass and interfaces; fields and their types; the field names Grindr's own generated `toString()` text gives (e.g. `"viewableUntil="`); annotations (e.g. Retrofit paths); and links to other keys ("a method of the class resolved for key X", "the class of the third parameter of Y").
- **Uniqueness rule:** a recipe resolves only if it matches exactly one candidate. Zero or several matches → fall back.
- **Fingerprints:** for every resolved key, the scanner saves a fingerprint (strings, shape, signature, neighbors in the call graph, owning class's fingerprint). For a key whose recipe fails, it searches the new APK for that fingerprint; a fallback match is accepted only if it is the single best match by a clear margin and passes every cross-check.
- **Cross-checks:** linked keys must agree (a method found for key B must belong to the class found for key A); argument indexes must point at a parameter of the expected type; a field's type must match.
- **Shape changes:** if the best candidate's shape differs (parameter count, field type, return type), the key is `changed`, not resolved, and the report says what changed.
- **Determinism:** no randomness, sorted iteration everywhere, ties are unresolved (never broken by order), and the same inputs produce byte-identical output files (tested).
- **Validation against 26.0.1:** the scanner's test suite runs every recipe against the 26.0.1 reference and requires exactly today's names. Recipes are written until all of them pass; the vague `search for` hints are rewritten as precise recipes in the process. The 26.0.1 bundle is local only, so this suite runs on Nick's PC (skipped in CI when the file is absent).
- **Manual pins:** a name settled by a person goes into a small per-version pins file in the repo (key, value, reason, who). The scanner reads pins as an input, applies them before recipes, marks them `manual`, still runs every cross-check on them (a pin that fails a cross-check is reported, not applied), and keeps them on every rescan, so output stays byte-identical for the same inputs. A recipe that later resolves the same key to a different value is reported as a conflict. The 26.0.1 table in build stage 1 is made from pins (today's names) before the scanner exists. *(Lead's call.)*
- **First migration:** run on 26.28.0 to produce its first table, report and any pins. *(Lead's call, unless Nick says otherwise:)* this project's deliverable for 26.28.0 is the reviewed table and report. Features whose logic changed (not just their names) stay switched off on that version; fixing each one is a separate follow-up, done as version-specific code paths that are selected by a table flag.

### 4. Bundle script (PC and CI)

- One command with three sources: **fetch** a version with apkeep (APKPure), **phone** (copy the installed Grindr's base and split APKs from a USB-connected phone with adb), or **file** (an existing bundle).
- Checks before anything is stored: every APK carries Grindr's official signature (SHA-1 `823f5a17c33b16b4775480b31607e7df35d67af8`); the version name and code match what was asked for; the configured processor type's split (default `arm64-v8a`) is present. Any failure stops with a plain message.
- Repack: flat zip of `.apk` files (the shape the manager already accepts), plus a small note file listing version, file names and SHA-256 checksums.
- Upload (CI, and optionally from the PC) over SFTP with key auth, in two phases:
  - **Staging (before approval):** the repacked bundle goes to a staging folder that is never listed in `index.json` and never offered to the phone.
  - **Publishing (after approval):** the approved table (and its revision number) is added into the zip, the note file's checksums are updated to cover it, the zip is moved into the published folder, and `index.json` is updated atomically (upload to a temporary name, then rename). `index.json` lists only published versions: bundle file, size, SHA-256, table revision.
- A corrected table for an already published version bumps its revision and republishes the zip.

### 5. GitHub automation

- Replaces the APKMirror scraping in `fetch_version.yml`/`fetch_version.py` with an apkeep version check (the APKMirror scraper can be retired).
- Daily: if a Grindr version code appears that has no table yet → fetch with apkeep → signature/version/split checks → scan (using the latest committed fingerprints) → upload the bundle to the server's staging folder → open a pull request adding the table, fingerprints and report, with a summary of resolved/unresolved/changed keys and switched-off features. Nothing auto-merges.
- On merge of a table change (push to the default branch touching the tables folder): a second workflow publishes each new or changed table: puts it into the staged (or already published) zip, moves the zip into the published folder, and updates `index.json`. This is the only path that makes a version visible to the phone.
- Secrets: server host, port, user, private key, the server's pinned host-key line (known_hosts), and target folder. Never echoed. Grindr files are never uploaded as workflow artifacts or committed.
- Any failed step fails the run (GitHub emails Nick). Re-running on the same version is idempotent.

### 6. Manager

- **Install source:** the manager uses its own installed APK as the mod for Install and Clone (it already is the mod), so whatever manager build Nick installs is what goes into Grindr and every clone. The mod link in `manifest.json` (upstream) is no longer used; the Custom install keeps its Grindr-bundle picker and drops its mod-file picker. *(Lead's call, kept unless Nick objects.)*
- **Server source:** settings for server base URL, user name and password, stored only in the manager's private storage (never in the shared settings file the patched Grindr reads). The Install and Clone screens list the published versions from the server's `index.json`.
- **Downloads:** HTTPS with normal certificate checks; verify the SHA-256 from the index, then re-verify Grindr's signature on every APK before patching.
- **Baking the table:** when patching (install or clone), the manager takes the table from inside the downloaded zip (or, for the Custom install and patching the Grindr already on the phone, the mod's own built-in table for that version) and puts it into the patched app so the mod finds it at launch without the manager running. The table's version code must match the APKs. Refuse to patch a Grindr version with no table.
- **Which copy wins:** at launch the mod uses the higher table revision of the baked table and its own built-in table for that version (equal revisions are identical by construction).
- **Split selection:** install `base.apk`, the processor-type and screen-density splits matching the phone, and every language split, instead of every split in the bundle. *(Lead's call: a bundle may carry splits for several processors, and installing mismatched ones can fail; language splits all stay so a later language change on the phone keeps working.)*
- The existing "Custom" install (pick a bundle file) and the option to patch the Grindr already installed on the phone remain.

## Build order

Each stage is usable on its own:
1. Tables + hooks on keys + loader, with a hand-checked 26.0.1 table (zero behavior change).
2. Scanner with recipes validated against 26.0.1; first migration run on 26.28.0.
3. Bundle script (three sources, checks, repack, SFTP upload, `index.json`).
4. Manager: own APK as the mod, server download, table baking, split selection.
5. GitHub automation.

## Left to the builder

- Exact JSON schemas (table, fingerprints, report, `index.json`, bundle note) and key naming.
- The recipe file format (a small Kotlin DSL or a data file), as long as recipes are reviewable text in the repo.
- Which features make up a fingerprint and how matches are scored, within the uniqueness, margin and determinism rules above.
- How the table is carried inside the patched app (e.g. an asset added to the embedded module copy, or a file in the patched base APK), as long as the mod finds it without the manager running.
- How apkeep is installed in CI and the bundle script's language.
- Server folder layout and file naming.
- Wording and placement of new manager settings and dialogs (plain language).

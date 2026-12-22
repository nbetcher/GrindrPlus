# GrindrPlus architecture (as of 2026-12-18)

This describes the fork `nbetcher/GrindrPlus`, branch `connection-layer` (local, not pushed). One APK is both the
**manager app** and the **mod** (an Xposed/LSPatch module injected into Grindr). Detailed designs and plans live in
`docs/superpowers/specs/` and `docs/superpowers/plans/`; this page is the map.

## 1. Big picture

```
 GitHub (public repo)                    Nick's download server               Phone
 ┌───────────────────────────┐           grindrplus.v6.rocks/grindr/          ┌──────────────────────────────┐
 │ daily scan workflow       │  PR with  (public, static, read-only)          │ Manager app                  │
 │  apkeep → bundler checks  │  table +  ┌──────────────────────────┐         │  reads signed index.json     │
 │  → scanner → PR (draft if │  report   │ index.json (signed list) │ ◄─HTTPS─│  downloads grindr-<code>-r<n>│
 │    startup names missing) │ ────────► │ index.sig.json           │         │  checks hash, size, Grindr's │
 │ Nick merges = approval    │           │ grindr-<code>-r<n>.zip   │         │  signature on every APK      │
 │ publish workflow:         │  one tar  └──────────────────────────┘         │  bakes table into base.apk,  │
 │  prepare → sign → upload  │ ────────► (atomic upload over SSH)             │  patches with LSPatch,       │
 └───────────────────────────┘                                                │  installs (or clones)        │
                                                                              │ Mod inside Grindr            │
                                                                              │  loads the name table at     │
                                                                              │  launch, hooks by key        │
                                                                              └──────────────────────────────┘
```

## 2. The mod: one build, many Grindr versions
- **Name tables.** Every Grindr-specific name (class, method, field, argument position, readable class, text)
  is a **key** (constants in `core/grindr/K.kt`). A per-version table maps keys to names:
  built-in tables in `app/src/main/resources/grindrplus/tables/<versionCode>.json` — 149389 (Grindr 26.0.1) and
  201109 (Grindr 26.28.0) — plus a table baked into the patched Grindr at install (`assets/grindrplus/name-table.json`).
  At launch (`NameTableLoader`) the higher revision of baked vs built-in wins; no table → the mod stays off with a
  plain message.
- **Gating.** Each table lists, per feature ("owner"), the keys it needs (`features`). `HookGate` switches off only
  the features whose keys are missing; `core` keys missing → whole mod off. Keys marked `optional` never switch a
  feature off (their code guards with `GrindrNames.has`). **Either groups** let a feature be satisfied by the 26.0.1
  name *or* its 26.28.0 replacement (e.g. a removed getter vs the field Grindr now reads directly).
- **Schema 2.** Tables that need newer code (either-groups picking a non-first member, or text entries) are stamped
  `schema: 2`; older builds refuse them, so an old build can never run a 26.28.0 table. The 26.0.1 table is schema 2
  as well, because it holds two hand-set texts (`location.exploreProvider`, `location.mapProvider`): builds made
  before schema 2 must be updated.
- **Version-specific code paths.** Code picks the old or new path by which names the table resolves, so 26.0.1 runs
  exactly as before. Examples: the bundled-SQLite database path (26.28.0 swapped Grindr's database engine; the mod
  talks to Grindr's own natives, only on the pinned files, one connection at a time — never a second SQLite copy),
  the roles header (see §6), startup guards (`Guard.step`) so a missing name before startup can't stop the mod.
- **Status.** On 26.28.0 the names for core and most features are found. Some features are switched off there, among
  them Profile details, Quick block, Quick reply from notifications and Unlock Explorer; the full list is under
  "Switched off on this version" in `tools/scanner/data/201109/report.md`. Nine were rebuilt for it: Chat terminal,
  Expiring media, Disable boosting, Disable shuffle, Notification alerts, the old-version upgrade dialog, video
  calls, Online indicator and the Assignments interceptor.
  Three of them only partly:
  - Disable boosting hides what still exists (Grindr removed the radar boost button and the side menu).
  - Online indicator moves the cut-off only (its flag and "Online now" parts are gone in Grindr).
  - Expiring media: reopening a used-up photo or video from the saved copy still needs a phone check.
  Disable shuffle has nothing to switch off there (Grindr removed shuffle). On 26.28.0 the Assignments interceptor
  hooks the network library's "run the call" step instead of adding an interceptor (`hooks/okhttp/`).
  Design and plan: `docs/superpowers/specs|plans/2026-12-18-grindr-26-28-redesigned-features*`.
  - **On-device, 26.28.0 is blocked by Grindr’s pairip (Play Integrity) protection, added in that version;**
    the mod can’t launch there. The name/hook work is still validated statically. See `docs/grindr-26.28.0-pairip.md`.

## 3. The scanner (`tools/scanner`) — making tables
- Reads a Grindr bundle's DEX directly (dexlib2) and resolves each catalog key (`tools/scanner/catalog/keys.json`)
  with **recipes** (`tools/scanner/recipes/<area>.json`): conditions on strings, Retrofit annotation values,
  `toString` labels, types, constructor stores, getters, positions, parameter names (reference at the top of
  `recipe/Conditions.kt`). A recipe resolves only on exactly one match; unsure means unresolved.
- **Pins** (`tools/scanner/data/<code>/pins.json`) are names set by hand, always cross-checked; `pin-only` keys
  are always hand-set. **Fingerprints** allow a strict similarity fallback, but shipped tables never use it.
- Output per version: `table.json`, `fingerprints.json` (texts hashed, no Grindr strings), `report.md`. The report
  also lists each found method whose class has more methods with the same name (a hook by name attaches to all).
- Proof: `BaselineRecipesTest` requires every recipe to give exactly the 26.0.1 name on the reference bundle.

## 4. The bundle tool (`tools/bundler`) and publishing
- Commands: `fetch` (apkeep/APKPure), `phone` (adb), `file`, `latest`, `prepare`, `index-add`, `index-sign`,
  `index-verify`, `help`. Exit codes 0 done / 1 couldn't / 2 refused; one plain line on failure.
- **Checks:** every APK must be signed by Grindr's official certificate (SHA-1 `823f5a17…`), right package,
  right version, processor part present.
- **Bundle zip** `grindr-<versionCode>-r<tableRevision>.zip`: Grindr's APK files **copied byte for byte — never
  opened, changed or re-signed** — plus `name-table.json` and `bundle-note.json` (file checksums). A corrected
  table = new revision = new file name (the server caches non-JSON files for days).
- **Server layout** (`/grindr/`): `index.json` (schema 2: versions with name, code, tableRevision, file, size,
  SHA-256), `index.sig.json` (Ed25519 signature over the exact index bytes, with keyId), the zips.
- **Workflows:** `grindr-scan.yml` (daily: version newer than the newest finished table → fetch, check, scan → PR;
  draft with a plain title if startup names are missing; publishes nothing). The scan job can only read the repo; a
  second job, which runs nothing downloaded, opens the PR. Names found only by similarity are hints in the PR text,
  never in the table. `grindr-publish.yml` (on merge of a table change, or by hand) first runs the table tests, then:
  1. *prepare* — no secrets; runs apkeep + `bundler prepare`; skips tables missing startup names and
     versions that can't start when patched (201109 and newer, unless ticked by hand); zips kept in the Actions cache
     (never artifacts), deleted after the upload, or after a day when the run failed;
  2. *sign* — environment `index-signing`, secret `INDEX_SIGNING_KEY` only; verifies the current server index,
     adds entries, signs. A missing index stops the run unless "First publish" was ticked;
  3. *upload* — environment `production`, secret `DEPLOY_SSH_KEY` only; re-verifies signature + sizes + hashes, and
     that the server's index is still the one the sign job read;
     one atomic `tar … grindr | ssh deploy@grindrplus.v6.rocks` with the pinned host key.
  No job holds both keys; the apkeep job holds neither. Actions pinned to commit SHAs.
- Server facts and one-time setup: `docs/server-setup.md`.

## 5. The manager app
- **Install / Clone / Custom:** download from the server (address prefilled `https://grindrplus.v6.rocks/grindr/`,
  public, no password), verify the **signed index** with the public key built into the app
  (`tools/release/index-signing.pub.pem` → `BuildConfig.INDEX_SIGNING_KEY`; placeholder = refuses everything),
  check size + SHA-256, check Grindr's signature on every APK, pick only the splits the phone needs, **bake the
  table** into `base.apk`, embed the manager's own APK as the mod (LSPatch), sign, install. Grindr's main APK is
  changed and re-signed only here, on the phone, for non-root installs; LSPosed (root) leaves Grindr untouched.
- Server settings live only in manager-private storage, never in the settings file Grindr can read.
- Release signing of the manager itself: Nick's keystore on his PC (password window in Gradle).

**The background service** (`bridge/BridgeService.kt`; rules in `ServiceRules.kt`, carried out by `ServiceKeeper.kt`)
- **What starts it:** the phone starting, an update of GrindrPlus, opening GrindrPlus, Grindr connecting or coming to
  the front (at most once a minute), and the regular check.
- **The check** runs about every 15 minutes, only looks and starts, and each one sets the next. After either stop below
  none is set until that stop ends: the first check that finds the stop is the last. It is an exact alarm
  because Android lets one start a foreground service from the background, which a scheduled job may not. It doesn't
  wake a sleeping phone: it then runs when the phone is next awake. Where Android refuses exact alarms, an ordinary one
  is set and the log says that the service may not come back by itself.
- **The switch** "Keep GrindrPlus running" (`keep_service_running`, on by default; an unreadable settings file counts as
  on). Off: no start with the phone or after an update, and no check. Opening GrindrPlus still brings the service up,
  because its screens bind it, and Grindr still starts it when it needs it. Switching off doesn't end a running service:
  GrindrPlus stays bound to it, so it and its notification stay until Android ends it.
- **"Stop"** in Android's list of active apps (Android 13+) keeps the service off until GrindrPlus is opened, Grindr
  comes to the front, or the phone restarts (exceptions: known limits below). An update or a reconnect in the background
  doesn't end it: a Grindr that is still running can connect to the service again, but without the permanent
  notification and without the check bringing it back. "Stop" is recognised by the text Android writes for it ("fully
  stop").
- **Force Stop:** Android drops the check and starts nothing by itself. A Grindr that is still running can connect to
  the service again; the same rule as for "Stop" then holds, with the same exceptions. If no Grindr connects, a restart
  of the phone doesn't start the service either: Android waits until an app is opened. A Force Stop is recognised by
  "due to from pid" in Android's text. A phone maker's app killer can look the same and then counts as one too.
- **Saved state:** the manager's private preferences `service_keeper`: `stopped` ("Stop" or Force Stop; kept because
  Android soon drops its own record), `cleared_at` (a stop from before this time no longer counts), `cleared_in_boot`
  (the phone's restart count at that moment) and `last_logged` (the newest exit already in the log). A boot message only
  counts when that restart count has changed, because Android 15 and newer also send one when an app leaves the
  force-stopped state, and that must not undo a Force Stop.
- **In the log** (Android 11+): each time the service is created, a line for every end of the manager's process that isn't
  there yet, five at most, such as `Service ended 2026-12-22 03:12: Android needed memory (reason 3, importance 125)`.
- **Known limits:** a Grindr patched before this version doesn't say that the user opened it, so after either stop open
  GrindrPlus once. After either stop, a Grindr that is still running can bring the service back fully, with its
  notification, when GrindrPlus wasn't running at the moment of the Force Stop (Android then
  notes nothing), or on Android 8 to 10 (no such notes there). If a newer Android words its text for "Stop" or Force
  Stop differently, that stop counts as an ordinary kill and the service can come back. Android always shows the app's
  own name in a notification's header, also while disguised. With the switch off, opening GrindrPlus right after a stop
  can leave the service without its notification until Grindr is opened. Some phone makers' own app killers can still
  stop the service.

## 6. Connection layer and behaviour features
- Settings changed inside Grindr are saved in the outbox file (`files/grindrplus_outbox.jsonl`) and laid on top of the
  saved copy at every start, until the manager has them. A change waiting there wins over one made to the same setting
  in the manager in the meantime.
- `IBridgeService.getBridgeVersion()` (now 2; 0 = older manager): new AIDL calls go at the end and raise the number,
  and the mod checks it before using them.
- `core/GrindrSession.kt` is the one way to ask Grindr for the logged-in profile id and login token.
- "Reset local database on next start" runs once per wish: `reset_database_request` (a number from the manager) is
  compared with `files/grindrplus_reset_done`.
- **Feature flags** are only changed while "Feature granting" is on.
- **Profile pages:** the forced "ExplicitImages" flag makes Grindr's page builder wait for a server request on every
  draw. `hooks/profile/ExplicitImagesSetting.kt` gives the value Grindr already holds first and loads the settings once
  per account in the background. Grindr makes a new settings repository per screen, so all of an account's
  repositories share one value holder. `hooks/profile/SlowPages.kt` (always on) logs which step a page waits at when it is
  still empty after 8 s.
- **Refused messages** (`hooks/chat/SendErrors.kt`, always on): when the server refuses a message sent over the live
  connection, a toast says why. Information only; at most one profile lookup per person per 10 minutes. Grindr's Retry
  reuses the message's ref: refused again later, it is explained again.
- **A profile that can't be loaded:** `hooks/profile/ProfileFailures.kt` notes why Grindr's lookup failed, so "may have
  blocked you" is only said when the server answered without the profile, not when there was no connection.
- **Keep Alive WebSocket** (off by default): when Grindr leaves the screen, the mod holds back only the "app went to
  the background" step of Grindr's own connection watcher, for the chosen minutes (±10%). Grindr keeps the connection
  itself; at the end the held step runs and Grindr disconnects its own way. The mod never closes or reopens anything.
- Manager link (AIDL bridge), outbox, paced server-call line (`ServerCallLine`), caller lock, analytics removed,
  block alerts.
- **HumanDelay** (`core/connections/HumanDelay.kt`): every wait has a steady per-install, per-place pace with
  ±15% variation per call, so no single timing pattern marks GrindrPlus users. The pace comes from a random seed
  Grindr never sees (`DelaySeed`): the manager makes one, bakes it into every app it patches
  (`assets/grindrplus/delay-seed`) and reuses the installed app's seed on a re-patch. An app that was never
  patched (LSPosed) keeps its own seed file in Grindr's data.
- **Enable unlimited on 26.28.0:** Grindr removed the roles getter; the mod rewrites the `L-Grindr-Roles` value
  inside each request Grindr's auth-header interceptor builds (found by shape, replace-only, never adds), and the
  mod's own client reads Enable unlimited's real on/off setting (one switch).
- **Sort grid by distance:** the server mixes a "my type" block into the grid. The mod reorders pages by distance.
  Every page keeps the number of profiles the server sent. Each page Grindr asks for is shown at once; in the
  background the mod fetches up to 3 pages ahead with Grindr's own request (only the page number changed), one at
  a time, spaced by `HumanDelay.pause("grid.readAhead", …)`. Pages already fetched are answered without a second
  request, and no profile is lost or shown twice. Each grid (its settings without the page number) has its own
  state; a page asked out of turn makes that grid pass through as the server sends it. After 2 minutes without a
  page the background work stops. 26.28.0 does this in the grid service call, 26.0.1 in the Assignments
  interceptor (which must be switched on there).

## 7. Rules that hold everywhere
26.0.1 behaviour never changes; unsure means unresolved; no similarity names in shipped tables; Grindr names only
via the name table; no Grindr code or text in the repo beyond class/member names; tests written during work and
run once at the end; nothing pushed without Nick's OK; no AI attribution in commits; plain wording for anything
Nick sees; never ask Nick to verify Grindr internals (independent reviewers do that).

## 8. Open work (2026-12-18)
- Nothing here has run on a phone yet. Phone checks: startup and database on 26.28.0, Enable unlimited, Store tab,
  the nine rebuilt features (list in the redesigned-features design, "Phone checks"), and the grid (loads at once,
  sorted, far blocks pushed down, no repeats after refresh or coming back).
- Nick's one-time setup before the first publish (`docs/server-setup.md`), then push with his OK.
- Release builds stay without R8: the mod's classes are called by reflection from inside Grindr, and the bundled
  LSPatch jar makes R8 fail.
- Known small gap: a background grid read already sent isn't stopped when its round ends.
- 26.0.1 table revision 6: 14 names taken from the original code were removed because they don't exist in 26.0.1.
  None was doing anything there: SafeDK, "teleporting", one ad event and the album "is valid" check are gone from
  Grindr; the album-message "viewable" and cached-profile "partial" getters are older duplicates of names the mod
  already hooks; Grindr's shared-album summaries no longer carry the album's name and dates (the full album does).
- Install work files are kept in the manager's private no-backup folder (`StorageUtils.installFolder`).

# Grindr 26.28.0 support: design

Date: 2026-12-17. Status: revised after the plan review (`.superpowers/sdd/.../2628/plan-review.md`, 7 important + 12 minor applied) and Nick's answers of 2026-12-17 (see "Decisions"). Ready for builders.
Builds on: `docs/superpowers/specs/2026-12-17-grindr-version-migration-design.md` (name tables, scanner, pins).
Evidence (research, not repeated here): `.superpowers/sdd/2026-12-17-grindr-version-migration/recon-2628.md` and
`.superpowers/sdd/2026-12-17-grindr-version-migration/2628/{core,database,libraries,split}.md`.
Build plan: `docs/superpowers/plans/2026-12-17-grindr-26-28-support.md`.

## Intent

GrindrPlus should work on Grindr 26.28.0 (version code 201109), with everything done in one round ("everything at
once", Nick's choice). The only exceptions are the parts Grindr redesigned; those wait for a later round. Today on
26.28.0 the mod is off: 87 names are found by recipe and 5 were set by hand, out of 354.

## In plain words (for Nick)

- **Why the mod is off on 26.28.0:** Grindr removed two small "read this value" methods (the login token and the
  roles text). The values are still there, in fields Grindr now reads directly. The fix lets the mod use either
  the old method or the field. On 26.0.1 it keeps using the method, exactly as today.
- **A second start-up problem found while designing:** the signature-spoofing code runs before everything else
  and names three Firebase classes and one photo-SDK method that don't exist on 26.28.0. The first missing one
  stops the mod from loading at all. Each of those hooks must be able to fail on its own without stopping start-up,
  **and the two calls that run them (in the mod's loader, `XposedLoader`) are wrapped the same way**, so nothing
  before the mod attaches can throw it off (review fix I3).
- **A safety problem:** on 26.28.0 the mod's database code would open Grindr's database with the phone's own
  SQLite, a second copy next to Grindr's. That can damage the file, and on 26.28.0 Grindr reacts to some damage
  by deleting its database (chats, blocks). It hasn't happened only because the mod is off. This is fixed first,
  before the mod can turn on. **So that an older installed copy of the mod (which lacks this fix) can never pick
  up a 26.28.0 name table from your server and turn on with the unsafe path, any table that needs this round's new
  features is stamped "version 2"; older builds refuse a version-2 table, and no 26.28.0 table is published to
  your server until you confirm (review fix I6).**
- **After this round (estimate, nothing run on a phone yet):** start-up, location features, anti-block with
  block alerts, unlimited albums, feature granting, online indicator, chat terminal, expiring media, saved
  phrases, chat indicators, profile views, ban management, profile command, unlimited profiles (without the old
  browse-grid parts), disable updates (without the "old version" dialog), disable analytics, the database
  commands. Enable unlimited too: the roles leak that held it back is now closed without any timing gap (see "For Nick: roles gap" below), as long as the renamed okhttp pieces it needs are found.
- **Stays off on 26.28.0:** your five deferred features, plus three more Grindr redesigned: Profile details (most
  of it), Unlock Explorer and probably Quick block.
- **26.0.1 does not change.** Every new code path runs only where the old name is missing, and checks prove the
  26.0.1 names are byte-for-byte what they are today.

## Scope

**In:** every feature on 26.28.0 except those below; the shared tool changes they need; the database read path
for Grindr's new SQLite build; a built-in 26.28.0 table, shipped only when the start-up names are complete and
Nick has confirmed the names set by hand.

**Out (wait for the redesign round):**
- Deferred by Nick: Disable boosting, Disable shuffle, Notification alerts, the Disable-updates "old version"
  dialog, Video calls.
- Found redesigned during research (the screen data they hook is gone on 26.28.0, not renamed): most of Profile
  details, Unlock Explorer, probably Quick block, Unlimited profiles' old browse-grid parts (cascade cache,
  "disable swipe"), Enable unlimited's chat-paywall hook (Grindr's own models now always print "not paywalled"),
  the upsell bar `show` hook.

**Not touched this round (lead's call):**
- Keep Alive WebSocket: the hook is switched off in the mod itself (commented out in `HookManager`), on 26.0.1 too.
- The okhttp part of SSL unpinning: a debug-build tool that runs before the name table loads, so it can't use
  table names. It only gets guarded so it can never stop start-up.
- The favourite command's local copy: the table it writes doesn't exist on 26.0.1 either.
- `core/CoroutineHelper.kt`: unused, left as is.
- The bundler, the manager install flow and the workflows: unchanged, except one thing: `BakeNameTableStep`, the bundler's `Publish` and `BundleVerifier` learn to accept name-table schema 2 (so newer tables install on new builds and older builds refuse them).

## Rules for this round

1. **Unsure means unresolved.** A wrong Grindr name is far worse than a missing one. A recipe resolves only on
   exactly one match. A 26.28.0 name set by hand needs two independent pieces of evidence (for example a printed
   label plus a caller), written in the pin's reason, and is marked "to be checked by Nick". **The scanner's
   "closest look-alike" fallback never reaches anything that ships (review fix I1): the committed 26.28.0 table
   and the second-sample test are built without `--previous`, so no look-alike is ever committed; packages still
   run a with-`--previous` scan to report what the fallback would add, as evidence, but nothing from it is
   accepted without a pin and two anchors.** No `{"namePrefix"}` condition is added this round (lead's call);
   okhttp/Retrofit classes are found by recipe only where exactly one class matches on both versions, else by
   per-version pins.
2. **26.0.1 must not change:** see "How 26.0.1 stays unchanged".
3. **A redesigned part stays off.** No hunting for look-alikes of a class that is gone.
4. **Prefer skipping over rebuilding** for small or cosmetic parts of a hook: the key becomes optional and the
   code checks `GrindrNames.has(...)` first.
5. No Grindr code or text in any repo file beyond class/member names and the kinds of text recipes already use
   (API paths, printed labels, header names, Grindr's database file and table names).

## The design

### 1. "Either of these names" (scan-time choice)

Some names became fields where 26.0.1 had a getter (or setter). The catalog gets an optional top-level list
`either`; each group names an owner list and two or more keys in preference order, the 26.0.1 name first:

```json
"either": [
  {"keys": ["usersession.userSession.authTokenFlow", "usersession.userSession.authTokenFlowField"], "owners": ["core"]}
]
```

- **The scanner decides while it builds the table.** For each group and owner, the table's `features` lists only
  the first member that was found; if none was found, it lists all members (so the owner stays off). One shared
  function (`Features.of`) builds `features` for both the table and the report.
- **Every checker stays as it is:** the mod's gate (`missingFor`, `coreReady`), the GrindrPlus app before install
  (`BakeNameTableStep`), the publish tool and the scan workflow's core check. Only the scanner's table and report
  writers, and the app test that checks the built-in tables, learn the either rule. **A new wrinkle this round
  (review fix I6):** the either rule and the new `text` kind are harmless to *read* on older builds, but a 26.28.0
  table also needs this round's new code (the bundled-database safety fix). So a table that uses any of this
  round's new features is stamped `"schema": 2`, and builds compiled before this round refuse a version-2 table
  (see section 8). Tables that use none of them stay `"schema": 1` and install on old builds as before.
- **Catalog checks:** members exist, aren't optional, each group owner is an owner of every member, a key is in
  at most one group per owner.
- **Code side:** the code tries the first name and falls back to the next, the same order the scanner used.
  Helpers: `GrindrNames.firstResolved(...)` and `GrindrValues.read/write(obj, getterKey, fieldKey[, value])`.
- **Safety:** each getter key's recipe becomes "the getter that returns that field" (`returnsField`). Where the
  getter is gone, that matches nothing, so a look-alike method can never beat the right field.
- **New recipe condition** `{"readBy": "<method key>"}` (field): the field that method reads, directly or through
  a one-line getter (called on the class or an interface it lists). It finds the token and roles fields from
  Grindr's own header code on both versions (26.0.1 `D`/`p`, 26.28.0 `B`/`n`).
- **Where the rule is used now:** 8 groups that only read or write a value (core.md 1.2 and 3.1): token, roles,
  the two server-notification values, the two paywalled-album values, the two profile timestamps. Getters the
  mod *hooks to change their result* (album "viewable", expiring-media counters, MPU flags, tap "viewable") get a
  group only after their package has a checked replacement hook (section 5).

### 2. Start-up on 26.28.0

- New field keys `usersession.userSession.authTokenFlowField` and `.rolesStringField` (core). `Interceptor.kt`
  reads the method if its key is resolved, else the field; the token flow's `getValue()` still exists.
  `features.core` on 26.28.0 then needs nine names, all found (five by D3's hand-set pins, which Nick still has to
  confirm).
- **Nothing before the attach hook may stop start-up.** `spoofSignatures` and `sslUnpinning` run in
  `XposedLoader.handleLoadPackage` before the hook that starts the mod. On 26.28.0, `FirebaseInstallationServiceClient`,
  `ConfigRealtimeHttpClient` and `firebase.messaging.Metadata` don't exist by name and `ly.img.android.c` has no
  method `d` (checked with `scanner show`). Each hook inside those functions gets its own guard (log and skip),
  **and the two calls in `XposedLoader` are themselves guarded, with the attach hook registered first, so a class
  named as a call argument or a clone-only hook can't throw out of `handleLoadPackage` either (review fix I3).
  Before attach the mod's logger isn't up, so these guards log through the Xposed log; the guard also swallows a
  throwing log call.** The skipped spoof hooks are a phone check (login, notifications), not a code task this round.
- **Enable unlimited and the roles text — the gap is closed (Nick's instruction 4; the full design is section 2.9).**
  On 26.0.1 the mod hooks the roles getter to return the empty list; that is gap-free because every sender of the
  roles header reads through the hooked getter. On 26.28.0 there is no getter. Rather than reset the field after
  each roles update (which left a cross-thread window), the mod substitutes the roles value at the two points that
  actually send the header to Grindr, mutating no shared field: it rewrites the `L-Grindr-Roles` header on the
  request that Grindr's own auth-header interceptor (`umf.a`, the 26.28.0 twin of 26.0.1's `zr.c.a`) produces, and
  it makes the mod's own HTTP client send `[]`. The internal roles field keeps the faked roles, exactly as on
  26.0.1, so unlimited features still unlock. **Default on 26.28.0: Enable unlimited runs via this mechanism when
  its keys resolve; if the okhttp request-builder members it needs cannot be settled, it stays off — a table-level
  choice, never code (section 2.9, "For Nick: roles gap").**

### 2.9 Enable unlimited: the roles gap, closed (Nick's instruction 4)

**The task.** Enable unlimited fakes the account's roles so the app unlocks paid features, but it must not let
those faked roles reach Grindr's server (the server would see roles it never granted and could reconcile). On
26.0.1 this is achieved by hooking the roles getter `userSession.D()` to return `[]`: every piece of code that
builds the roles header obtains roles through that getter, so the header is always `[]`, while the roles *field*
still holds the faked roles for the app's own feature gates. Gap-free. On 26.28.0 there is no getter — Grindr's
code reads the roles string field directly — so the old hook has nothing to bind to. The earlier draft reset the
field to `[]` right after each roles update, which both blanks the field for the internal gates and leaves a
cross-thread window in which one request could still carry faked roles. That is the gap.

**What actually sends roles to Grindr (evidence, both bundles, `scanner show`/`find`).** Exactly one method on
each version holds the `L-Grindr-Roles` string: 26.0.1 `zr.c#a`, 26.28.0 `umf#a`. Both classes *implement okhttp's
`Interceptor`* and both have a `(Request) → Request` method that returns the request with the auth headers
(`Authorization`, `L-Grindr-Roles`, `L-Device-Info`, …) added. So Grindr's own client sends roles from exactly
one place, and the mod's own HTTP client (`core/http/Interceptor`, its own bundled okhttp) sends them from its own
`modifyRequest`. Those two are the only senders — and they are the same two as on 26.0.1 (the getter's caller plus
the mod's interceptor). The field's other readers (`eku`, `xa0`, `l5f` on 26.28.0; `n90`, `a00` on 26.0.1) are
internal gates, not senders: if any of them sent roles to Grindr, 26.0.1 — which strips only the getter — would
already leak through them, and it does not. So covering the two senders is full coverage.

**The mechanism (substitute at the two senders; never touch the shared field).**
- *Grindr's own client:* on 26.28.0, hook `umf#a` (the auth-header interceptor's request-transform) with an AFTER
  hook and rewrite the `L-Grindr-Roles` header on the request it returns to `[]`. This happens at the one point
  the header is built, per request, on the calling thread, with no shared-state change, so there is **no window**
  and concurrent requests can't race. The roles field keeps the faked roles, so the internal gates behave exactly
  as on 26.0.1.
- *The mod's own client:* `core/http/Interceptor` already sets `L-Grindr-Roles`; when the roles getter is gone
  and Enable unlimited is active, it sends `[]` (its own bundled okhttp, the mod's own code — trivially gap-free).
  On 26.0.1 the getter hook already makes it send `[]`, so 26.0.1 is byte-for-byte unchanged.
- The `rolesUpdated` hook that fakes the roles for the internal gates is unchanged from 26.0.1 (it binds the exact
  `(List)` overload). The field-reset path is dropped.

**Keys and recipes.** Two new catalog keys, found by the same string anchor on both versions (verified unique):
`http.authHeaderInterceptor` (class, owner Enable unlimited) = the class holding the const strings `L-Grindr-Roles`
and `L-Device-Info` (26.0.1 `zr.c`, 26.28.0 `umf`); `http.authHeaderInterceptor.addHeaders` (method) = its method
holding `L-Grindr-Roles` (both `a`). The recipe anchors on the two Grindr header strings only — not on
`okhttp3.Interceptor`/`okhttp3.Request`, which are renamed on 26.28.0. Rewriting the header on the returned
request uses Grindr's renamed okhttp Request/Builder members, so it also needs P7's `lib.okhttp.request.newBuilder`,
`lib.okhttp.requestBuilder.header` and `.build` (registered in Task 1b). The roles `either` group's owners stay
`["core"]`; integration adds `Enable unlimited` **only when all of these keys resolved on 26.28.0** — a
table-level decision, not code.

**Why it is gap-free.** No shared field is mutated, so no thread can ever observe a transient faked-roles value;
the substitution is at the exact header-build step for every request on both senders; the coverage argument above
shows those are the only senders (the same set 26.0.1 already relies on). The internal roles field is left
exactly as on 26.0.1, so feature unlocking is unchanged.

**What remains (the only risk).** The Grindr-client half needs the renamed okhttp Request/Builder members
(`newBuilder`/`header`/`build`), which P7 resolves (`libraries.md` 1a) at medium confidence. If P7 cannot settle
them with evidence, the header rewrite can't be built, so Enable unlimited stays **off** on 26.28.0 (the roles
group owner stays `core`-only). That is a table-level outcome, costs nothing else, and 26.0.1 is unaffected either
way. Builders must also confirm (scanner/dexdump) that `umf#a` reads the roles field directly with no session
getter to hook; if a session getter turns up, hooking it is simpler and drops the okhttp dependency.

### 3. Database on 26.28.0

- **Step 0 (safety, lands before anything can turn the mod on):** keep the requery branch first and unchanged;
  detect Grindr's bundled SQLite also by `androidx.sqlite.driver.bundled.BundledSQLiteConnectionKt` (a name its
  native library fixes); remove the fallback to the phone's SQLite. Unknown engine means "database access off".
  The choice becomes a small pure function (`DatabaseEngine.choose`) with tests.
- **Read and write through Grindr's own copy:** the mod opens its own short-lived connection by calling the
  bundled library's native methods by reflection, on classes loaded by Grindr's class loader, so it is the same
  SQLite copy Grindr uses. Read-only for queries, read-write for writes, never "create"; 3000 ms busy wait; no
  journal changes or checkpoints; results go into a `MatrixCursor` so the existing cursor code is unchanged;
  insert/update/delete are built as SQL with `last_insert_rowid()` / `changes()`; insert returns -1 on error.
- **One lock, one connection, one thread** on this path only; every statement and the connection closed in
  `finally`; pointers zeroed after close. Before the first use of a file, check that the needed table is there.
- **Only the three pinned files are ever opened on this path** (`db.userFile`, `db.chatsFile`, `db.notesFile`,
  de-duplicated), never a name taken from the phone's database list — so the mod never becomes a second SQLite copy
  on some other library's file (review fix I7). The Database command may still *print* file names, but `/lts` and
  `/lt` open only the pinned files. A bundled-path call on the main thread is moved off it or refused, not merely
  warned about (the lock plus the 3000 ms busy wait can stall for seconds — review fix M8d). No `null` is ever
  passed to a native that expects a String, and no Java file handle is opened on these files (both drop SQLite's
  locks — review fixes M8a/M8b).
- **Names:** four optional class keys found by recipe (`db.bundledSqlite.driverNatives`, `.connectionNatives`,
  `.statementNatives`, `.libraryLoader`) and four optional hand-set **text** keys (`db.userFile`, `db.chatsFile`,
  `db.notesFile`, `db.notesTable`). A new catalog kind `text` (always hand-set); the scanner refuses a text pin
  that isn't in the app's code. On 26.0.1 all eight stay unresolved and switch nothing off.
- **Callers:** `DatabaseHelper` gains a `Place` (USER, CHATS, NOTES), `notesTable()` and `tablesByFile()`. Block
  alerts reads chats from CHATS; notes use NOTES and `notesTable()`; the Database command lists tables per file.
  On 26.0.1 every place maps to today's single file and `notesTable()` is `profile_note`.

### 4. Libraries and Retrofit annotations

- **okhttp inside Grindr is renamed** (26.28.0 `xxl`, `cfh`, `bfh`, `v8k`, `udg`, `hrq`, `brq`, `hjq`), and several
  members became fields or got new names. New class keys `lib.okhttp.*` (owner Assignments interceptor). Recipe
  first: okhttp's own library text plus `not inPackage` for each vendor copy the `find` shows (AppLovin, mbridge,
  ...), accepted only if it finds exactly one class on both versions; otherwise a per-version pin (no `namePrefix`
  condition — lead's call). **The member rewrite is in this round (lead's call C):** every renamed member
  (`addInterceptor`, `Chain.request`/`proceed`, `Request.url`/`newBuilder`, `Request$Builder.header`/`build`,
  `HttpUrl.encodedPath`/`host`, `Response.code`/`body`/`newBuilder`, the `MediaType` lookup, `certificatePinner`)
  gets its own member key, listed with its 26.0.1 literal and 26.28.0 value in the plan (Task 1b) and read
  field-or-method where needed; kept names stay literals. If any member can't be settled, Assignments interceptor
  stays off on 26.28.0. `AlbumBackup` reads the response code through the member key (not the literal `code()`,
  review fix M6) and checks `has()`, treating "unknown" as "not an HTTP response".
- **Retrofit:** class `lib.retrofit.retrofit` and its `create` method (`ntq` / `a` on 26.28.0): recipe if one is
  unique on both versions, else hand-set pins. Annotation keys `lib.retrofit.get/post/put/delete` are found by
  recipe with one new condition `{"usedAsMethodAnnotationValue": "<path>"}` (class): the annotation type some
  method carries with exactly that path. Service and endpoint recipes then use `{"key": "lib.retrofit.post"}` as
  the annotation type, which the scanner already supports. `RetrofitUtils` reads these names from the table.
- **Other library names:** Kotlin/kotlinx internals get no recipes (no safe anchor); the parts that use them are
  skipped where missing. GMS map classes are missing from 26.28.0's code, so the teleport map picker falls back
  to typed coordinates. `AlertDialog$Builder` is missing by name, so Feature granting's dialog part gets a key or
  is skipped. Missing Firebase/Crashlytics internals in Anti-detection are skipped.

### 5. Getters the mod hooks to change a value

Where 26.28.0 has no getter left (album and tap "viewable", expiring-media counters, MPU flags, the full-screen
paywall content), the new path either overwrites the field after the constructor (only where the package checked
that Grindr builds the object through a constructor) or the part is skipped as optional. The either group for such
a pair is added only with that check written in the package's hand-off.

### 6. Renamed "readable" classes

About 11 readable class keys (album and tap models, `profileWithPhoto`, ...) were renamed on 26.28.0, and
`chat.chatArgs` moved package. **Nick's answer 2: find them by the text they print about themselves — and keep the
catalog kind `readable` (review fix I5).** Only the recipe changes: a recipe on the class's own printed text (for
example the class whose `toString` starts with its old name), which still gives the exact old name on 26.0.1. The
scanner already accepts a `class` recipe on a `readable` key, so no kind change is needed; keeping `readable` is
also what keeps the "closest look-alike" fallback switched off for these keys (it never runs for `readable`). No
catalog or 26.0.1 kind change, so there is nothing for integration to undo.

### 7. How 26.0.1 stays unchanged

- Code: `if (GrindrNames.has(oldKey)) <today's path> else <new path>`; `GrindrValues` tries the getter first.
- Either groups list the 26.0.1 name first, so 26.0.1's `features` for existing owners keep today's keys.
- Every literal that became a key (okhttp, Retrofit, GMS, androidx) gets a 26.0.1 pin equal to the old literal; a
  script pairs each removed literal with its key and checks they match.
- The 26.0.1 table is rebuilt from its pins (revision 3); keys that don't exist on 26.0.1 are optional and stay
  unresolved there.
- `BaselineRecipesTest`: every recipe still gives exactly its 26.0.1 pin, and keys that don't exist on 26.0.1 must
  stay unresolved.
- Database: requery is still tried first, byte-for-byte as today.

### 8. Release gates for the built-in 26.28.0 table

`app/src/main/resources/grindrplus/tables/201109.json` is written only when (a) every core name is resolved,
(b) the database step 0 is in — grep finds no phone-SQLite path (`FrameworkHandle` **and** `SQLiteDatabase` gone
from `DatabaseHelper.kt` / `core/db/**`, review fix M8e), (c) Nick has confirmed the hand-set names (the END gate,
Nick's answer 6). Pins Nick hasn't confirmed are left out of the shipped table (their features stay off). **The
file is written only after Task F's code review passes (review fix M9), so no commit ever carries an unreviewed
bundled-database path; it is stamped `"schema": 2`; and it is never published to the Grindr server while a
pre-round build could still install it (review fix I6).** A test checks every built-in table is start-up complete.

## How the work is split

A one-time mechanical split of the three recipe files into 12 area files (plus a new `database.json`), then two
infrastructure tasks on disjoint files (review fix M12): **1a** the scanner (either rule, two new conditions, the
`text` kind, with no `namePrefix`) and its tests; **1b** the app helpers, the database step 0, the schema-2 guard
across the mod/manager/bundler, the test-rule updates, and registering the planned keys. Then eight packages with
separate files on up to five builders at once (Nick's answer 5), then one integration step that alone edits the
shared files (catalog, recipes, `K.kt`, pins, the 26.0.1 table) from each package's hand-off, then all tests once
and two reviews — and only after the code review passes is the 26.28.0 built-in table written. Details: the plan.

## Left to the builders

- Exact recipe conditions per key, within the rules above.
- Whether a hooked getter gets an "overwrite after constructor" path or is skipped.
- Field-key names (plain property name when free, `…Field` when a method key already has it).
- Exact helper and test names beyond those in the plan.
- Wording of log lines (plain).

## Decisions (Nick, 2026-12-17)

All the questions the earlier draft left open are now answered; nothing here is still waiting on Nick except the
end-of-round name confirmation (item 6), which gates only whether the table ships, not what gets built.

1. **Database file and table names** (`db.userFile`, `.chatsFile`, `.notesFile`, `.notesTable`): set by hand per
   Grindr version in the name table (the `text` kind, checked for typos). Not in the mod's code.
2. **Renamed readable classes** (about 11): find them by the text they print about themselves. Keep the catalog
   kind `readable` — only the recipe changes (review fix I5), so the exact old name is still given on 26.0.1 and
   no look-alike fallback is enabled. Section 6.
3. **Profile details on 26.28.0:** run the parts that still work; the rest waits for the redesign round. The gone
   names are made optional so the working parts run. (Likewise Quick block: run what resolves, leave the rest.)
4. **Enable unlimited:** "plug that hole first somehow." Done — a gap-free substitution is designed in (section
   2.9); if the okhttp pieces it needs can't be settled, it stays off on 26.28.0 as a table-level choice. See
   "For Nick: roles gap" below.
5. **Agents and models:** up to 5 builders at once ("efficient, but not capped too much"); the standing 4-agent
   note is overridden for this run. Builders and fix helpers Opus 5.5 medium; other helpers Opus 5.5 high;
   reviewers Opus 5.5 xhigh; command-only helpers Sonnet 5.5 medium. Concurrent full-bundle scans capped at ~3.
6. **Hand-set names — confirmed at the END, before the table ships (unchanged gate):** D3's five start-up names
   (session class `h1y`, `isLoggedIn` = `u`, device info `q7a`, user agent `szx` and its method `a`) plus every
   new hand-set name this round adds (okhttp/Retrofit classes no recipe could settle, the four database names, the
   loader pin `mu4`, any other `lead (to be checked by Nick)` pin). Names Nick doesn't confirm are left out of the
   shipped 26.28.0 table, and their features stay off.

## For Nick: roles gap

Good news: the roles leak that kept Enable unlimited off on 26.28.0 can be closed with **no timing gap**, and
26.0.1 doesn't change at all. On 26.0.1 the mod stops the faked roles from reaching Grindr by intercepting the one
small "give me the roles text" method that every outgoing request uses. On 26.28.0 Grindr removed that method and
reads the value straight from a field, so there is nothing to intercept there — and simply blanking the field
(the first idea) both breaks the feature and leaves a split-second where a request could still carry the real
roles.

The fix instead changes the roles value at the exact moment each request's header is built, on both the paths
that send it (Grindr's own network code and the mod's own), and never touches the shared field. Because it acts
per request, on the thread that builds that request, there is no window and no race. The field keeps the faked
roles, so the paid features still unlock, exactly as on 26.0.1. We checked on the real app files that those two
paths are the only ones that send roles to Grindr (they are the same two 26.0.1 already relies on).

**The one caveat:** the Grindr-side change has to reach into Grindr's own networking code, whose pieces were
renamed on 26.28.0. We are fairly sure we can find them again, but it is the least certain part of this round. If
a builder can't pin them down with solid evidence, Enable unlimited simply stays off on 26.28.0 — a setting in the
name table, not a code change, and nothing else is affected. You'll see in the final report whether it ended up on
or off.

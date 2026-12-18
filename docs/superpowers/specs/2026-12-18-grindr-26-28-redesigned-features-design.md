# Grindr 26.28.0: the redesigned features, design

Date: 2026-12-18. Status: ready for builders. Nick asked to "implement all of it". The product questions at the end
have defaults, so builders don't wait for answers.
Builds on: `docs/superpowers/specs/2026-12-17-grindr-26-28-support-design.md` (either groups, pins, the rules of the
last round).
Evidence (research, not repeated here): `.superpowers/sdd/2026-12-17-grindr-version-migration/2628b/{chat,browse,notify,calls,assign}.md`.
Build plan: `docs/superpowers/plans/2026-12-18-grindr-26-28-redesigned-features.md`.

## Intent

These nine features should work on Grindr 26.28.0 (version code 201109) too: Chat terminal, Expiring media, Disable
boosting, Disable shuffle, Notification alerts, the Disable-updates "old version" dialog, Video calls, Online
indicator and the Assignments interceptor. On Grindr 26.0.1 (149389) they keep working exactly as they do today.

## In plain words (for Nick)

| Feature | On 26.28.0 after this round | What you get there |
|---|---|---|
| Chat terminal | **yes** | `/commands` work as before. Grindr renamed how a message is built, not where it is sent. |
| Expiring media | **mostly** | Photo bubbles always open, no countdown in the photo viewer. A copy of each photo is kept as soon as it shows up in the chat, and of each chat video you play (new switch "Save chat videos", on). Opening a used-up photo or video from the kept copy needs a phone check. |
| Disable boosting | **partly** | The boost button (grid, map, inbox), the roam button and the floating Right Now button are hidden. The side menu is gone in Grindr; its boost, roam and Right Now rows moved to the "Store & Profile" tab, and those rows are hidden there. |
| Disable shuffle | **yes (nothing to do)** | Grindr removed shuffle. The switch stays on and simply has nothing to turn off. |
| Notification alerts | **yes** | The repeat "turn on notifications" ask after chats and taps no longer shows. |
| "Old version" dialog | **yes** | Same dialog as before, only renamed. It is blocked again. |
| Video calls | **yes** | Video calls in chats where nobody has written yet. |
| Online indicator | **partly** | Your minutes setting works again, on one assumption about Grindr's server (see the phone check). |
| Assignments interceptor | **yes** (phone check needed) | Flag switches from the manager, and the grid clean-up (no upsell cards), work again. It hooks a different place than on 26.0.1, one where a network error can't turn into a crash. |

26.0.1 does not change: every new code path runs only where the 26.0.1 name is missing, and checks prove the 26.0.1
names in the table are exactly what they are today.

## Rules (same as last round)

1. **Unsure means unresolved.** A recipe resolves only on exactly one match. Every new 26.28.0 name in this design
   is found by a recipe; none is set by hand, so there is nothing for Nick to confirm by name.
2. **26.0.1 must not change.** Code picks today's body when the 26.0.1 name is in the table. Recipes give the
   26.0.1 values without pins. A new key that also resolves on 26.0.1 gets a 26.0.1 baseline pin.
3. **No similarity fallback in anything that ships.** Tables are built without `--previous`. Every study checked
   that the fallback adds nothing for these keys.
4. **Prefer skipping over rebuilding** for small or cosmetic parts: the key becomes optional and the code checks
   `GrindrNames.has(...)` first.
5. **No Grindr code or text** in the repo beyond class/member names and the kinds of text recipes already use
   (printed `label=` text, API paths, readable class names, okhttp's own messages).
6. **New waits** (none are planned) use the per-install `HumanDelay` API (`.superpowers/sdd/humandelay-report.md`).

## Shared changes (needed before the features)

### S1. An either group may name a newer key that doesn't exist on 26.0.1

The studies for Chat terminal, Expiring media and Online indicator pair each 26.0.1 key with its 26.28.0
counterpart in an either group (the feature switches on with whichever set is found). The Notification alerts study
found a problem: two shared tests treat every non-optional key as "must exist on 26.0.1"
(`CatalogConsistencyTest.notIn2601`, `BaselineRecipesTest`'s `notIn26`), and either members can't be optional. So
those groups would fail the tests even though they are correct.

**Change (tests only, plus the 149389 table script):** a key is "not in 26.0.1" when it has no 26.0.1 pin **and** is
either optional or a later (not first) member of an either group. Such a key must stay unresolved on 26.0.1, exactly
like an optional key. New check: every group's **first** member must have a 26.0.1 pin, so 26.0.1's `features`
list keeps today's keys. The mod, the manager and the bundler never read `optional` (checked), and the scanner's
own gate rule doesn't change, so nothing changes at run time.

With this, Notification alerts also uses either groups (the study's "alternative B"), instead of losing its gate.

### S2. New scanner condition `calledBy` (Video calls)

`{"calledBy": {"method": "<method key>", "paramCount": n, "returns": T}}` (C, M): the method found for that key
calls this method directly (C: some method of this class). `paramCount` and `returns` are optional filters. A plain
text is short for `{"method": text}`. About 30 lines in `Conditions.kt`, plus the reference line at the top of the
file and tests. It finds "the check the video-call button asks" from the readable exception the button builds.

### S3. Grindr's own `kotlin.Unit`

Grindr ships its own copy of Kotlin. To answer "done" for a skipped suspend call (Chat terminal: cancel the send;
Expiring media: skip the server refresh), the mod must return **Grindr's** `kotlin.Unit`, not its own. A small helper
`utils/GrindrUnit.kt`: `fun grindrUnit(classLoader: ClassLoader): Any?` finds the class `kotlin.Unit` in Grindr's
class loader and returns its one static field of its own type (named `a` on 26.28.0, `INSTANCE` on 26.0.1; found by
shape, not by name). Null if not found: then the feature part that needs it stays off.

### S4. Recipe files

`deferred.json` holds the recipes of four separate work packages. It is split (no recipe changes, byte-identical
scans) into `boost.json` (boost, home, shuffle), `notify.json` (`notifications.`, `update.`) and `calls.json`
(`chat.individualChatNavViewModel`), so builders edit separate files.

## Per feature

Values are "26.0.1 / 26.28.0"; `""` means "not on that version, stays unresolved". All checked with the real scanner
on both bundles (scratch catalogs), except the four `calledBy` keys, which need S2 first (their values come from the
full call lists in the dex).

### 1. Chat terminal

**What changed:** the JSON-text message (`ChatMessageMetaData` → `ChatMessageContent.body`) is gone. A typed
message is now `ChatOutgoingMessage` → `content` (`ChatOutgoingMessageContent`) → `body`
(`ChatOutgoingMessageBody`) → `text` (a plain String; null for non-text messages). Own id and other id are `long`
fields `senderId` / `recipientId`. Every sender still ends in one "save as Sending, then send" method (`ys7.i`,
reached through the send use case).

**Approach:** `if has(chat.messageHandler.sendMessage)` → today's body, unchanged (moved to `initOld()`). Else hook
the new send method BEFORE; ignore a null message (Grindr's own resume); read text; if it starts with the prefix and
`CommandHandler(ownId, otherId).handle(...)` takes it, return Grindr's `kotlin.Unit` (S3). Same id order as today.

**Keys** (8, each in an either group with the 26.0.1 key in brackets; no pins):

| key | kind | value | either with |
|---|---|---|---|
| `chat.outgoingMessageSender` | class | "" / `ys7` | `chat.messageHandler` |
| `chat.outgoingMessageSender.send` | method | "" / `i` | `chat.messageHandler.sendMessage` |
| `chat.outgoingMessageSender.send.message` | arg | "" / `0` | `chat.messageHandler.sendMessage.metaData` |
| `chat.outgoingMessage.content` | field | "" / `f` | `chat.messageMetaData.chatMessage` |
| `chat.outgoingMessageContent.body` | field | "" / `a` | `chat.chatMessage.content` |
| `chat.outgoingMessageBody.text` | field | "" / `f` | `chat.messageContent.body` |
| `chat.outgoingMessage.senderId` | field | "" / `c` | `chat.messageContent.sender` |
| `chat.outgoingMessage.recipientId` | field | "" / `d` | `chat.messageContent.recipient` |

Five helper anchors (`anchor.ct.*`) use only printed labels (`ChatOutgoingMessage(referenceId=` and so on) and the
constructor of `ChatMessageEntityWrapperInput`.

**Risks:** crash low (all in try/catch; `Unit` is what the method returns on success). Account: none new; one
difference, Grindr's "first chat sent" marketing event can still fire if a command is the very first message ever.

### 2. Expiring media

**What changed:** chat now runs on new tables and models ("chat v2"); the 26.0.1 classes are gone, but every step
exists in a new form. There is no separate expiring-video type: every chat video has a view limit.

**Approach** (`if has(chat.expiringImageBody.getUrl)` → today's body, unchanged, in `initOld()`; else the new path):
- *Bubbles:* before the photo bubble mapper (`bjc.a`) and the video bubble mapper (`pfy.a`) run, first note whether
  the message was already used up (its original views left is 0 or missing), then set the message body's
  `viewsRemaining` to unlimited, so bubbles always say "tap to view". Note messageId → mediaId. The message is the
  mapper input named by the optional `.map.message` key, else the input that holds the message body; if neither is
  found, one log line says the bubble part is off. Photos start saving here when the link is known (as 26.0.1 did;
  default, owner may change).
- *Photo viewer:* its data (`ExpiringImageMetadata`) gets a viewing time of one year (no countdown in practice, and
  safe from overflow when Grindr adds it to a clock time) and, when a saved copy exists, the `file://` address
  instead of the server link.
- *Video player:* its data (`VideoPlaybackMetadata`) gets the saved copy if there is one, else Grindr's link while a
  copy is saved (26.0.1's `getUrl` logic on the player's input). Saving chat videos has its own switch, "Save chat
  videos", on by default (default, owner may change); 26.0.1 ignores it.
- *Used up and saved:* the "ask the server for this message again" step (`g9m.r`) is skipped with Grindr's `Unit`
  (S3) only when the item was used up before the mod changed it **and** a saved copy exists, so a used-up item still
  opens. Every other open still asks the server, as on 26.0.1: the sender sees "viewed" and the count goes down, and
  the viewer still shows the saved copy.
- *Constructor hooks* change inputs only when the constructor has the expected number and types of inputs (today
  each of these classes has exactly one constructor).
- *Sending allowance:* the `ExpiringPhotoStatusResponse` constructor gets unlimited inputs (most readers on 26.28.0
  read the fields, so the 26.0.1 getter hook would cover one reader of five).
- Saved files keep today's `saved_media/{images,videos}/<mediaId>.<ext>` naming: `MediaUtils` doesn't change.
  `savedOrSave(...)` is a new function beside `handleGetUrl` (which stays as is).

**Keys** (22: 11 required, each in an either group with a missing 26.0.1 key; 11 optional, guarded in code):

| key | kind | value | either with / optional |
|---|---|---|---|
| `ctor.expiringImageMetadata.viewingDuration` | arg | "" / `0` | `chat.expiringImageBody.getDuration` |
| `ctor.expiringImageMetadata.signedUrl` | arg | "" / `1` | `chat.expiringImageBody.getUrl` |
| `chat.messageBody.viewsRemaining` | field | "" / `n` | `chat.expiringImageBody.getViewsRemaining` |
| `chat.expiringImageBubbleMapper` | class | "" / `bjc` | `chat.expiringImageBodyUiData` |
| `chat.expiringImageBubbleMapper.map` | method | "" / `a` | `chat.expiringImageBodyUiData.hasViewsRemaining` |
| `chat.videoPlaybackMetadata` | class | "" / `zfy` | `chat.expiringVideoBody` |
| `ctor.videoPlaybackMetadata.signedUrl` | arg | "" / `3` | `chat.expiringVideoBody.getUrl` |
| `ctor.videoPlaybackMetadata.mediaId` | arg | "" / `1` | `chat.expiringVideoBody.mediaId` |
| `chat.expiringVideoBubbleMapper` | class | "" / `pfy` | `chat.expiringVideoBody.getMaxViews` |
| `chat.expiringVideoBubbleMapper.map` | method | "" / `a` | `chat.expiringVideoBody.getViewsRemaining` |
| `chat.messageWithBody.body` | field | "" / `b` | `chat.expiringVideoBody.url` |
| `chat.expiringImageMetadata` | class | "" / `cjc` | optional |
| `chat.expiringImageBubbleMapper.map.message` | arg | "" / `0` | optional |
| `chat.expiringVideoBubbleMapper.map.message` | arg | "" / `0` | optional |
| `chat.messageBody.messageId` / `.mediaId` / `.url` | field | "" / `a` / `d` / `e` | optional |
| `chat.expiringMessageRefresher` / `.refresh` / `.refresh.messageId` | class/method/arg | `uo.c` / `a` / `1` (baseline pins) and `g9m` / `r` / `1` | optional |
| `ctor.expiringPhotoStatusResponse.available` / `.total` | arg | `0` / `1` (baseline pins) and `0` / `1` | optional |

Some pairings only tie the gate (an old key with a new key of the same part), because a key may be in only one
group per owner. Seven helper anchors (`anchor.em.*`) use printed labels and the single-message API path. Five keys
also resolve on 26.0.1 and get baseline pins; no 26.0.1 code reads them.

**Risks:** crash low to medium (every hook in try/catch; if Grindr's `Unit` can't be found, the skip is not done;
if a skipped message has no database row, the viewer keeps spinning; unlikely, since you tapped its bubble).
Account: low; no new server calls. Opens with views left reach the server as on 26.0.1, so the server's view count
and Grindr's own "photo viewed" analytics agree. Only opens of used-up items with a saved copy skip the server (on
26.0.1 those opens couldn't happen at all). New pattern: a used-up bubble can now be tapped; without a saved copy
Grindr asks the server for it, and the server will most likely refuse (normal error shown).

### 3. Disable boosting

**What changed:** the boost-button model (`FabUiModel`, now `rsc`) and the Right Now button model
(`RightNowMicrosFabUiModel`, now `dgr`) still exist, renamed. Right Now's click flag split in two
(`isBoostFabClickEnabled` = `f`); `isBoostFabVisible` is gone. The side drawer is gone; its rows moved to the "Store &
Profile" tab, as three nullable fields of one small model (`OnDemandRowsState`: `boost`, `rightNow`, `roam`). The radar
lost its boost button, and its roam button can't be null there (setting it to null would crash); since that roam button
wraps the same `FabUiModel`, the FAB hook already hides it. The bottom bar's "Store" became "Store & Profile", which
now holds your own profile. The after-boost restart animation has no stable anchor any more.

**Approach:** same order as today; each 26.0.1-only part is guarded with `has()` and logs one "skipping that part"
line when missing. The FAB block runs on both versions. The Right Now block sets the 26.0.1 flags when present and
the first resolved click flag (`firstResolved(isClickEnabled, isBoostFabClickEnabled)`). A new last block nulls the
boost, roam and Right Now rows after the `OnDemandRowsState` constructor. `SmallPersistentVector` lookup moves inside
the bottom-bar guard (it doesn't exist by name on 26.28.0).

**Keys:** add (all optional) `boost.rightNowMicrosFabUiModel.isBoostFabClickEnabled` ("" / `f`),
`boost.onDemandRowsState` ("" / `syl`), `.boost` / `.rightNow` / `.roam` ("" / `a` / `b` / `c`). Recipe changes:
`boost.fabUiModel` and `boost.rightNowMicrosFabUiModel` match on their own printed text (kind stays `readable`; 26.0.1
still gives the readable names; 26.28.0 gives `rsc` / `dgr`), so `.isVisible` (`a`) and `.isFabVisible` (`d`) resolve
on 26.28.0 through their unchanged recipes. Make optional (19): the drawer class and its 8 fields,
`boost.microsDrawerItemStateUnavailable`, the radar class and its 2 fields, `isBoostFabVisible`, `isClickEnabled`,
`home.tooltipLambda`, `home.bottomNavigationUiModel`, `ctor.homeScreenBottomNavigationUiModel.routes`,
`home.bottomNavigationRouteStore`. The gate stays the 4 FAB keys. 26.0.1's `features` list for this owner shrinks
from 23 keys to 4 (same precedent as Profile details); the 26.0.1 code path is identical.

**Risks:** crash low (booleans on `rsc`/`dgr`, nulls only into fields Grindr itself treats as nullable; the radar
roam field is deliberately left alone). No network change.

### 4. Disable shuffle

**What changed:** Grindr removed shuffle: no shuffle model, bar, text or resources, and the grid request always sends
"shuffle = false". The two grid banners the hook also hid are gone too.

**Approach:** all 13 keys become optional (so the feature has no gate on either version); one guard at the top:
`if (!has(browse.shuffleUiState)) { logi("This Grindr version has no shuffle; nothing to switch off"); return }`, and
the view-state block gets its own `has()` guard. No new keys, no recipes, no pins.

### 5. Notification alerts

**What changed:** the 26.0.1 reminder use case is gone. A shared "allow this permission" bottom sheet now asks for
notifications, location and camera; the "should we ask again?" check is its own small class (`hf7.a(kind, cont)`),
reached from the same three places as on 26.0.1 (after a chat, the profile quick bar, profile taps). Same 30-day rule,
now server-driven.

**Approach:** 26.0.1 branch = today's hook. Else hook the check BEFORE and answer `Boolean.FALSE` only when the
permission kind's enum name is `NOTIFICATIONS` (null or other kinds pass through untouched). FALSE is the same answer
Grindr gives when notifications are already allowed. First-time start-up asks are not touched (same as 26.0.1).

**Keys** (with S1, gated by either groups):

| key | kind | value | either with / optional |
|---|---|---|---|
| `notifications.rePromptCheck` | class | "" / `hf7` | `notifications.reminderManager` |
| `notifications.rePromptCheck.shouldAsk` | method | "" / `a` | `notifications.reminderManager.showWarning` |
| `notifications.permissionPrefs` | class | "" / `zwm` | optional (helper for the class recipe) |

Recipes anchor on the prefs texts `suppression_date_ms_` / `permissions_prefs` and calls into `java.lang`
(`System.currentTimeMillis`, `Enum.name`); measured unique on 26.28.0, absent on 26.0.1.

**Risks:** crash low (a Boolean where Grindr expects one, filtered to one enum value). No network change.

### 6. Disable updates: the "old version" dialog

**What changed:** nothing in the logic. The same class (`j42`, method `a(AppCompatActivity)`) shows the same dialog with
the same three dialog resources (`deprecation_title`, `deprecation_message`, `deprecation_button`). Only the recipe
anchors broke (a stripped null-check text, renamed Play Core names).

**Approach:** no logic change: `DisableUpdates.kt` already hooks it when both names are known. Rewrite the two recipes
(Play Store link text, a Play `Task` field, a `config.appConfiguration` field, the one `(AppCompatActivity) → void`
method that calls `isFinishing`); keep both keys optional (a missing dialog never switches off Disable updates); new
hints; replace the stale "left for a later round" comment. Values: `rz.v` / `b` (unchanged) and `j42` / `a`.

### 7. Video calls

**What changed:** the "have you both chatted?" check moved out of the chat view model into a small helper
(`xte.b`), called by the chat screen's video-call job (`wq6.invokeSuspend`, the only code that builds
`VideoCallHasNotChattedException`). **New:** a second caller (`ys7.z`) uses the same check to decide an in-chat
video-call prompt (an experiment). Forcing the check for every caller could show that prompt in chats where only one
side wrote.

**Approach:** 26.0.1 branch = today's hook. Else hook the check BEFORE and return `Boolean.TRUE` only when the
nearest Grindr stack frame (skipping the mod, Xposed/LSPosed, Java, Android, Kotlin and the check class itself) is the
video-call job. The frame filter is a pure function with tests.

**Keys** (all four also resolve on 26.0.1, so they get baseline pins):

| key | kind | value | either with / optional |
|---|---|---|---|
| `chat.videoCallLauncher` | class | `no.v` / `wq6` | optional |
| `chat.videoCallLauncher.start` | method | `invokeSuspend` / `invokeSuspend` | optional |
| `chat.videoCallChatCheck` | class | `to.p1` / `xte` | `chat.individualChatNavViewModel` |
| `chat.videoCallChatCheck.hasChatted` | method | `P` / `b` | `chat.individualChatNavViewModel.isTalkBefore` |

The launcher recipes anchor on two readable class names (the chat fragment and Grindr's exception); the check uses
`calledBy` (S2) with "3 inputs, returns Object" (exactly one such callee on each version).

**Risks:** crash none expected (boxed true, as on 26.0.1; the stack walk runs once per tap). The server may still
refuse a call, as on 26.0.1.

### 8. Online indicator

**What changed:** Grindr no longer works out "online" from the last-seen time. The server sends an "online until"
time, and one function decides "online" everywhere (`zyc.w(Long onlineUntil, Long profileId): boolean`, 48 call
sites, including the "Online now" text). The 26.0.1 feature-flag part and the "Online now" threshold part are gone.

**Approach:** 26.0.1 branch unchanged (all three parts). Else hook `w` BEFORE: if `onlineUntil` is null or not a
believable clock time (below 1e12, e.g. if the two inputs were ever swapped), or the profile is your own (own id
cached once as a number; if the optional `.profileId` is missing, only this own-profile check is skipped, with one
log line), leave Grindr's answer; otherwise answer `now <= onlineUntil - W + N` (N = your setting, W = Grindr's
window, taken as 10 minutes, the 26.0.1 value). For N = 10 that is exactly Grindr's rule. The rule is a pure
function with tests. The flag and text parts stay skipped (already guarded).

**Keys:** `presence.onlineUntilCheck` (class, "" / `zyc`), `.isOnline` (method, "" / `w`), `.isOnline.onlineUntil`
(arg, "" / `0`), each in an either group with the 26.0.1 trio (`presence.onlineIndicatorUtils`,
`.shouldShowOnlineIndicator`, `.lastSeen`); `.isOnline.profileId` (arg, "" / `1`, optional). Make optional:
`presence.profileUtilsV2`, `.onlineText`, `.onlineText.onlineUntilThreshold` (gone on 26.28.0; code already guards
them). Recipes use shapes only (the app's one `(Long, Long) → boolean` method that calls `currentTimeMillis`); a
second such method in a future build makes it unresolved (safe).

**Risks:** crash none expected. Meaning: if Grindr's server window is not 10 minutes, the dot lasts N + (real window −
10) minutes. Phone check decides. Not display-only: `zyc.w`'s answer also feeds some analytics and paywall data that
Grindr sends to its server. 26.0.1 also changed the online answer for every caller, so this is the same as today.

### 9. Assignments interceptor

**What changed:** the server side is the same (paths, JSON shapes, cascade item types), except the anonymous flags
address moved from `/public/v1/public-features` to `/public/v1/assignments`. On the okhttp side, the accessor
methods were renamed or stripped, and the interceptor interface's `intercept` no longer declares `IOException`.
That is the blocker: today's `java.lang.reflect.Proxy` interceptor on 26.28.0 would turn every ordinary network
failure (timeout, no signal) into an `UndeclaredThrowableException`, which crashes Grindr.

**Approach (settled in this design; the study left the hook point open):** on 26.28.0, hook okhttp's own "run the
interceptor chain and return the final response" method of the call class (okhttp's
`RealCall.getResponseWithInterceptorChain`; 26.28.0 `xvp.j()`) with an **Xposed AFTER hook**, not a Proxy:
- It is called exactly once per call, by both ways of running a call (the waiting `execute`, `xvp.g`, and the
  background runner, `uvp.run`), and by nothing else (checked in the dex on both versions). It sits outside every
  interceptor, the same place the mod's interceptor sits today.
- A network error passes through untouched: when Grindr's call threw, the hook does nothing. Today's "body touched"
  rule decides the rest: any failure before the mod starts reading the body, of any type, keeps Grindr's response
  (one log line). After that, the mod always hands back a rebuilt response (with the original text when nothing
  changed or its JSON rewrite failed); if it can't, it sets an `IOException` as the hook's throwable (an Xposed hook
  can throw it as is; only a Proxy wraps it). Path and host come from plain string cuts of the address that never
  throw (okhttp leaves characters like `{ } | ^` unencoded, which `java.net.URI` would refuse).
- The new path lives in its own file (`hooks/okhttp/ChainHook.kt`); in `AssignmentsInterceptor.kt` only `init()`
  changes, and the helpers it reuses are passed in from there.
- Everything after "we have the final response" is name-free and checked once at start-up (`OkhttpShape`): status
  code and address parsed from okhttp's own `Response{protocol=…, code=…, message=…, url=…}` text; body = the one
  field of the response-body type; rebuild = the response's one no-input method that returns a builder with exactly
  one settable body field and one no-input method returning a response; new body = the static
  `create(String, contentType-type)` on the response-body class (name kept by okhttp). If any check fails, the new
  path is not installed and one plain log line says so.
- Path list for the new path: today's plus `/public/v1/assignments` (today's set stays as is for 26.0.1). The pure
  helpers (`modifyAssignments`, `rewriteCascade`, `noteGrindrAnswer`, `markAppSettledOnce`, dump mode) are reused
  unchanged.
- **Grid sort line:** the 26.0.1 path (Proxy interceptor with `gridAnswer`, the "Sort grid by distance" text path)
  stays byte-for-byte. The new path never calls `gridAnswer`/`readAhead`: on 26.28.0 the grid sort uses its own
  parsed-model path (from the grid service), which runs after this rewrite and is unaffected.

**Keys** (both also resolve on 26.0.1 → baseline pins; checked with the real scanner on both bundles):

| key | kind | value | either with |
|---|---|---|---|
| `lib.okhttp.realCall` | class | `okhttp3.internal.connection.RealCall` / `xvp` | `lib.okhttp.interceptor` |
| `lib.okhttp.realCall.runChain` | method | `getResponseWithInterceptorChain$okhttp` / `j` | `lib.okhttp.chain` |

Helper anchors: `anchor.ok.realChain` (class with okhttp's ` must call proceed() exactly once` text and a
`(request) → response` method; `okhttp3.internal.http.RealInterceptorChain` / `owp`) and `anchor.ok.realChainInit`
(its one constructor). The call class: the `Already Executed` text, a request field and a call to that constructor
(this keeps the AppLovin, FaceTec and mbridge okhttp copies out); the method: no inputs, returns the response
class, calls that constructor. Other catalog changes: `lib.okhttp.mediaType`, `lib.okhttp.mediaTypeCompanion` become
optional (only the 26.0.1 path uses them, and it checks them itself); `network.webSocketClientImpl` drops the
`Assignments interceptor` owner (the WebSocket 403 part only writes a log line and is already guarded).

**Risks:** crash is the main one, handled by design above and by tests; plus a phone check with airplane mode.
Account: unchanged from 26.0.1 (Grindr reports which flag values the app saw). 26.0.1: no code path changes; only its
table's `features` list for this owner loses three entries.

## What is not feasible (and why)

- **Disable boosting:** the radar boost button (Grindr removed it); the side drawer (removed; its rows are hidden in
  the Store & Profile tab instead); the after-boost restart animation (cosmetic, no stable anchor); removing the Store
  tab (it now also holds your profile; removing it would need rebuilding a renamed list type, large and risky).
- **Disable shuffle:** nothing left to switch off.
- **Online indicator:** the feature-flag part and the "Online now" threshold part no longer exist; Grindr's exact
  server window can't be read from the app.
- **Expiring media:** a separate "expiring video" kind no longer exists (all chat videos are limited).
- **Assignments interceptor:** the 26.0.1 approach (an added Proxy interceptor) can't be reused; the WebSocket 403 log
  line stays off on 26.28.0 (it only logs); removing `boost_upsell_v1` grid items does nothing there (Grindr no
  longer has that type).

## Risks overall

- **Crash:** each new hook body is in try/catch, early answers are Grindr's own types (`kotlin.Unit`, boxed
  `Boolean`), constructor hooks change inputs only when the constructor looks as expected, and the network path is
  built so that only an `IOException` can leave it.
- **Account flagging:** no new server calls anywhere. Expiring media skips the server only when opening a used-up
  item that has a saved copy; opens with views left reach the server as on 26.0.1. Chat terminal commands never
  reach the server. Online indicator's answer also reaches some analytics, as on 26.0.1.
- **26.0.1:** no runtime change. Table-only changes: new keys (unresolved, or baseline-pinned where they also resolve),
  and smaller `features` lists for Disable boosting, Disable shuffle, Online indicator and Assignments interceptor.

## Phone checks (Nick, on 26.28.0 with the new built-in table; then a quick pass on 26.0.1)

1. **Chat terminal:** `/help` shows the help box, nothing in the chat, no "sending" bubble left; a normal message and
   a `/notacommand` message both send; the profile info command shows "Your ID" and the other id the right way round.
2. **Expiring media:** an expiring photo says "tap to view", stays open with no countdown, log says "Saved photo
   permanently"; while it still has views left, the sender sees it as viewed (the server was asked); reopen it past
   its view limit: it opens from the saved copy; same for a video; with "Save chat videos" off, a played video is
   not saved; a used-up photo with no saved copy shows Grindr's normal error and nothing crashes; the expiring-photo
   counter is not 0.
3. **Disable boosting:** no boost button on the grid, map or inbox; no roam button; floating Right Now button hidden;
   Store & Profile tab opens and shows your profile without boost/roam/Right Now rows; switching tabs and a Right Now
   post don't crash.
4. **Disable shuffle:** log says "no shuffle; nothing to switch off" once.
5. **Notification alerts** (notifications off in Android settings, fresh login or cleared data): chat, tap, quick
   bar: no "turn on notifications" sheet; with the switch off the sheet does appear.
6. **Old version dialog:** log has `Initialized hook: Disable updates` and no "Old version dialog not found" line;
   Settings, "check for update": no blocking dialog.
7. **Video calls:** empty chat: the call starts; chat with messages both ways: still works; chat where only the
   other person wrote: no new video-call prompt appears.
8. **Online indicator:** setting 3: the dot and "Online now" go away together and the first "minutes ago" shown is
   about 3 (about 0-1 or 6+ means Grindr's window isn't 10 minutes); setting 20: online up to about 20 minutes; your
   own profile looks as without the mod; the grid, the chat list and "viewed me" agree with the profile screen about
   who is online.
9. **Assignments interceptor:** log shows the new path installed; switch a flag in the manager, restart Grindr, the
   log's "overridden / injected" line appears for `/v3/assignment` (and `/public/v1/assignments` when logged out);
   grid has no upsell cards; airplane mode on and off a few times while scrolling: Grindr shows its normal "no
   connection" state and does not crash; with "Sort grid by distance" and the Assignments interceptor both on, the
   grid loads, scrolls and sorts by distance with no crash.

## Decisions only Nick can make (builders use the default)

1. **Expiring photos:** keep a copy as soon as the photo shows up in the chat, as on 26.0.1 (default, owner may
   change), or only once you open it?
2. **Chat videos:** on 26.28.0 every chat video has a view limit, so saving them gets its own switch, "Save chat
   videos", on by default (default, owner may change). Keep it on, or off by default?
3. **Store & Profile tab:** keep the tab and hide only its boost, roam and Right Now rows (default). Or keep the
   Right Now row? (Removing the whole tab is not offered: it now holds your profile.)
4. **Disable shuffle:** on 26.28.0, show the switch as working with nothing to do (default), or as "not available"?
5. **Online indicator:** move Grindr's new cut-off to your minutes setting, assuming Grindr's window is 10 minutes
   (default; the phone check shows if that's right), or leave Grindr's green dot alone on 26.28.0?
6. **Video calls:** unlock only the call button and leave Grindr's own in-chat video-call prompt alone (default)?
7. **Permission reminders:** stop only the repeat "turn on notifications" ask, as on 26.0.1 (default)? Or also the
   repeat location/camera asks, or the first-time ask at start-up (both need more research)?
8. **Manager flag list:** about a third of the flag switches seem gone in 26.28.0. Keep showing them (default, no
   change this round; they just do nothing there), or hide them on 26.28.0 in a later round?
9. **Used-up items with no saved copy:** let their bubble be tapped, which shows Grindr's normal error (default), or
   keep those bubbles locked as Grindr shows them?

# Notification Quick Reply Implementation Plan

> **CORRECTION 2026-12-21 - do not build from this as written.** The claim that push messages carry an empty
> conversation id is false: the bytecode passes the real id, and the empty string was a decompiler artifact.
> The real cause of the failed reply is not known yet. See "CORRECTION" in the repo-root `CLAUDE.md`.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make reply-from-notification work for push-delivered messages, add Android Auto, and add tap-reply — reusing Grindr 26.0.1's existing native reply/MessagingStyle where it works and adding our own only where it doesn't.

**Architecture:** A `QuickReply` Xposed hook augments Grindr's *own* message/tap notifications at the point Grindr posts them (never rebuilding them), routes the Reply action to our in-process receiver, and sends via Grindr's own captured send use-cases (by conversation when it resolves, else by recipient profile id). Pure classification and conversation-id logic are JVM-unit-tested; everything else is Xposed/Compose/ARSCLib glue verified by build + manual on-device. A patch-time step adds the Android Auto manifest declaration.

**Tech Stack:** Kotlin, Xposed/LSPatch, ARSCLib (`com.reandroid.apk`), JUnit4; the project's name-table + scanner (`tools/scanner/catalog` + `recipes`).

**Spec:** `docs/superpowers/specs/2026-12-21-notification-quick-reply-design.md`

**Execution:** Native — I implement all tasks, **run the unit suite only in Final verification**, and do **one whole-branch code review after all three tasks are complete** (no per-task review).

## Global Constraints

- **Target Grindr 26.0.1 and future non-pairip versions.** 26.28.0+ can't launch patched (pairip); untestable there.
- All Grindr names resolve through the name table — new `tools/scanner/catalog/keys.json` entries + `tools/scanner/recipes/*.json` recipes + `K.kt` constants, owner **"Quick Reply"**. Names are **independently reviewed** (two-evidence); the user is never asked to verify obfuscated names.
- Runs in Grindr's process (Xposed); Grindr's session, DI, and chat send use-cases are reachable there.
- **Augment, never rebuild** Grindr's notification; re-post under the **same tag/id**; never stack; **exactly one send** per reply.
- **Cold FCM-push process:** `ownId` via `UserSession` (`userSession.u()`, used already in the push worker); the sender/send use-cases resolved **eagerly** (DI / `InstanceManager`), not lazy last-constructed capture.
- Android Auto is **phone-projected** (patched Grindr on the phone; head unit mirrors its notifications) — ungated for notification messaging; `<uses name="notification"/>` + `MessagingStyle`. Not an Automotive-OS install.
- No AI attribution in commits; plain, short user-facing copy.
- **Tests are written with each task but RUN once, at the very end** (Final verification); then rerun only failures.
- Android build/test: `JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" PATH="${PATH//\"/}" ./gradlew "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" <tasks>` (daemon mode; `--no-daemon` single-use forks have hung this project).

## Review Focus

(For the single whole-branch review + the on-device checklist.)

- **Push-delivered message reply** (priority): a message that arrived via FCM (empty conversation id) still sends — `ConversationTargetTest` (derivation) + `NotificationClassifierTest` (message classification) + on-device.
- **Wrong recipient / missing extra:** target undeterminable → do nothing, leave the typed text — `NotificationClassifierTest` returns `Other`/absent target + the receiver's guard.
- **No stacked/duplicate notification:** the sent-line update lands on the original tag/id — on-device + a classifier/target test asserting the id-bearing field is never changed.
- **No double-send:** native path and fallback are mutually exclusive — `ConversationTargetTest` on the resolve-vs-fallback decision.
- **Backend-rejected send** (first-message gating, block): surfaced, not swallowed — `send(...)` returns a result the receiver reports; on-device.

---

### Task 1: Discovery + push-reply fix (priority increment)

Folds name resolution, the two pure cores, and the hook through the working push-reply fix. Ends with: a push-delivered message's reply sends.

**Files:**
- Modify: `tools/scanner/catalog/keys.json`, `tools/scanner/recipes/chat.json`, `tools/scanner/recipes/notify.json`, `app/src/main/java/com/grindrplus/core/grindr/K.kt`
- Create: `app/src/main/java/com/grindrplus/hooks/quickreply/NotificationClassifier.kt`, `.../ConversationTarget.kt`, `app/src/main/java/com/grindrplus/hooks/QuickReply.kt`
- Modify: `app/src/main/java/com/grindrplus/utils/HookManager.kt`
- Test: `app/src/test/java/com/grindrplus/hooks/quickreply/NotificationClassifierTest.kt`, `.../ConversationTargetTest.kt`

**Interfaces (the contracts later tasks rely on):**
- `NotificationClassifier`: `sealed interface NotificationKind { data class Message(val conversationId: String?, val senderId: Long, val senderName: String); data class Tap(val tapperId: Long, val tapperName: String); object Other }` and `fun classify(channelId: String?, extras: Map<String, Any?>, messageChannelId: String, tapChannelId: String): NotificationKind` (no Android types — JVM-testable).
- `ConversationTarget`: `fun directConversationId(ownId: Long, otherId: Long): String` (the format from discovery); `sealed interface Send { data class ByConversation(val conversationId: String); data class ByProfile(val profileId: Long) }`; `fun chooseSend(conversationIdFromExtra: String?, resolvedLocally: Boolean): Send` (ByConversation only when a usable id exists *and* resolvedLocally, else ByProfile — exactly one).
- `QuickReply`: `send(target: Send, text: String): Boolean` (reuses Grindr's send; ByConversation via `createOutboundChatMessage`+`sendChatMessage`+resolved `ConversationMetaData`, else ByProfile; returns backend acceptance; off-main-thread; never blocks Grindr's own send); `resolveConversation(conversationId: String): Boolean` (true when `getFullConversationById` finds it locally).

- [ ] **Discovery.** Add catalog keys + recipes + `K.kt` constants (owner "Quick Reply") for: the message/tap **channel id(s)** and the **extras** that distinguish them; the push data model (`l10.a`) **conversationId** field; the reply **extra key** / **action string** (`conversation_id`, `key_text_reply`, `…ACTION_QUICK_REPLY_NOTIFICATION`); the send use-cases `createOutboundChatMessage`, `sendChatMessage`, `getFullConversationById` + invoke signatures; `UserSession` + the **ownId** accessor; the **notifier** in `l10.n` (messages) and `l10.r.g` (taps); the **taps model** (`TapsReceivedNotification`) tapper-id + name; `ConversationMetaDataFactory.createDirect` and its **conversation-id string format**. Resolve against 149389, record two evidences each, and get an **independent review** of the names (not the user).
- [ ] **Pure cores + tests.** Implement `NotificationClassifier` and `ConversationTarget` per Interfaces. Write `NotificationClassifierTest` (message channel+extras → `Message` with fields and the possibly-empty id; tap → `Tap`; unknown → `Other`; message channel with the identifying extra missing → `Other`) and `ConversationTargetTest` (`directConversationId` yields the discovered format; `chooseSend` → `ByConversation` only when extra non-empty AND resolvedLocally, else `ByProfile(senderId)`, never both). **Do not run them yet.**
- [ ] **Capture (eager).** In `QuickReply`, capture the send + resolve use-cases + `UserSession` eagerly (DI/`InstanceManager`; `FlushSession`-style constructor hook only where unavoidable), guarded by `GrindrNames.has(...)`; implement `send(...)` and `resolveConversation(...)`.
- [ ] **Notify seam + push fix.** Hook the notifier Grindr's message path calls (the one in `l10.n`; plus `NotificationManagerCompat.notify` / platform `NotificationManager.notify` as fallbacks). `classify(...)`; pass `Other` through untouched; try/catch every path and post Grindr's original on doubt. For a `Message`, replace only the Reply action's `PendingIntent` with one targeting our receiver carrying `ownId`+`senderId` (leave the content intent and notify tag/id untouched); re-post same tag/id.
- [ ] **Receiver.** Register a `BroadcastReceiver` in Grindr's process at hook init: read the `RemoteInput` text + `ownId`/`senderId`, `chooseSend(extraId, resolveConversation(derivedId))`, `send(...)` off-main-thread, then append the sent line to the MessagingStyle notification under the original tag/id; on a failed/rejected send leave the text and log.
- [ ] **Register** `QuickReply()` in `HookManager` (toggle auto-appears, default on; name "Quick reply from notifications").
- [ ] **Commit** (one or more commits; tests committed, not run).

---

### Task 2: Android Auto (runtime + patch-time manifest)

**Files:**
- Modify: `app/src/main/java/com/grindrplus/hooks/QuickReply.kt`
- Create: `app/src/main/java/com/grindrplus/manager/installation/steps/AndroidAutoManifestStep.kt`
- Modify: `app/src/main/java/com/grindrplus/manager/installation/Installation.kt`

**Interfaces:**
- `AndroidAutoManifestStep(unzipFolder: File) : BaseStep` — mirrors `ApplyMapsApiKeyStep`'s ARSCLib pattern (load base.apk via `ApkModule`, edit, write temp, rename over), but **adds** (if absent) `res/xml/automotive_app_desc.xml` with `<uses name="notification"/>` and an application `<meta-data android:name="com.google.android.gms.car.application" android:resource="@xml/automotive_app_desc"/>`; no-op if present; a failure is reported and skipped.

- [ ] **Runtime.** In the message augmentation, add `NotificationCompat.CarExtender` with an `UnreadConversation` (message(s) + `RemoteInput` + our reply `PendingIntent`), keep `setCategory("msg")`, add a mark-as-read action (`SEMANTIC_ACTION_MARK_AS_READ`, no UI); reuse Grindr's existing `Person`/`MessagingStyle`.
- [ ] **Patch-time.** Implement `AndroidAutoManifestStep` (the builder resolves the exact ARSCLib calls to add a `res/xml` entry + the meta-data referencing it) and wire it into all three flows in `Installation.kt`, right after `ApplyMapsApiKeyStep`.
- [ ] **Commit.**

---

### Task 3: Tap-reply

**Files:**
- Modify: `app/src/main/java/com/grindrplus/hooks/QuickReply.kt`

- [ ] **Classify + augment.** At the notify seam, classify tap notifications (`Tap`; the tap path posts via `l10.r.g`); add a `RemoteInput` "Reply" action → our receiver carrying the tapper's profile id, plus a `MessagingStyle` (Person = tapper) and the `CarExtender` from Task 2.
- [ ] **Receiver.** Handle the tap target: `send(ByProfile(tapperId), text)` (open/create the conversation if the send needs it), update the notification, surface a rejection.
- [ ] **Commit.**

---

### Final verification (tests + the single review)

- [ ] **Run the unit suite once:** `… ./gradlew :app:testDebugUnitTest` — `NotificationClassifierTest` and `ConversationTargetTest` green, nothing else broken. Rerun only failures.
- [ ] **Confirm names resolve for 26.0.1:** `HookGate.canRun(table, "Quick Reply")` true on 149389.
- [ ] **One whole-branch code review** on the most capable model (fresh context), covering the whole branch against the spec + the Review Focus; fix Critical/Important findings (each with a failing test first where unit-testable), ledger/defer Minor.
- [ ] **Build the manager APK** and hand it over for on-device testing (no adb here).
- [ ] **On-device (manual, 26.0.1):** push-delivered message → reply sends, thread shows it, notification updates (no second notification); socket-delivered still works; cold/brand-new conversation reply sends via the profile-id fallback; a backend-rejected reply is surfaced; Android Auto (DHU or head unit) reads a message and voice-reply works; a tap notification offers reply and sends a chat to the tapper.
- [ ] **No-attribution check** before any push: `git log origin/master..HEAD --format=%B | grep -ci -E "claude|anthropic|co-authored-by"` → 0.

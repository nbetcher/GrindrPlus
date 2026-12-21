# Notification quick reply — push-path fix, Android Auto, and taps — design

> **CORRECTION 2026-12-21 - do not build from this as written.** The claim that push messages carry an empty
> conversation id is false: the bytecode passes the real id, and the empty string was a decompiler artifact.
> The real cause of the failed reply is not known yet. See "CORRECTION" in the repo-root `CLAUDE.md`.

Date: 2026-12-21. **Supersedes `2026-12-19-notification-quick-reply-design.md`**, which was written before the
26.0.1 decompile and wrongly assumed we had to add inline reply + MessagingStyle from scratch.

## Intent

Reply to someone straight from the notification — reliably, and from the car — when they message or tap you.
Grindr 26.0.1 already builds message notifications with a native inline "Reply", a MessagingStyle conversation, and
the sender's photo, but that reply **silently fails for push-delivered messages**, there is **no Android Auto**
support, and **taps have no reply** at all. This fixes the first and adds the other two.

## What 26.0.1 already does (from the decompile — don't rebuild it)

- Message notifications are built in `l10.g`: `NotificationCompat.Builder` on channel
  `id_grindr_notifications_channel_individual_v2`, `setLargeIcon(<sender photo>)` from
  `senderProfileImageMediaHash`, a `MessagingStyle` whose `Person` is the sender (icon = the photo, else
  `profile_placeholder_circle`), a `RemoteInput` **"Reply"** action (key `key_text_reply`) broadcasting
  `com.grindrapp.android.service.push.ACTION_QUICK_REPLY_NOTIFICATION` to `QuickReplyReceiver`, and
  `setCategory("msg")`. Posted with tag `"notification_chat_message"`, id = `conversationId.hashCode()`.
- `QuickReplyReceiver` enqueues `QuickReplyWorker`, which resolves the recipient via
  `getFullConversationById(conversation_id)`, builds the outgoing message, sends via `sendChatMessage`, then updates
  the notification with the sent line.
- The Reply action's `conversation_id` comes from the push data model `l10.a` (field `conversationId`).
  Socket-delivered messages (`l10.a$a.a`) carry the **real** id; **FCM-push** messages
  (`PushMessageWorker.k` → `l10.a$a.b`) carry **`""`**, so `getFullConversationById("")` fails →
  `Result.failure()` → the reply silently never sends.
- There is **no `CarExtender`** anywhere → no Android Auto.
- Taps are a different path (`l10.r.g(TapsReceivedNotification)`) with no reply and no conversation.

## Goals

1. **(Priority) Message reply works for push-delivered messages**, not just socket-delivered ones.
2. **Android Auto** reads the message and tap notifications and offers voice reply.
3. **Reply to a tap** — send a chat to the tapper — from the tap notification.
4. Additive: every other 26.0.1 behavior is unchanged.

## Non-goals / anti-goals

- Do not rebuild Grindr's message notification from scratch — **augment** what it already builds.
- No duplicate/stacked notifications — replace by the same tag/id.
- Plain text only; no attachments, media, or reactions.
- Only the conversation/tapper the notification is about — never a general "message anyone" feature.
- No change to 26.0.1's in-app chat UI.
- Exactly one send per reply — the hybrid must never double-send (Grindr's flow *and* ours).

## Constraints

- **Target Grindr 26.0.1 and future non-pairip versions.** 26.28.0+ can't launch patched (see
  `docs/grindr-26.28.0-pairip.md`), so this is untestable there.
- All Grindr names resolve through the name table (new catalog keys + scanner recipes; two-evidence +
  independent-review rule — the user can't vet obfuscated names).
- Runs in Grindr's process (Xposed), so Grindr's session, DI, and chat sender are reachable.
- On-device testing is manual (no adb here).
- **Keep Alive WebSocket interaction:** with it on, more messages arrive over the socket (real id → native reply
  already works); the push-path fix covers the cold/process-killed case and whenever keep-alive is off.
- **Cold-process state (load-bearing for the priority goal):** a reply to an FCM push can run in a freshly spawned
  process where the user never opened a chat. `ownId` is still reachable — the push worker already uses
  `userSession.u()` — but the chat sender must be resolved **eagerly** (Grindr's DI / `InstanceManager`), not via a
  lazily-captured last-constructed singleton that may never have been built in that process; persist anything else
  the reply needs. The builder verifies each is actually available cold.
- **The notify seam must be whatever Grindr's own message/tap posting actually calls** — the notifier inside `l10.n`
  (messages) and `l10.r.g` (taps) — not only the generic `NotificationManagerCompat.notify` wrapper, or the
  FCM-push notification (the priority case) may never be augmented. The module hooks at app init, before
  `PushMessageWorker` posts; the builder confirms the exact method and that the push path traverses it.
- No AI attribution in commits; plain user-facing copy; any JVM-testable logic is tested once at the end.

## Approaches considered

**Old approach — rejected.** Hook `NotificationManagerCompat.notify` and rebuild the notification with
RemoteInput + MessagingStyle from scratch. 26.0.1 already builds all of that, so rebuilding duplicates Grindr's
work and drifts from it.

**How the reply sends — chosen: hybrid.**
- *A, reuse native:* derive the real conversation id and inject it so Grindr's own `QuickReplyWorker` runs
  end-to-end (its send and its sent-line notification update come for free). Smallest change; but a cold/brand-new
  conversation with no local row still fails, and taps aren't covered.
- *B, own it:* intercept the reply and send by recipient **profile id** via a captured Grindr sender — uniform
  across push/socket/cold/taps, but reimplements the send and notification update Grindr already does.
- *Hybrid (chosen):* for messages prefer A (fix the id, reuse Grindr's flow) and fall back to B (send by profile
  id) only when the conversation can't be resolved; for taps use B (net-new regardless). Reuses Grindr's working
  path where it works, adds our own only where it's actually needed.

## Design

### 0. Shared seam and captured sender
- Hook `androidx.core.app.NotificationManagerCompat.notify(...)` (and the platform `NotificationManager.notify` as
  a fallback) in Grindr's process. **Classify** each notification (message / tap / other) by channel id + extras;
  leave "other" untouched. **Augment** message/tap notifications in place and re-post with the same tag/id — never
  rebuild from scratch, never stack.
- **Capture Grindr's chat sender once** (the `chat.messageHandler.sendMessage` path `ChatTerminal` already touches,
  or Grindr's send-by-profile-id use case), `FlushSession`-style, into a volatile field — so we can send by
  recipient profile id without a local conversation. Resolve it **eagerly** (DI / `InstanceManager`), not via a
  last-constructed lazy capture that a cold process may never have populated. There is no existing send-by-profile-id
  helper in the repo and `ChatTerminal` only *reads* outgoing-message fields, so this send path is net-new. Never
  block Grindr's own send.

### 1. Message reply on the push path (priority)
- **Our receiver owns the reply, so Grindr's own notify id is never disturbed.** Grindr's message notify id is
  `conversationId.hashCode()`, and the Reply extra *and* that id both come from the **same** data field — so
  injecting a derived id into the data would change the notify id and post a *second, stacked* notification. Instead,
  route the Reply action to our own receiver carrying `ownId` + `senderId`. Our receiver derives the real
  conversation id and sends **exactly once**: if the conversation resolves locally, reuse Grindr's own
  conversation-send primitive (`createOutboundChatMessage` + `sendChatMessage`, what `QuickReplyWorker` uses); if not
  (cold / brand-new), send by recipient **profile id** via the captured sender.
- Then update the MessagingStyle notification with the sent line under the **original** tag/id — never a new one.
- `ownId` comes from Grindr's `UserSession` (`userSession.u()`); the `ownId`+`senderId` pairing is the one Grindr
  itself uses for the tap-open intent (`ConversationMetaDataFactory.createDirect`).
- Builder resolves: the exact conversation-id string `getFullConversationById` expects and how to derive it; how to
  detect "unresolvable" (so the fallback fires) without racing Grindr; the precise hook point that routes the Reply
  action to our receiver while leaving everything else Grindr built intact.

### 2. Android Auto
- Augment the message (and tap) notification with `NotificationCompat.CarExtender` carrying an `UnreadConversation`
  (the message(s) + a `RemoteInput` + the reply `PendingIntent`), keep `setCategory("msg")`, and ensure a
  `Person`/`MessagingStyle` (Grindr already sets these for messages; we add them for taps).
- **Patch-time:** the manager adds, if absent, `res/xml/automotive_app_desc.xml` with `<uses name="notification"/>`
  and the application `<meta-data android:name="com.google.android.gms.car.application"
  android:resource="@xml/automotive_app_desc"/>`, via ARSCLib/`ApkModule` as `ApplyMapsApiKeyStep` does, before
  signing. No-op when already present. Additive and version-independent.
- Include a **mark-as-read** action (`Action.SEMANTIC_ACTION_MARK_AS_READ`, fires with no UI) as Auto expects.
- Feasibility (checked): this uses **phone-projected Android Auto** — the patched Grindr runs on the *phone* and
  the head unit mirrors its notifications. Phone AA surfaces notification messaging from **any** app that declares
  support via `<uses name="notification"/>` + `MessagingStyle`; there is **no** Play-signing / allowlist gate on
  that path, so a re-signed sideloaded Grindr qualifies. The gate people conflate with this applies to *other*
  things — templated Car App Library apps (Play-reviewed) and apps installed natively on Android Automotive OS
  (where messaging apps can't ship as driver apps at all) — both out of scope. This does **not** install Grindr onto
  an Automotive-OS car. Validate on the **Desktop Head Unit (DHU)** before relying on it.

### 3. Tap reply
- On tap notifications (`l10.r.g` / `TapsReceivedNotification`), add a `RemoteInput` "Reply" action whose
  `PendingIntent` broadcasts to our receiver carrying the **tapper's profile id**, and present the tap as
  `MessagingStyle` + `CarExtender`.
- On reply, send a chat to the tapper by profile id via the captured sender (opening/creating the conversation if
  needed), then update the notification with the sent line. Grindr normally gates a first message to a non-match
  (paywall / fresh limits); the mod's Feature Granting / unlimited hooks already lift those, so the send should go
  through — but surface a backend rejection rather than fail silently.
- Builder resolves: the tapper's profile id + display name from `TapsReceivedNotification`; whether the send needs
  the conversation opened/created first.

### 4. Our reply receiver
- A receiver in Grindr's process handles our `RemoteInput` broadcasts (the message fallback + taps): read the
  `RemoteInput` text and the target (conversation or profile id), send off the main thread via the captured sender,
  then append the sent line to the MessagingStyle notification. Registered at hook init (it must live in Grindr's
  process where the sender was captured).

### 5. Settings
- One `SwitchSetting` ("Quick reply from notifications", default on). The hook checks it in `init()`.

## What's left to the builder

- The channel ids / extra keys that mark message vs tap vs other at the notify seam.
- The conversation-id format + derivation, and the exact injection/handoff seam + the "unresolvable" detection.
- Which Grindr send entry point the captured sender reuses for send-by-profile-id, and the outgoing-message
  construction (reuse `ChatTerminal`'s content/body/recipient keys).
- The `CarExtender`/`UnreadConversation` shape and reply `PendingIntent` wiring.
- The tapper id/name extraction from `TapsReceivedNotification`.
- The patch-time manifest step (ARSCLib), beside the existing install-flow steps.
- New catalog keys + scanner recipes for any Grindr class/field used (`QuickReplyReceiver`/`Worker`, the push data
  model, the taps model, the sender), each with two-evidence + independent review.

## Review focus

- A reply only ever goes to the exact conversation/tapper the notification is about; if the target can't be
  determined, do nothing and leave the typed text.
- The notify seam passes every non-message/tap notification through untouched and never crashes Grindr on an
  unexpected shape (try/catch each path; on any doubt, post Grindr's original).
- No duplicate/stacked notifications; the augmented notification replaces by the same tag/id.
- Sender capture never blocks or alters Grindr's own outgoing messages.
- The hybrid never double-sends — the native path and our fallback are mutually exclusive, exactly one send per reply.
- The sent-line update lands on the **original** notification tag/id, so nothing stacks (the id derives from the
  conversation id, so changing the data id would create a second notification).
- A send the Grindr backend rejects (first-message gating, a block) is surfaced to the user, not swallowed.
- In a cold FCM-push process the sender/`ownId` are actually resolved before a reply is attempted (eager resolution,
  not lazy capture).

## Testing

- JVM unit tests for the pure logic: classification from extras, conversation-id derivation, reply-target
  extraction, the hybrid resolve-vs-fallback decision, and MessagingStyle/history assembly.
- On-device (manual, 26.0.1): a push-delivered message → reply sends, the thread shows it, the notification
  updates; a socket-delivered message still works; a cold/brand-new conversation reply sends via the fallback;
  Android Auto (head unit or the Desktop Head Unit) reads it and voice-reply works; a tap notification offers reply
  and sends a chat to the tapper.
- Cannot be tested on 26.28.0 (pairip).

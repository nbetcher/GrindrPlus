# Notification quick reply (direct reply + Android Auto) — design

Date: 2026-12-19.

## Intent

When someone **messages** you or **taps** you, Grindr posts a notification. Add Android's native **inline direct
reply** to those notifications — a text field in the shade you type into without opening Grindr — and present them
as a **MessagingStyle** conversation so Android Auto (and Wear / Assistant read-aloud) surface them and offer voice
reply. A tap has no thread, so "reply to a tap" means **send a chat message to the person who tapped you** (which
also opens the conversation).

## Why / who

Reply from the shade, the car, or a watch without opening the app. Uses the platform's own direct-reply and
MessagingStyle, so it behaves like any first-class messaging app.

## Goals

- A `RemoteInput` "Reply" action on Grindr's **new-message** and **tap** notifications.
- Rebuild those as `MessagingStyle` with `setCategory(MESSAGE)` and the Android Auto `CarExtender`, so Auto reads
  them and offers voice reply.
- Replies are sent through **Grindr's own message sender** (authentic, show in Grindr's chat).
- On reply, update the same notification to show the sent line (MessagingStyle history), as native messaging apps do.
- A settings toggle (default on), following the mod's hook-settings pattern.
- Android Auto recognises Grindr as a messaging source reliably: add the Auto messaging **manifest declaration** at
  patch time.

## Non-goals / anti-goals

- No attachments, media, or reactions in the quick reply — plain text only.
- Do not change Grindr's in-app chat UI; this is notifications only.
- Do not post a second, duplicate notification — enrich/replace Grindr's own, never stack.
- Not a general "message anyone" feature — only reply to the conversation/tapper the notification is about.

## Constraints

- **Target: Grindr 26.0.1 and any future non-pairip version.** 26.28.0+ cannot launch patched (see
  `docs/grindr-26.28.0-pairip.md`), so this cannot be exercised there. On-device testing needs a working 26.0.1
  install (LSPosed, or LSPatch with the Android-17 fix).
- 26.0.1 behaviour of every other feature must not change; this is additive.
- All Grindr names go through the name table (new keys + scanner recipes); nothing hand-set without the usual
  two-evidence + independent-review rule.
- Runs inside Grindr's process (Xposed), so a reply handled there has Grindr's session and DI available.

## Approaches considered

**Sending the reply** — *chosen: reuse Grindr's own sender.* Capture Grindr's message-send handler
(`chat.messageHandler.sendMessage`, already a known key that `ChatTerminal` hooks) the way `FlushSession` captures a
use-case instance: hook it, stash the handler, reuse it to send the reply. Rejected: a direct REST send — Grindr
chat is not a plain REST endpoint and would not reflect correctly in Grindr's own UI.

**Which notification carries the box** — *chosen: enrich Grindr's own notification.* Hook
`androidx.core.app.NotificationManagerCompat.notify(...)` (and the platform `NotificationManager.notify` as a
fallback) in Grindr's process, intercept the `Notification` before it is posted, and for message/tap notifications
rebuild it with the reply action + MessagingStyle, then post the rebuilt one. This is a framework-boundary hook, so
it needs almost no Grindr-specific names and is robust across versions. Rejected: posting an entirely separate
notification (more duplication, must suppress Grindr's).

**Android Auto depth** — *chosen: runtime + patch-time manifest.* Runtime: MessagingStyle + RemoteInput +
`setCategory(MESSAGE)` + `CarExtender`. Patch-time: the manager adds Grindr's Android Auto messaging declaration so
Auto recognises it even when it only inspects the manifest.

## Design

### 1. Intercept the notification (`hooks/QuickReply.kt`, new)

- Hook `NotificationManagerCompat.notify(String?, int, Notification)` and `.notify(int, Notification)`; also the
  platform `NotificationManager.notify(...)` for any path that bypasses the compat wrapper. BEFORE the post, inspect
  the `Notification`.
- **Classify** the notification as *message*, *tap*, or *other* by its channel id and/or its extras (title/text,
  category) and its content `PendingIntent`'s target/extras. Only message and tap are handled; everything else is
  left untouched. The exact channel ids / extra keys are resolved during implementation (scanner `show`/`find` on
  the 26.0.1 bundle, or by logging a real notification once).
- Extract the **reply target** — the conversation id / profile id — from the content intent's extras (Grindr's
  notification deep-links into the conversation and carries it) or from the push payload
  (`com.grindrapp.android.pushmessaging.PushMessageService`, readable; Braze is a secondary push path to check).
- Extract the **sender display name and the message text** (for MessagingStyle) from the notification's extras.

### 2. Rebuild with reply + MessagingStyle

- Build a `Person` for the sender; build `MessagingStyle` seeded with any prior lines kept per conversation (a small
  in-memory `ConcurrentHashMap<conversationId, history>` so repeated notifications for one thread accumulate).
- Add a `RemoteInput` ("Reply") action whose `PendingIntent` broadcasts to a mod receiver
  (`com.grindrplus.QUICK_REPLY`) carrying the conversation/profile id. Keep Grindr's original content intent for the
  tap-to-open.
- `setCategory(MESSAGE)`, add `NotificationCompat.CarExtender` with an `UnreadConversation` (message(s) +
  RemoteInput + reply PendingIntent) so Auto can read and voice-reply.
- Re-post via the original `notify` with the same tag/id so it replaces, never stacks.

### 3. Capture Grindr's sender

- In `init()`, hook `chat.messageHandler.sendMessage`; on first call, stash the handler instance (and any metadata
  builder, `chat.messageHandler.sendMessage.metaData`) in a volatile field. Never block Grindr's own send.
- Provide `QuickReply.send(conversationId, text)` that constructs the same outgoing message Grindr builds (recipient
  = the conversation's profile, body = text) and invokes the stashed handler. If the handler was never captured
  (Grindr sent nothing this session), fall back to constructing it from Grindr's DI if reachable, else report that
  the reply could not be sent and leave the RemoteInput text in the shade.

### 4. The reply receiver (`bridge/NotificationActionReceiver.kt`, extend)

- Add `com.grindrplus.QUICK_REPLY`: read the `RemoteInput` text and the conversation id, call `QuickReply.send(...)`
  off the main thread, then update the MessagingStyle notification to append the just-sent line (so the shade shows
  it like a real messaging app). This receiver runs in Grindr's process, where the stashed handler lives.
- Register this action for a receiver that lives in Grindr's process (the mod registers it at hook init), not only
  the manager's manifest receiver.

### 5. Patch-time Android Auto declaration (`manager/installation/steps`)

- When patching Grindr, add (if absent) a resource `res/xml/automotive_app_desc.xml` with `<uses name="notification"/>`
  and the application `<meta-data android:name="com.google.android.gms.car.application"
  android:resource="@xml/automotive_app_desc"/>`. Use ARSCLib/`ApkModule` as `ApplyMapsApiKeyStep` does, written
  next to the original and renamed over it, before signing. No-op when the declaration already exists.
- This is additive and version-independent; it only affects Auto recognition.

### 6. Settings

- One `SwitchSetting` ("Quick reply from notifications", default on). The hook checks it in `init()`.

## What is left to the builder

- The exact **channel ids / extra keys** that mark message vs tap notifications, and the **extra key carrying the
  conversation/profile id** — resolved during implementation from the 26.0.1 bundle (scanner `show`/`find`, or one
  logged real notification). New catalog keys + recipes if any Grindr class/field is needed (e.g. the push payload
  fields); most of this is framework-level and needs no Grindr names.
- The precise shape of the outgoing message Grindr's sender expects (reuse `ChatTerminal`'s construction of the
  outgoing message content/body/recipient keys).
- Whether tap notifications carry enough to open/create the conversation for a first message, or need a lookup.

## Review focus

- A reply must only ever go to the exact conversation/tapper the notification is about — never a wrong recipient if
  an extra is missing; when the target can't be determined, do nothing and leave the typed text.
- The notify hook must pass every non-message/tap notification through untouched, and never crash Grindr if a
  notification has an unexpected shape (each path in try/catch; on any doubt, post Grindr's original).
- No duplicate/stacked notifications; the rebuilt one replaces by the same tag/id.
- Sender capture must never block or alter Grindr's own outgoing messages.

## Testing

- JVM unit tests for the pure logic: classification from a notification's extras, MessagingStyle/history assembly,
  reply-target extraction, and the receiver's parse of RemoteInput — all without a device.
- On-device: requires a working 26.0.1 install. Confirm: a real incoming message shows the reply box; typing + send
  posts to Grindr and the thread shows it; the notification updates with the sent line; Android Auto (head unit or
  the Desktop Head Unit) reads it and voice-reply works; a tap notification offers reply and sends a chat message.
- Cannot be tested on 26.28.0 (pairip).

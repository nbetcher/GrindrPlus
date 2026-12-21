# Notification quick reply - implementation plan

Rewritten 2026-12-21 to match the corrected design:
`docs/superpowers/specs/2026-12-21-notification-quick-reply-design.md`.

## Rules

- Grindr names go through the name table. New ones are checked by the scanner against the real 26.0.1 and 26.28.0 apps.
- Check any suspicious constant from the decompiler in the bytecode.
- Tests are written with each task and run once at the end. One independent review at the end.
- Nothing is pushed without the owner's OK.

## Task 1 - Chat notifications (done: 046f1c4, 95ade17)

- [x] `hooks/notify/ChatNotification.kt`: which notifications are chats, repeats, merging, unsending. Unit tests.
- [x] `hooks/QuickReply.kt`: complete newer-format chats before posting, under one lock; failed replies; unsend.

## Task 2 - Same treatment everywhere

- [x] Reply (marked as a reply, opens nothing) and Mark as read on both formats.
- [x] Each reply tracked on its own, matched by its text.
- [x] The same message in both formats shows once: same text within 2 seconds, only when one has an id and one doesn't.
- [x] The other person's id is on every chat notification, so banned-profile clean-up finds it.

## Task 3 - Taps

- [x] Tapper from the notification's `sender_id`, or from `TapsReceivedNotification` just before it is posted.
- [x] Own id from Grindr's session. Conversation id: both ids, smaller first, joined by `:`.
- [x] Reply update redirected to the tap when there is no chat notification; tap cleared when there is one.
- [x] Worker's "no conversation" answer filled in, only for a reply from a tap.

## Task 4 - Android Auto label

- [x] `AndroidAutoStep` in all three install flows, before signing. Tests: added, not added twice, real Grindr APK.

## Finish

- [x] App and scanner tests. `aapt2` reads the label back from a patched copy of the real Grindr.
- [x] Independent review; fix what matters.
- [ ] Signed APK (needs a push), then on the phone: newer-format log line, reply to a message, reply to a tap from a
  new person, unsend, mark as read, then Android Auto.

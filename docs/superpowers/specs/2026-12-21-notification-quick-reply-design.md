# Notification quick reply, Android Auto, and tap reply - requirements and design

Date: 2026-12-21, rewritten the same day. This replaces the first version, whose diagnosis was wrong: it said push
messages carry an empty conversation id. They carry the real one; the empty text was a decompiler artifact.

## Requirements

1. Every chat notification offers Reply, and the reply reaches the person the notification is about.
2. Every tap notification offers Reply, which sends that person a chat message.
3. Android Auto reads chat and tap notifications aloud and offers voice reply and mark as read.
4. A reply that didn't go through is shown on the notification. One that did is never shown as failed.
5. A notification is complete when it is first posted, so Android Auto and other apps never see a half-made one.
6. One notification per chat. Clearing, unsending and banned-profile clean-up keep working.
7. Mark as read only clears the notification. It never tells the other person.

### Not included

- Attachments, reactions, or starting a chat with someone the notification isn't about.
- Installing Grindr on a car that runs Android Automotive itself. This is for a phone mirrored to the car.
- Android 8. The conversation features need Android 9.
- Grindr 26.28.0 and later, which can't start when patched.

### Needed from the user

- Patch and reinstall Grindr once: the Android Auto label is part of Grindr's own file.
- Android Auto hides apps that weren't installed from Google Play. In Android Auto's settings, tap Version until
  developer settings unlock, then turn on **Unknown sources**.

## What Grindr 26.0.1 does

- **Older format** (`l10.g`): a full conversation with Reply. Also used for messages over the live connection.
- **Newer format** ("version 2" pushes, `l10.b0`): plain text, with Reply only when the server asks for it. This is
  the likely reason for the missing button; the phone test will confirm it from the mod's log.
- **Taps** (`l10.i0`, or a version 2 push on the tap channel): plain text, never a Reply.
- **Sending** (`QuickReplyReceiver` -> `QuickReplyWorker`): fetches the conversation from the server if it isn't on
  the phone, sends, then adds "you replied" to the notification. It gives up when the two people have never chatted,
  although the next step would create the conversation. A rejected reply is only logged.
- No Android Auto label in the manifest.

## Design

### One place, before posting

Hook `NotificationManagerCompat.notify` and Android's own `notify(tag, id, notification)`. Recognise chats by their
conversation id (`a:b`) and taps by their channel. Everything else passes untouched, and any error posts Grindr's
original. Reading what is showing, merging and posting happen under one lock.

| Arrives as | Posted as |
|---|---|
| Newer-format chat | Conversation with sender, earlier messages, Reply, Mark as read; Grindr's own chat tag and id |
| Older-format chat with Reply | Same, with Reply and Mark as read as cars expect them, and no repeated or lost lines |
| Older-format chat without Reply (Right Now requests) | Conversation look only, so the person's next message can join it |
| Tap, either format | Conversation with one line, Reply, Mark as read; keeps its own tag and id |

### Sending

Always Grindr's own receiver and worker, so there is one send path and nothing can be sent twice. For a tap from
someone never chatted with, the worker's "no conversation" answer is replaced with the details of that one
conversation; Grindr then creates it. Only done for a reply that came from a tap's own button, which still counts when
the tap is already gone: Android Auto may mark it as read before the voice reply.

### After a reply

Grindr's update lands on the person's chat, or on the tap when there is no chat. Each reply is tracked on its own by
the yes or no Grindr's send step ends with. A failed one is marked "May not have sent", in a new notification when
the old one is gone.

### Mark as read

Goes to Grindr's reply receiver with our own action, which is answered before Grindr sees it: clear and stop.

### Android Auto label

A patching step adds an `automotive_app_desc` resource (`<uses name="notification"/>`) and the
`com.google.android.gms.car.application` entry to base.apk, before signing. Skipped when already there. A failure is
reported and the install goes on without it.

## Decisions

- **Rejected: our own receiver and sender.** Grindr's works for every case once the notification is right.
- **Rejected: turning Reply on earlier, in the push data.** The notification would still be the wrong kind for cars, and
  Grindr's update after a reply would fail on it.
- **Rejected: pretending to be installed from Google Play.** The Android Auto setting is the supported way.

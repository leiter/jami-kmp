# Manual test plan — TestFlight build 59 (`ios-extensions` merged with `main`, 2026-12-15)

The TestFlight build from this branch runs a different daemon (built with extension support) and
embeds the AutoAnswer extension. Tick each line on a real iPhone; for the peer side use a second
phone, the Android app, or a desktop Jami. Note the build number and failures next to each line.

## 1. Basics on the new daemon (most important, a failure here blocks a merge)
- [ ] Install from TestFlight over the previous build: the app starts, the account and chats are still there.
- [ ] Send and receive a message in a 1:1 chat and in a group chat.
- [ ] Audio call, both directions: rings, connects, audio both ways, hangs up cleanly.
- [ ] Video call, one direction at least: both pictures show.
- [ ] Send and receive a picture or a file.

## 2. Extensions
- [ ] Settings shows an "Extensions" section; the switch is off on a fresh install.
- [ ] Switch on → the "Available extensions" row appears; it lists AutoAnswer with its icon.
- [ ] Open AutoAnswer: description and preferences show; change the reply text, leave, come back: the change is kept.
- [ ] Enable AutoAnswer for a chat with the toggle in the chat screen.
- [ ] From the peer, send a message to that chat: the automatic reply arrives (the first one can take a few minutes after a fresh start).
- [ ] Disable it in the chat: no more automatic replies.
- [ ] Turn Extensions off in Settings: the chat toggle disappears or shows the "no extension" message; no replies.
- [ ] Kill and restart the app: the switch and the per-chat state are what you left.

## 3. Notification and unread fixes (from `main`, also in build 58)
- [ ] Open a chat with unread messages: its counter clears, in 1:1 and group chats.
- [ ] App in the background: a group message shows a notification with the group name and the sender.
- [ ] Mute a chat: no notification for it; unmute: notifications are back.
- [ ] Tap a notification with the app in the background and with the app killed: the right chat opens.
- [ ] With two accounts: tap a notification for the inactive account → it switches and opens the chat.
- [ ] Chat open on screen: a new message in it gives no notification; go Home, new message → notification and the counter goes up (not read while away).

## 4. Android (only if an Android build is made from this branch)
- [ ] Settings opens without a crash; the Extensions section shows only if the daemon supports extensions.
- [ ] Opening a chat and the chat extensions button do not crash.

Report: build number, device/iOS version, and for each failure what you did and what happened.

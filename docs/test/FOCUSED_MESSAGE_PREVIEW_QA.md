# Focused message preview and reply QA

Use a synthetic test notification or controlled test-account chat only. Never use or disclose a personal conversation, credentials, OTP, or draft. Leave the secure-window setting intact; inspect the surface on the test device or via accessibility, and do not try to bypass Android's protected screenshot behavior.

## Before and after

The activity uses `adjustResize`, as before, but explicitly opts in to edge-to-edge decor so Compose's shared `DockedInput` is the only composer bottom-inset owner. Source caveats and suggestion now scroll with the message; only the input stays docked. Web has one current incoming list preview, not a transcript, and its approved bridge opens only the chat list. Native confirmation still uses the selected notification's exact supported RemoteInput action.

## Cases

1. **Portrait 320×568 dp** and **Galaxy S9-width 360 dp**, light/dark, font scale 1.0 and 1.3 (also 2.0 to spot truncation). Tap a long synthetic WhatsApp Web incoming preview. The message, attribution, and “Only the latest captured message is shown” are readable by scrolling. The button says “Open WhatsApp Web”; the help says it opens the chat list, not that the chat itself opens. No historical bubble appears.
2. Tap “Draft a reply.” With both Gboard and the Samsung keyboard where available, the labelled edit field, Cancel and (when there is input) Review sit at the bottom above the keyboard. Use a long or multiline draft to verify the input scrolls internally at two lines and the preview can still scroll independently. Hide/reopen the IME and verify no jump to the status bar and no twice-applied bottom inset. Back first dismisses the keyboard; Cancel leaves the local draft without sending. Test TalkBack focus on the edit field with its value populated (“Reply draft”).
3. With the Web draft filled, enter Review using either on-screen action or IME Next. The keyboard closes and exact text and intended chat remain readable. Cancel or edit without copying. If testing the copy handoff on a controlled account, confirm it opens only the approved chat list and does not type/send. A changed, archived, or revoked preview must not be replaced by a similarly named chat.
4. Repeat the edit/review UI with a synthetic native notification that has an actual RemoteInput action. The field says “Reply text,” review says “Send reply,” and no WhatsApp Web warning appears. Do not use the Send path on a real thread. Confirm the Android test receiver, if configured, receives the chosen synthetic notification's RemoteInput only after explicit confirmation.
5. Regression: system dialog/back, lock, source revocation or a replaced revision must not leave an old draft on screen or continue the handoff; credentials/OTP stay provider-only. Email preview still has its existing actions.

`FocusedNotificationTest` and `InboxReplyTest` cover draft identity, Web-versus-native labels, exact source selection, and stale/unsafe values. Their passes do not claim a native IME geometry pass.

# Signed-in reader evidence acceptance

This milestone is a local synthetic diagnostic, not a way to connect a real account. It keeps the separate cold browser directory for each synthetic source and the same on-phone Mind. There is no production login, session import, send action, or authenticated reader install.

1. On Android launch normal Agent from Home and enter **Check signed-in reader authoring**. A local Mind job admits the fixture check; no hosted or paid model is used.
2. The worker refuses a new unsigned-in link generation, the same-origin profile signed in as a different fixture source, and a signed-out check on the right source. It grants read-only evidence only for the exact current window, origin/document, profile, and link generation, and rechecks them after asynchronous work.
3. The tested browser derives its mapping on three synthetic records. A holdout with four novel exact links is read using the same mapping. When the site's markup changes, the stale mapping fails. The browser derives a different mapping and reads another holdout with it. The receipt contains no records, selectors, cookie, or session identifier.
4. A cold cleanup worker removes the synthetic profiles. The old/default connector state is never opened, copied, or migrated.
5. Release tests cover denied/wrong/stale scope and duplicate or outside record links. Real account login, persistent authenticated Preview/Apply/Undo, thread-specific actions and WhatsApp must pass later independent tests.

## Saved practice connection through Sources

Use Settings → Sources on unlocked Home. Add source → Link practice site enables a fabricated login marker in a dedicated cold browser. No real URL, account, permission, or paid model is involved.

1. Back to Sources → **Learn and review reader**. Check that three practice records and four withheld records were checked. **Refresh practice site** must not be available before Apply.
2. Tap **Apply practice reader**. The mapping is enabled only if the exact source generation, profile, document, sign-in, and device state still pass, and it matches the holdout again.
3. Restart the launcher. Tap **Refresh practice site**: the saved mapping finds four new records in a cold browser without discovery or a model.
4. Tap **Undo practice reader**. Verify this removes the reader but stays linked; learn again if desired.
5. Tap **Unlink practice site** and confirm. Wait for cold storage cleanup success, verify the practice connection disappears from Sources, and try **refresh synthetic reader** in Chat, which must say there is no linked practice site. The same local Mind actions can also be invoked from Chat; real sources must not be touched.

Persistence is limited to the typed mapping and synthetic scope/state in app-private storage. No fixture records or browser session values are passed to the Mind or persisted in the reader store.

## Public compatibility on real Android

Enter **check browser compatibility for WhatsApp** from Agent on the unlocked phone. The bundled profile admits only its public home document and specified static resource hosts. The cold worker uses the real Android WebView UA, disables cookies, input, file access and service-worker network loads, and returns only a fixed category. No QR value, account session, page text or credential goes to the launcher or a model. This is not a cloud Chrome test or a signed-in check. A denied redirect or an inconclusive result does not prove the provider is unsupported; a visible sign-in gate does not prove that linking, reopening a session, reading thread history or replying will work.

## Foreground isolated sign-in

In Sources expand an eligible website and choose **Open isolated sign-in**. The consent dialog must explain that the existing session is not reused and the new browser enables no reader or background activity. Confirm to open the source in its own private browser; without signing in, verify the official public screen is visible, Back closes the whole browser, and Sources → Clear isolated browser revokes the exact directory. Confirm the clear before unlinking. Do not capture link codes or interact with an account in automated QA. A later signed-in test needs explicit user involvement and permission for a narrowly scoped read, preferably against a disposable account.

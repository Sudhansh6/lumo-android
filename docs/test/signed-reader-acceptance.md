# Signed-in reader evidence acceptance

This milestone is a local synthetic diagnostic, not a way to connect a real account. It keeps the separate cold browser directory for each synthetic source and the same on-phone Mind. There is no production login, session import, send action, or authenticated reader install.

1. On Android launch normal Agent from Home and enter **Check signed-in reader authoring**. A local Mind job admits the fixture check; no hosted or paid model is used.
2. The worker refuses a new unsigned-in link generation, the same-origin profile signed in as a different fixture source, and a signed-out check on the right source. It grants read-only evidence only for the exact current window, origin/document, profile, and link generation, and rechecks them after asynchronous work.
3. The tested browser derives its mapping on three synthetic records. A holdout with four novel exact links is read using the same mapping. When the site's markup changes, the stale mapping fails. The browser derives a different mapping and reads another holdout with it. The receipt contains no records, selectors, cookie, or session identifier.
4. A cold cleanup worker removes the synthetic profiles. The old/default connector state is never opened, copied, or migrated.
5. Release tests cover denied/wrong/stale scope and duplicate or outside record links. Real account login, persistent authenticated Preview/Apply/Undo, thread-specific actions and WhatsApp must pass later independent tests.

## Saved fixture lifecycle

Use the normal Agent composer on unlocked Home. The fixture has a fake sign-in marker and an opaque link generation in a dedicated cold browser. It never opens real Sources, enables messaging, changes permissions, or uses paid models.

1. Enter **review synthetic reader**. The Mind admits a local source job. Check that three practice records and four withheld records were checked and that nothing is active yet.
2. Enter **refresh synthetic reader** before applying. It must not read anything from the review entry. Try a second review; it must not silently replace the first.
3. Enter **apply synthetic reader**. The mapping is saved only if the exact link, profile, document, local sign-in, and unlocked device still pass, and it matches the withheld records again.
4. Restart the launcher process. Enter **refresh synthetic reader**. Check that the saved mapping works on four new practice records in a cold browser without discovery or a model call.
5. Enter **undo synthetic reader**. Confirm a cold browser verified removal of the mapping and synthetic sign-in markers. Enter **refresh synthetic reader** again; it must find no saved reader. Do not unlink or interact with any real source.

Persistence is limited to the typed mapping and synthetic scope/state in app-private storage. No fixture records or browser session values are passed to the Mind or persisted in the reader store.

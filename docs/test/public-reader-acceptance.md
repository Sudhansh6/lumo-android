# Public reader acceptance

1. Browser contract: run `python3 docs/test/discover-reader-browser.py` with Playwright Chromium. It exercises the shipped discovery script against unseen fields, record identities on held-out pages, a changed layout, and ambiguous, foreign, duplicate, invisible and account-gated evidence. The replay also uses the exact snapshot page policy and checks that page scripts, frames, images and base overrides do not leak or run.
2. Native contract: run `:app:testReleaseUnitTest :app:assembleRelease`. Tests cover anonymous destination validation, local-network and credential URL denial, typed bounded output, and the exact config preview/Apply/Undo gate.
3. Test phone: from Sources add a disposable neutral static HTTPS fixture with three or more distinct rows. Ask **Learn reader for [exact source]**; verify the preview count, apply once, refresh, and open the exact synthetic result. Restart Lumo, verify refresh still uses the saved mapping, then Undo. Link the same address again and verify the old generation is not reused. Remove the disposable source afterward.
4. Change the fixture markup independently. Verify obsolete mappings fail rather than match unrelated links; ask Lumo to repair, then repeat Apply, refresh and exact open. Confirm there is no APK change. Try the same trigger for an unlinked or signed-in source, and verify the new authoring browser does not fetch it or reuse a browser session. Test an Android provider without local WebView support and confirm failure does not fall back to a signed-in reader.
5. Report browser, JVM and physical evidence separately. This read-only path is not a test of authenticated WhatsApp, live HTML built by scripts, or sending/replying.

No private sources, user credentials, or paid calls are needed.

## Automatic proposal after layout change

Use an anonymous, disposable fixture whose server can switch layouts at the same URL. Learn and apply its initial reader, have the server change the markup, then allow its normal scheduled refresh or use Sources → Sync now. The Mind must reject the old mapping, request no extra page load for the proposal, keep the source error visible, and persist a bounded review proposal with no page contents. Relaunch the app and request **review reader repair for [exact source]**: the proposal must be offered without a browser or model call. Apply, refresh, then undo; attempt to apply the stale proposal after relinking or changing the installed reader and ensure it cannot apply. Never use a signed-in source for this test.

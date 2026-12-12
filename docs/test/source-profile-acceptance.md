# Source profile acceptance

The shipped public reader is anonymous. This probe must not open, inspect, copy, or migrate an existing signed-in session. It accepts only an exact local diagnostic request and fixed synthetic fixtures. No network fetch, login, model call or additional app is needed.

1. Run the release JVM suite. Confirm two independently linked sources sharing an HTTPS origin get different opaque storage names; relinking the same URL rotates its name; mismatched identity and nonexact origins fail closed.
2. On the S9 open normal Agent Chat and submit **Check browser source isolation**. The same check is available as **Check browser storage isolation**. A fresh private browser process selects the exact synthetic source's storage directory before touching WebView. Verify B initially has none of A’s same-origin cookie or local storage, and that A and B keep distinct values across independent cold restarts. A destination outside the fixture origin must not navigate.
3. A new link generation starts empty. Finally the probe erases only its fake markers in the two exact synthetic directories and verifies both remain empty from new cold browsers. The parent rejects any duplicate boot identities or failed cleanup.
4. A previous independent check using named WebView profiles produced a non-empty synthetic storage result in a fresh test profile on the S9, so it is not used for this diagnostic. The alternative does not copy or inspect old named/default profiles.
5. This is a synthetic capability check, not permission to read a real account. Real login, migration and WhatsApp are not enabled.

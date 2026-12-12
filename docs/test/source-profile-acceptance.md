# Source profile acceptance

The shipped public reader is anonymous. This probe must not open, inspect, copy, or migrate an existing signed-in session. It accepts only an exact local diagnostic request and fixed synthetic fixtures. No network fetch, login, model call or additional app is needed.

1. Run the release JVM suite. Confirm two independently linked sources sharing an HTTPS origin get different profile names; relinking the same URL rotates its name; mismatched identity and nonexact origins fail closed.
2. On a supported Android WebView, open normal Agent Chat and submit **Check browser source isolation**. Check that the local diagnostic uses two same-origin profiles: B initially has none of A’s synthetic cookie and local storage; after B explicitly receives its own marker, reopening A in the first browser process still sees A’s marker. The harness blocks an attempted outside navigation and asserts the page stays on the fixture.
3. A new profile process must see both original markers intact and a new link generation completely empty. A third cold process deletes only the synthetic profiles and verifies their names are gone. The parent expects three distinct boot identifiers before reporting success. If a check is interrupted, the only persisted recovery key names the synthetic run to clean up.
4. On a provider that does not advertise WebKit MULTI_PROFILE, the same path reports unsupported without touching any browser profile. A missing or broken runtime is not an invitation to use the default connector profile.
5. No raw cookie, URL from a user, private records, or account login state may leave the test process. No existing source is changed. This is a capability diagnostic, not a claim that authenticated reader authoring or WhatsApp works.

### Independent cold storage check

If the named-profile check cannot establish an empty fresh profile, it must never continue to account data or fall back to the default browser. **Check browser storage isolation** validates a separate design with a new synthetic browser process and opaque data directory for each source generation. It checks A and B on the same origin, verifies their separate cookies/storage after restarting each process, refuses the redirect, and confirms a new link is empty. It clears the known fake markers only in their exact test directories and confirms they stay cleared on a cold reopen. This check does not enable a real source or select a fallback for real accounts.

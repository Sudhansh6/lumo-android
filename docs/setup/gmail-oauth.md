# One-time setup: Gmail with this phone's Google account

Lumo's **Settings → Sources → Add source → Email → Gmail** asks Google for read-only Gmail access
(`gmail.readonly`) for an account already on the phone. Google only grants it to an app registered in a Google
Cloud project as an **Android OAuth client** with Lumo's package name and signing certificate. Do this once
(about 5 minutes), with any personal Google account (it does not have to be the Gmail you'll read).

| Field | Value |
|---|---|
| Package name | `com.sudhansh6.lumo` |
| SHA-1 signing certificate | From the APK you install (see below) |
| Scope | `https://www.googleapis.com/auth/gmail.readonly` |

Use the certificate digest of the **final signed APK**, not a debug keystore unless it actually signed that APK:
`apksigner verify --print-certs path/to/lumo.apk`. In the output, use the signer's **SHA-1**. If the signing certificate
changes, register its required Android OAuth client separately. This setup only enables Gmail; Google Calendar events
come from the phone's synced calendars in **Settings → Sources → Calendar**, with Android's calendar permission and
Lumo's per-account opt-in.

## Steps

1. **Create a project**: https://console.cloud.google.com/projectcreate → name `Lumo` → **Create**, and make sure it's
   the selected project (top bar).
2. **Turn on the Gmail API**: https://console.cloud.google.com/apis/library/gmail.googleapis.com → **Enable**.
3. **Consent screen**: https://console.cloud.google.com/auth/overview → **Get started** → App name `Lumo`, your email as
   support email → Audience **External** → contact email → agree → **Create**.
4. **Scope**: https://console.cloud.google.com/auth/scopes → **Add or remove scopes** → paste
   `https://www.googleapis.com/auth/gmail.readonly` under "Manually add scopes" → **Add to table** → **Update** → **Save**.
5. **Who may use it**: https://console.cloud.google.com/auth/audience → **Test users → Add users** → the Gmail address on
   the phone → **Save**.
6. **Android client**: https://console.cloud.google.com/auth/clients → **Create client** → Application type **Android** →
   Name `Lumo Android` → Package name `com.sudhansh6.lumo` → SHA-1 from the table → **Create**.
   Nothing to download or paste into Lumo: Google matches the client by package name + SHA-1.
7. Wait about 5 minutes, then on the phone: **Settings → Sources → Add source → Email → Gmail** → pick the
   account → Google shows "Google hasn't verified this app" (it's your own project) → **Continue** → **Allow**.

## Notes
- **Testing mode**: while the app is in "Testing" (step 5), Google may ask you to allow again about every 7 days; the
  account row then says "Google access needs to be allowed again" with **Allow**. To avoid that, publish it
  (https://console.cloud.google.com/auth/audience → **Publish app**); unverified personal apps keep working for up to
  100 users with the same warning screen.
- If Google doesn't recognize the Lumo build (`UNREGISTERED_ON_API_CONSOLE`), check the Android client from
  step 6 in the intended project. The package name and SHA-1 must both match; allow a few minutes for propagation.
  Some versions of Google Play services return no details to Lumo. If consent repeatedly closes without granting access,
  check that registration and confirm the chosen account is on the test-user list if the project is still in Testing.
- Read-only: Lumo can't send, delete or change mail. Remove access any time at https://myaccount.google.com/permissions
  or from the account row in Lumo.

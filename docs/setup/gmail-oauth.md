# One-time setup: Gmail with this phone's Google account

Lumo's **Settings → Sources → Email → Use this phone's Google account** asks Google for read-only Gmail access
(`gmail.readonly`) for an account already on the phone. Google only grants it to an app registered in a Google
Cloud project as an **Android OAuth client** with Lumo's package name and signing certificate. Do this once
(about 5 minutes), with any personal Google account (it does not have to be the Gmail you'll read).

| Field | Value |
|---|---|
| Package name | `com.sudhansh6.lumo` |
| SHA-1 signing certificate | `70:77:62:AA:6B:D0:9E:76:79:4A:49:E8:F0:A8:40:DA:EC:6E:42:2B` |
| Scope | `https://www.googleapis.com/auth/gmail.readonly` |

The SHA-1 is the key that signs Lumo's release builds (`~/.android/debug.keystore` on the build Mac; checked against
the built `app-release.apk`). If that keystore ever changes, add a second Android client with the new SHA-1:
`keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android | grep SHA1`.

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
7. Wait about 5 minutes, then on the phone: **Settings → Sources → Email → Use this phone's Google account** → pick the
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

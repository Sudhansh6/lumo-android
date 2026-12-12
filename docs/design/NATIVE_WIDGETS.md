# Official Android widgets

## First slice

**Apps → Official widgets** is an optional native sheet; it remains available independently of Home recommendations. It lists actual Home widget providers Android returns for the current unlocked personal profile. It respects hidden-from-picker providers, does not enumerate a work profile, and uses app/component identity, never a label match. In the general sheet, recent (one hour) package identities from the already-permitted notification listener can rank a few suggestions. No notification bodies, previews, provider data or requests go to the Agent or cloud. A Focus has separately scoped placements and does not inherit global notification suggestions.

In this sheet, **Add** is the only entry into Android's widget binding flow. A recommendation is not consent. The host uses one dedicated host ID, Android approval when required, and the provider configuration activity when declared. An exact transaction validates the returned ID (when supplied) and exact bound provider/profile before it saves. Android is allowed to omit an ID for provider setup, in which case the persisted pending ID and bound identity must still match. Failed/cancelled additions clean up their own ID, and explicit removal only removes the one scoped ID. Native `AppWidgetHostView` keeps all widget clicks user-driven; Lumo never simulates or copies its actions, and no widget is displayed while Lumo is locked or the sheet is paused.

- A relevant door app may expose an official widget. A matching label does not establish a door app's identity, actions, or permissions. Never fabricate an unlock widget.
- An official calendar widget and Lumo's own **Coming up** card are separate choices. The latter stays generated from Lumo's permitted calendar sources and can already be used without adding a native widget.

## Verification before shipping

A static debug-only neutral provider (`[Test] Static widget fixture`) has no tap action, credentials, sensors, network, or production manifest entry. Use it or a similarly benign fixture to cover Android 10+ bind accept/refuse, exact provider/callback, setup completion/cancel, lock while binding/hosted, removal/re-add, process restart/rotation, and Focus isolation. Use a separate neutral configure fixture for the configure UI. JVM fixtures here cover recommendation and consent-state decisions without hosting or invoking any real widget.

A reviewed Home skill can use a `widget` action with the exact installed package or `package/full.WidgetReceiver`. The package-only form is shown only when one eligible provider matches. Home checks current local inventory before displaying it and again on tap. The tap opens the exact provider's review; it cannot bind a widget. **Add** is a separate user action, with the existing Android bind/configure flow. No provider output crosses into the Home renderer or Agent. This does not yet host widgets inline on Home or detect arrival at a configured home. The existing country/timezone travel signal must not be used as a home geofence.


Official references: [Android widget host](https://developer.android.com/develop/ui/views/appwidgets/host), [AppWidgetHost](https://developer.android.com/reference/android/appwidget/AppWidgetHost), [AppWidgetManager](https://developer.android.com/reference/android/appwidget/AppWidgetManager).

Android 10 supports the official widget shelf for the unlocked system user only. Newer versions additionally use Android’s managed-profile check.

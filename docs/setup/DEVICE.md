# Lumo Android setup

## Android emulator for Home, Search, and Focus

On an x86_64 Android emulator (Android 10 or later), build the opt-in debug APK:

```sh
./gradlew -PlumoEmulator=true :app:testDebugUnitTest :app:assembleDebug
adb -e install -r app/build/outputs/apk/debug/app-debug.apk
adb -e shell am start -n com.sudhansh6.lumo/.MainActivity
```

Use synthetic data. This build omits the bundled ARM speech library and cannot assemble a release. Search falls back to lexical results when the emulator lacks the embedding library. It does not replace checks on the S9 for Samsung gestures, live voice, physical scans, or handoffs to installed apps.

To check trip isolation against two synthetic bookings, run the smoke test on a
disposable emulator where Lumo is **not** installed yet. The script installs the
debug build and adds only its synthetic fixtures:

```sh
bash docs/test/focus-search-smoke.sh emulator-5554 app/build/outputs/apk/debug/app-debug.apk
```

## Configure the nightly brain

Create `config.json` locally using `config.example.json` as a template. Set an OpenAI-compatible `baseUrl`, API key, chat `model`, and optionally `transcribeModel` (for example `whisper-1`; use `null` to disable cloud transcription). Keep the config private. Lumo reads it from its private app files and never logs the API key. Without a valid config, the brain does nothing and logs `LumoBrain: no config`.

Push the config to a connected device (works with release builds too):

```sh
adb push config.json /sdcard/Android/data/com.sudhansh6.lumo/files/config.json
```

At app startup or before a brain run, Lumo validates this external app-files copy, moves a valid config into its private files directory, and removes the external copy.

Grant calendar access if desired (calendar context is omitted when permission is denied):

```sh
adb shell pm grant com.sudhansh6.lumo android.permission.READ_CALENDAR
```

The brain runs daily, scheduled for the next local 03:00 with network and battery-not-low constraints. A quiet **Refresh** control runs it on demand. Debug builds also accept `--ez refresh true` when launching `MainActivity`.

The context includes recent notifications, calendar events, recent note transcripts, the current view and bounded memory. Configure an OpenAI-compatible endpoint; requests use `/chat/completions` and optional `/audio/transcriptions`.

## Device setup (already applied to the S9)

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell pm grant com.sudhansh6.lumo android.permission.READ_LOGS
adb shell pm grant com.sudhansh6.lumo android.permission.RECORD_AUDIO
adb shell pm grant com.sudhansh6.lumo android.permission.READ_CALENDAR
adb shell pm grant com.sudhansh6.lumo android.permission.CAMERA
adb shell appops set com.sudhansh6.lumo SYSTEM_ALERT_WINDOW allow
adb shell appops set com.sudhansh6.lumo WRITE_SETTINGS allow
adb shell cmd notification allow_listener com.sudhansh6.lumo/com.sudhansh6.lumo.LumoNotificationListener
adb shell cmd notification allow_dnd com.sudhansh6.lumo
adb shell settings put secure enabled_accessibility_services com.sudhansh6.lumo/com.sudhansh6.lumo.ShellAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell cmd role add-role-holder android.app.role.HOME com.sudhansh6.lumo
adb shell cmd overlay enable-exclusive --category com.samsung.internal.systemui.navbar.sec_gestural_no_hint
adb shell settings put global navigation_bar_gesture_while_hidden 1
adb shell settings put global navigation_bar_gesture_hint 0
```

The shell hides the status and navigation bars while Lumo is foreground. Android 10 Wi-Fi controls open the system Wi-Fi/Internet panel; Bluetooth and airplane mode open their Android settings surfaces.

Side key (Bixby): double press = VoiceNoteActivity (another double press = Done; a tap above the sheet switches to VideoNoteActivity, already recording). While the camera is in front, a double press is its shutter. A single press does nothing. `KeyWatcherService` reads the key edges from logcat (`READ_LOGS`), the same with the screen on or off. On the current Samsung build, `adb shell input keyevent 1082` injects `KEYCODE_UNKNOWN` with scan code 0, so it does not verify the custom filter; verify with a physical side-key press while the device is unlocked.

Debug builds include a synthetic edge broadcaster that feeds timed events to that same classifier and gesture router. It requires the accessibility service to be enabled. If microphone permission is granted, the single route starts recording; temporarily set the app-op to `ignore` (then restore its prior mode) to test without recording. Run one command at a time and wait for its route to finish before the next test. Add `--ez safe_preview true` to the double command to log the production `VideoNoteActivity` target without opening the camera or requesting keyguard dismissal.

```sh
adb shell appops set com.sudhansh6.lumo RECORD_AUDIO ignore
adb shell am broadcast -n com.sudhansh6.lumo/.DebugSideKeyReceiver -a com.sudhansh6.lumo.DEBUG_SIDE_KEY --es gesture single
adb shell appops set com.sudhansh6.lumo RECORD_AUDIO allow
adb shell am broadcast -n com.sudhansh6.lumo/.DebugSideKeyReceiver -a com.sudhansh6.lumo.DEBUG_SIDE_KEY --es gesture double --ez safe_preview true
adb shell am broadcast -n com.sudhansh6.lumo/.DebugSideKeyReceiver -a com.sudhansh6.lumo.DEBUG_SIDE_KEY --es gesture hold
```

With the phone unlocked, open the dialer UI with `adb shell am start -n com.sudhansh6.lumo/.DialerActivity`. Use `--ez debug_contacts_preview true` in a debug build to show the redacted contacts preview without querying personal contacts.

## Optional dialer role

Choose **Lumo Settings → Phone → Default phone app** to open Android’s role chooser. Declining leaves the current dialer unchanged. To switch back, open the same row and select the previous Phone app in Android’s Default apps. No setup script or app action should assign the role silently.

Lumo uses `TelecomManager.placeCall` and a system-bound `InCallService`; Telecom owns emergency routing and ringing. Incoming and ongoing notifications contain no caller information. The over-keyguard activity contains only generic call controls. Caller identity, previous calls and a recent non-security-code text (only with the corresponding local permissions), and typed local lookups are confined to the unlocked activity. No call audio is captured.

## Keyboard

The Galaxy S9 uses official HeliBoard 4.2 (`helium314.keyboard`) with Lumo Jade colors, rounded bordered keys, Manrope, hidden key hints, and the emoji key enabled on the bottom row. Tap the 🙂 key beside the comma to open the emoji picker. The picker uses Google Noto Color Emoji 2.057 from the [official repository](https://github.com/googlefonts/noto-emoji), loaded through HeliBoard's separate emoji-font setting; this is Google-style artwork, not Apple's exact emojis. Font SHA-256: `15671215ab769fdc7162a045d56fd7d7e477c51b04e6b3c761d914d8fdd6cc44` (SIL Open Font License 1.1). The verified keyboard APK SHA-256 is `69b2b2fb349934371b1ed2d3569541cc0bda987f8aaf5eb5f5b157961f76de86`. Its permission list has no `INTERNET` permission; `READ_CONTACTS` is requested but remains denied.

Restore Samsung Keyboard, then disable HeliBoard:

```sh
adb shell ime set com.samsung.android.honeyboard/.service.HoneyBoardService
adb shell ime disable helium314.keyboard/.latin.LatinIME
```


## Lock surface

At every screen-off (except during calls, ringing alarms or an active recorder) Lumo arms `LockSurfaceActivity` above One UI's secure keyguard; the keyguard itself is untouched and still does PIN/fingerprint. Swipe up hands over to the bouncer; any unlock lands on Lumo Home. To turn the surface off (the One UI lock screen comes back unchanged), then back on:

```sh
adb shell pm disable com.sudhansh6.lumo/.LockSurfaceActivity
adb shell pm enable com.sudhansh6.lumo/.LockSurfaceActivity
```

Changing a component state restarts Lumo's process, so run `docs/after-install.sh` afterwards (it rebinds the side-key service).

## Undo

Restore the Galaxy S9's previous three-button navigation configuration (before Lumo gesture setup):

```sh
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton
adb shell settings put global navigation_bar_gesture_while_hidden 0
adb shell settings put global navigation_bar_gesture_hint 1
```

Restore Samsung Home and the earlier debloat/animation settings if needed:

```sh
adb shell cmd role add-role-holder android.app.role.HOME com.sec.android.app.launcher
sh docs/debloat/restore-tier1.sh && sh docs/debloat/restore-tier2.sh
adb shell settings put global window_animation_scale 1; adb shell settings put global transition_animation_scale 1; adb shell settings put global animator_duration_scale 1
```

## Lumo banners (replaces Android heads-up pop-ups)

Settings → Notifications → **Lumo banners**. When on, new notifications that would pop up (importance high, allowed by Do Not Disturb, not a full-screen call or alarm) appear as a Lumo card at the top of the screen; swipe up to dismiss, swipe down to open Lumo's Notification Center, tap to open. Android's own heads-up pop-ups are turned off through the global setting SystemUI reads. Lumo saves the previous value first and writes it back when you turn the switch off.

One-time grants (the switch shows which are missing):

```sh
adb shell pm grant com.sudhansh6.lumo android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.sudhansh6.lumo SYSTEM_ALERT_WINDOW allow
```

Restore native pop-ups by hand (for example, if Lumo was uninstalled while the switch was on):

```sh
adb shell settings put global heads_up_notifications_enabled 1
adb shell settings get global heads_up_notifications_enabled   # expect 1
```

For the connected S9, build the normal arm64 release and run
`bash docs/setup/install-lumo.sh path/to/app-release.apk` as soon as the APK is
ready. Use `--check` to validate version, architecture, and signing without
installing. The script only updates the existing package in place, then opens
Home; the [day-to-day checklist](../test/DAY_TO_DAY.md) is the separate runtime
verification. If signing differs, use the original build setup, never an
uninstall or another package.

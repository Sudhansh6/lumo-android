# Debloat log (revert: adb shell pm enable --user 0 <pkg>)
- Never disable (camera quality and features, PLAT-1; SamsungCameraTest enforces it): com.sec.android.app.camera, com.samsung.android.provider.filterprovider, com.samsung.android.bixbyvision.framework, com.samsung.android.visionintelligence, com.samsung.android.aremoji, com.samsung.android.app.camera.sticker.facearavatar.preload, com.samsung.android.livestickers, com.sec.android.mimage.photoretouching, com.sec.android.gallery3d, com.samsung.android.camerasdkservice
- 2026-11-19 disabled com.hiya.star (Package com.hiya.star new state: disabled-user) · revert: adb shell pm enable --user 0 com.hiya.star
- 2026-11-19 disabled com.samsung.android.app.social (Package com.samsung.android.app.social new state: disabled-user) · revert: adb shell pm enable --user 0 com.samsung.android.app.social
- 2026-11-19 disabled com.samsung.android.da.daagent (Package com.samsung.android.da.daagent new state: disabled-user) · revert: adb shell pm enable --user 0 com.samsung.android.da.daagent
- 2026-11-19 disabled com.samsung.android.game.gos (Package com.samsung.android.game.gos new state: disabled-user) · revert: adb shell pm enable --user 0 com.samsung.android.game.gos
- 2026-11-19 disabled com.samsung.android.dynamiclock (Package com.samsung.android.dynamiclock new state: disabled-user) · revert: adb shell pm enable --user 0 com.samsung.android.dynamiclock
- 2026-11-19 disabled com.samsung.android.svcagent (Package com.samsung.android.svcagent new state: disabled-user) · revert: adb shell pm enable --user 0 com.samsung.android.svcagent
- 2026-11-19 disabled com.spectrum.cm.headless (Package com.spectrum.cm.headless new state: disabled-user) · revert: adb shell pm enable --user 0 com.spectrum.cm.headless
- deviceidle whitelist +com.sudhansh6.lumo (05:06 UTC); revert: adb shell dumpsys deviceidle whitelist -com.sudhansh6.lumo

## 19 Nov 11:41 — Lumo granted every declared permission (user: "give Lumo whatever permissions it needs, even system logs")
Runtime: SMS (read/receive), call log, phone state, fine/coarse/background location, activity recognition, accounts, contacts, calendar, storage, camera, mic, call phone.
Development (adb only): READ_LOGS, DUMP, BATTERY_STATS, PACKAGE_USAGE_STATS, WRITE_SECURE_SETTINGS. Appops: GET_USAGE_STATS, WRITE_SETTINGS, SYSTEM_ALERT_WINDOW allowed. DND access allowed.
Revert any: `adb shell pm revoke com.sudhansh6.lumo android.permission.<NAME>`; `adb shell appops set com.sudhansh6.lumo <OP> default`; `adb shell cmd notification disallow_dnd com.sudhansh6.lumo`.
Manifest: requestLegacyExternalStorage=true (Android 10 reads of user exports in Downloads).

## 19 Nov 11:57 — Samsung launcher: Home screen layout → "Home screen only" (user: swipe up still opened Samsung's app drawer)
Samsung's launcher provides Recents (quickstep); swiping up from Recents opened its Apps drawer. "Home screen only" removes that drawer; Recents still works. Lumo stayed the HOME app (set Samsung launcher as home for ~20 s to open its settings, then `cmd package set-home-activity com.sudhansh6.lumo/.MainActivity`).
Revert: make the Samsung launcher home, open Home screen settings → Home screen layout → "Home and Apps screens", then set Lumo home again.

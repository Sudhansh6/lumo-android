# Lumo

An Android home screen that shows what needs you now — messages to answer, orders arriving, the next trip — and lets you search or ask across your notes, mail, calendar and the sites you follow.

Most of Lumo runs on the phone. Cloud AI is optional, asked for once, and every request passes a local privacy check first.

## Build

Requirements: Android Studio (or the Android SDK + JDK 17), an arm64 Android 10+ phone.

```sh
./gradlew testDebugUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/*.apk
```

Then set Lumo as the default home app and grant notification access when asked. Cloud AI needs your own OpenRouter key (Settings → AI).

## Layout

- `app/src/main/java/com/sudhansh6/lumo/` — the app (Kotlin, Jetpack Compose).
- `app/src/main/assets/skills/` — Home skills: when a row appears and what it offers.
- `app/src/main/assets/recipes/` — read-only site recipes (for example Google Flights prices).
- `app/src/main/assets/connectors/` — page readers for followed sites.
- `docs/RULES.md` — how Lumo is built (engine vs skills). `docs/SPEC.md` — flows, open requests and status. `docs/setup/` — device setup.

## Status

Personal project, tested on a Samsung Galaxy S9. Some features (the side-key shortcut) are Samsung-only.

## License

Lumo is licensed under the [Apache License 2.0](LICENSE). Bundled third-party files keep their own licences, next to
them in `app/src/main/assets/` (fonts under the SIL Open Font License, OpenUI lang-core and zod under MIT, the speech and
embedding models under their model licences, airports from OurAirports in the public domain).

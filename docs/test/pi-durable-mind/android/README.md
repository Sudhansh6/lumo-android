# Pi Durable inside Android Lumo

The single Lumo APK packages `@earendil-works/pi-durable` 1.9.1. The worker loads immutable APK JavaScript in a private process at a reserved HTTPS base URL. It denies all requests except the two immutable app assets and applies a no-network Content Security Policy. The worker has no page-facing native interface and never shares its browser storage with Sources. Android passes a bounded, metadata-only wake and validates a bounded receipt. Both the actual Pi Durable journal and the receipt cache use local IndexedDB. The check uses an internal deterministic fixture instead of a paid model; it does not route real sources, ordinary Chat, or paid requests.

## Reproduce

1. Run `bash docs/test/pi-durable-mind/android/build.sh` with Node 22.19+ and its npm. The script installs lockfile-pinned packages without lifecycle scripts and writes the checked-in asset.
2. Run `node docs/test/pi-durable-mind/android/portable.test.mjs /path/to/chromium /absolute/path/to/app/src/main/assets/mind-device/pi.js`. The test uses two browser processes sharing one isolated profile, kills the first after it commits, checks the same receipt and a single submission after restart, rejects wrong policy and altered replay, and rejects a fetch through the page's policy.
3. Update Lumo in place, stop any Mac test host and remove its USB forwarding. In Settings → Diagnostics tap Run next to **Check on-device Mind**. Restart the app without clearing data and repeat within five minutes. The restart message requires a different Android worker instance and a receipt returned from existing durable storage, rather than merely a reconstructed deterministic result.
4. Check that Lumo launches normally and no second app, permission, model call, or source action was added. Confirm by actual device test before reporting this result.

The health check validates local hosting and replay. It is not the full Mind design, a browser connector, or evidence that all user actions route here.

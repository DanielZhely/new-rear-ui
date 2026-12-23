# Shade animations and AOD slider verification

The latest Codex handoff was awaiting final installation verification. That verification is complete.

- Drawer, notification shade and quick settings share ShellOverlay.LiveBackdrop. Its display capture and CPU luminance readback now run about every 200ms instead of 33ms, reducing configured capture work by about six times. Animation rendering keeps its independent cadence. Contents behind glass refresh at approximately 5 Hz; this is a tradeoff in background refresh, not an animation frame-rate cap.
- AOD entry and every fresh lock reset slider opacity, preventing an old double-tap fade from leaving an invisible but active slider. Both visibility regressions failed before the correction and pass afterwards.
- The successful-frame scheduling test failed at the earlier capture cadence and passes with the new interval.

The combined debug build, unit suite and lint passed: **1,459 tests, zero failures/errors/skips; zero lint errors and 341 warnings**. Physical animation FPS and every AOD gesture path were not benchmarked or visually certified.

Installation completed with `ANDROID_SERIAL=192.168.0.97:32877 ./build-install.sh`. Pulling the installed APK confirmed an exact match to the built SHA-256 `45e1774cbd703c4b7036b82524ab36fd7d18f851a5f0d703347d2dbfb6dd5950`. The original debug certificate remains `afe903a836a368668f077d16d56de6d260554d8bc3c358cd07d4624f9a1958e0`.

Before/after comparison found zero changed configuration fields and identical notification-access grants. Foreground service, notification listener and new main/rear/root-helper processes were running. Post-install logs had zero app fatal exception blocks.

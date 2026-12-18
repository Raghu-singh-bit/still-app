# Still — Version 1.0

## Changelog
- **v1.0**:
  - Completely removed Device Admin, Timer Strict Lock, and all uninstall lock features.
  - Added Smart YouTube Quiet Filter (auto-classifies educational vs. distracting channels on-device).
  - Added Quiet Pause overlay with 3-second grace period and one-tap channel whitelisting.
  - Updated GitHub Actions workflow (`checkout@v6`, `setup-java@v5`, `upload-artifact@v7`) with direct APK download (`archive: false`).
  - Established sequential versioning (`v1.0` -> `v1.1` -> `v1.2`).

## How to Upload to GitHub (Important!)
1. Extract `Still-v1.0.zip` into a folder on your PC.
2. Open that folder — you should directly see `app`, `.github`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, and `README.md`.
3. Select **all items inside** (do NOT upload an outer wrapper folder) and drag them into your `still-app` repo root on GitHub so they overwrite the old `app/` folder.
4. Go to **Actions** -> **Build Still v1.0 APK** -> download **Still-v1.0-APK** (`app-debug.apk`).

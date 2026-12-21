# Still — v1.5

Minimalist OLED-black digital wellbeing app (`com.still.wellbeing`).

## v1.5 Bug Fixes & Optimizations
- **Fixed YouTube Auto-Resuming After "Back to Study"**: Switched audio focus request from `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` to permanent `AUDIOFOCUS_GAIN` so YouTube/ReVanced receives `AUDIOFOCUS_LOSS` and stays paused permanently, plus added a 2.2s closing guard so collapsing the player never re-triggers the overlay.
- **Fixed Stuck Overlay & Hardware Back Handling**: Automatically dismisses the Quiet YouTube overlay on app switch or screen-off, and handles hardware Back key inside the overlay.
- **Fixed Stale Preference Reload Storm**: `OnSharedPreferenceChangeListener` now ignores watch-time stat flushes and only reloads rules when `state_v1` or `native_whitelist` changes.
- **Fixed Thread-Safety & Ghost Lock Screens**: Replaced shared `HashMap`s with `ConcurrentHashMap` and verified the limited app is still in the foreground before launching `LockOverlayActivity` (which now also pauses background audio).
- **Fixed False YouTube Matching & Home Autoplay**: Excluded YouTube Music / Studio / Kids / TV from package matching and prevented Home-feed inline autoplay previews from falsely triggering channel blocks.
- **Fixed Productive Exemption Leak**: Reset `lastYtVerdict` when leaving a watch page so YouTube daily limits apply normally outside educational videos.
- **Fixed Zombie Whitelist Channels**: Removing a channel added from the native overlay now removes it from both JS state and `native_whitelist`.
- **Fixed Screen-Off Usage Inflation & IST Midnight Reset**: `UsageStatsHelper` closes active sessions on `SCREEN_NON_INTERACTIVE`, and JS uses local timezone date keys plus wall-clock accurate Pomodoro/Focus timers that survive WebView background pausing.

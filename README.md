# Still — v1.3

Minimalist OLED-black digital wellbeing app (`com.still.wellbeing`).

## v1.3 Changes
- **Litho YouTube Parser**: Reads modern YouTube watch pages even when legacy view IDs (`channel_name`, `title`) are absent—extracts `"Go to channel ..."`, `"Subscribe to ..."`, `@handle` rows, and watch-page titles.
- **ReVanced / RVX Package Support**: Detects official YouTube (`com.google.android.youtube`), ReVanced (`app.revanced.android.youtube`), and RVX (`app.rvx.android.youtube`) dynamically for both Shorts blocking and Smart YouTube channel filtering.
- **1.5s Quiet Study Mode Trigger**: Pauses distracting and unclassified/neutral channels in 1.5 seconds when Quiet Study Mode (or a Focus session) is active, without resetting on video playback ticks, and resets cleanly when you leave the watch page.
- **Live Detection Readout**: Displays the last detected channel and verdict inside the Smart YouTube Guard card.

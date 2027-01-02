# SynthDeck Privacy Policy

Last updated: 2026-12-29

**SynthDeck** does not collect, store, track, or transmit any personal data, analytics, advertising identifiers, or usage telemetry.

- **Fully Offline Playback:** All MIDI synthesis, SoundFont (`.sf2` / `.sf3` / `.cfg`) loading, audio visualization, and WAV exporting run locally on your device.
- **No Network Permission:** SynthDeck does not declare the Android `INTERNET` permission and cannot make network connections.
- **No Ads or Analytics SDKs:** No third-party ad networks, crash trackers, or telemetry libraries are bundled in SynthDeck.
- **Storage Access (SAF):** Audio files and SoundFont folders are accessed strictly through Android's Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` / system file picker) only for the files and folders you explicitly choose.
- **Optional Permissions:**
  - `BLUETOOTH_CONNECT` is requested only when scanning for Bluetooth MIDI controllers (USB MIDI requires no permission).
  - `POST_NOTIFICATIONS` is requested on Android 13+ only to display playback control notifications.
- **Optional External Links:** Only if you choose to tap an external project, documentation, or support link in About, Getting Started, or CFG Studio will your device's web browser open that HTTPS page outside the app.

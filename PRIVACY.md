# SynthDeck Privacy Policy

Last updated: 2026-12-27

**SynthDeck** does not collect, store, track, or transmit any personal data, analytics, advertising identifiers, or usage telemetry.

- **Offline-First Playback:** All MIDI synthesis, SoundFont (`.sf2` / `.sf3` / `.cfg`) loading, audio visualization, and WAV exporting run locally on your device.
- **No Ads or Analytics SDKs:** No third-party ad networks, crash trackers, or telemetry libraries are bundled in SynthDeck.
- **Storage Access (SAF):** Audio files and SoundFont folders are accessed strictly through Android's Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` / system file picker) only for the files and folders you explicitly choose.
- **Network Permission (`INTERNET`):** Declared for explicit `http://` or `https://` audio link intents; the app manifest registers only local `content` / `file` filters and SynthDeck never initiates background network connections.
- **Optional External Links:** Only if you choose to tap an external project or support link in the About dialog will your device's web browser open that HTTPS page outside the app.

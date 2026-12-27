# TiMidity AE Reborn - maintainer notes

> **Archive notice:** Historical maintainer notes from the initial v4.0.0 rebuild. For current public release builds (`app.synthdeck.player`), signing, tests, and native packaging, see [BUILD-PUBLIC.md](BUILD-PUBLIC.md).

This tree is a full rebuild of TiMidity AE 3.0.5
(`com.xperia64.timidityae`, versionCode 95) from the upstream GPL-2.0
sources (https://github.com/xperia64/timidity-ae, branch `3.0`, head
`dc4e2d0`), modernized for Android 8-16 and extended. It installs side by
side with the original as `com.xperia64.timidityae.reborn` (`.debug`
suffix on debug builds; versionCode 100, versionName 4.0.0, minSdk 24,
targetSdk 36). License and attribution are unchanged (`LICENSE`).

## Building

- JDK 21, Gradle 8.14.3, AGP 8.13.0, compileSdk 36, build-tools 36,
  NDK 29.0.14033849, CMake 4.1.1.
- `tools\build-android.ps1 -Tasks ':app:assembleDebug :app:testDebugUnitTest'
  -LogName buildN -ExtraArgs '-Pabis=x86_64'`, then poll
  `logs\buildN.exit.txt`. `-Pabis=arm64-v8a` builds the phone target;
  x86_64 is the emulator target.
- `tools\verify-16kb.ps1 [-Apk <path>]` must report 16 KB alignment for
  `libtimidityplusplus.so`, `libsoxhelper.so` and
  `libfluidsynth_jni.so` before an APK is shipped.
- Unit tests: `:app:testDebugUnitTest` (65). Instrumented:
  `:app:connectedDebugAndroidTest` (6 per device). The instrumented run
  uninstalls the app, so SAF grants and staged songs must be redone.

## Engines

Two back ends sit behind `synth/EngineManager` and
`synth/SynthesisEngine`; `JNIHandler` and the player path call
`EngineManager.active()` instead of TiMidity directly.

- **TiMidity++** (default): the upstream engine, all file formats,
  external soundfonts through the SAF plumbing below.
- **FluidSynth 2.6.3** (experimental, selectable in TiMidity++ Settings):
  SF2 and SF3 (libsndfile), GUS `%font` bank mapping with the same result
  as TiMidity++, and live USB/Bluetooth MIDI input. GLib is not used; the
  CMake config headers are checked in and gcem is vendored.

Transport semantics: a single file stops at its declared length;
repeat-one loops it; a multi-file queue advances to the next entry. The
media session is a Media3 `MediaSessionService` with notification and
lockscreen transport.

## Storage and SoundFonts (in place)

SoundFonts are read in place; sample data is never copied into app storage.

- The user picks a folder once (SAF `ACTION_OPEN_DOCUMENT_TREE`); the tree
  URI is persisted and survives reboots. `util/SoundfontVault` owns the
  bookmark, a bounded scan, and the staging of selected configs.
- For a selected `.cfg`, `files/sf-cfg/<sha1>/` holds a copy of the cfg
  plus a 9-byte `fd://N` stand-in for the referenced SF2. The generated
  `timidity.cfg` gets `source "<staging>/.../x.cfg"`; the cfg's own
  `%font NAME 0 <bank>` lines resolve relative to that directory, and the
  native layer opens the stand-in, which carries the real descriptor for the
  original document.
- Paths are written quote-safe (a quote character the path does not contain
  is chosen; TiMidity's config reader has no backslash escapes) and configs
  are read/written as UTF-8. Japanese and space-containing paths are the
  primary tested case.
- `MANAGE_EXTERNAL_STORAGE` is an optional opt-in and is never
  auto-requested; the SAF flow works with it denied.
- Batch export walks an SAF input tree, stages each MIDI through `fd://`,
  renders through the service, and writes WAV through an SAF output
  descriptor. Nothing is bulk-copied into app storage.

## What 4.0.0 changes (summary)

- Native: the audited JNI/native defects - `flushIt` signature, lyric
  bounds clamp, sox NULL/overflow guards, atomic control handshake, dlopen
  removal, pthread detach, `System.loadLibrary` instead of absolute
  `dlopen`, 64-bit sample positions, mips/mips64 dropped, 16 KB ELF
  alignment.
- Platform: explicit `exported`, `RECEIVER_NOT_EXPORTED` with
  package-scoped sends, immutable `PendingIntent`s, foreground-service
  type/permission, POST_NOTIFICATIONS, no startup permission gate, scoped
  storage only, deserialization hardening.
- App: WAV header math fixed, audio focus and noisy handling, Media3 media
  session, playlist moved to RecyclerView + ItemTouchHelper (grip drag, row
  menu, literal-search fallback), tablet two-pane layout, level meter, A-B
  repeat, spectrum, piano roll, tempo/transpose, DSP page, per-song
  settings, SAF batch export.
- SoundFonts: rewritten manager (add/remove/move/enable, library
  multi-select, sfArk extraction), SF3 on FluidSynth, GUS `%font` parity,
  UTF-8 and space-safe config handling.

## Release signing

Only the debug keystore is used. No release key is generated or stored in
this repository; that remains a product decision.

# SynthDeck

**Open-source Android MIDI / SoundFont (`.sf2` / `.sf3` / `.cfg`) player — built for people who still love customizing how their local MIDI library sounds.**

手元の MIDI ファイル（`.mid` / `.kar` / `.rmi`）や MOD・音声ファイルを、お気に入りの SoundFont（`.sf2` / `.sf3`）や TiMidity++ の `.cfg` 設定でじっくり鳴らせる Android 音楽プレーヤーです。

---

## Credits / クレジット

xperia64 氏の [TiMidity AE](https://github.com/xperia64/timidity-ae) をもとに、TiMidity++（unko 版）の改良を取り入れた非公式フォークです。
土台を築いてくださった作者の皆様に感謝いたします。

An unofficial fork based on [TiMidity AE](https://github.com/xperia64/timidity-ae) by xperia64, incorporating enhancements from the custom "unko" build of TiMidity++. Many thanks to the original authors for their work.

- **Core Open-Source Projects & Default SoundFont**
  [TiMidity++](https://timidity.sourceforge.net/), [FluidSynth](https://www.fluidsynth.org/), [SoX](https://sox.sourceforge.net/), **TimGM6mb.sf2** (Tim Brechbill & David Bolton), and AndroidX / Material Components / Media3.

---

## What SynthDeck Adds / 主な機能

- **Dual Synthesis Engines (`TiMidity++` + `FluidSynth 2.6.3`)**
  Switch backends cleanly in Settings — with GUS `.cfg` bank/drum/`amp`/`pan` mapping parity even on FluidSynth, plus `.sf3` support.
- **Zero-Copy External SoundFonts & `.cfg` via Android SAF**
  Select your SoundFont folder once; huge `.sf2` / `.sf3` files and Japanese/space-containing `.cfg` setups are read in place via `fd://` staging without requesting All Files Access (`MANAGE_EXTERNAL_STORAGE`).
- **60fps Audio-Synced Studio Piano Roll**
  Horizontal scroll or vertical falling mode, `0.2x`–`2.0x` speed adjustment + two-finger pinch zoom, live polyphony readout, and automatic Bluetooth A2DP/LE/SCO vs local speaker latency compensation + manual millisecond trim.
- **Live Per-Channel Mixer & Cross-SoundFont Hot-Swapper**
  Mute, multi-solo, adjust channel levels, or swap any instrument mid-song across all `.sf2` / `.cfg` presets in your library — with optional per-song preset saving.
- **64-Band Dual-Rate FFT Waterfall, Live Freeverb & Tools**
  Real-time Freeverb output trim (`%`), clarified DSP presets, tempo & transpose, A–B repeat, synced lyrics, SAF WAV/batch export, and USB/Bluetooth MIDI keyboard input.

---

## Screenshots

| Piano Roll | Live Channel Mixer & Meters | 64-Band FFT & Waterfall |
|---|---|---|
| ![Piano Roll](fastlane/metadata/android/en-US/images/phoneScreenshots/1.png) | ![Channel Mixer](fastlane/metadata/android/en-US/images/phoneScreenshots/2.png) | ![FFT Spectrum](fastlane/metadata/android/en-US/images/phoneScreenshots/3.png) |

---

## Download & Install / 入手方法

- **GitHub Releases / Obtainium:** Download the latest signed APK from [GitHub Releases](https://github.com/syombolic2525/synthdeck/releases) (`arm64-v8a` for modern 64-bit devices, `armeabi-v7a` for 32-bit devices), or track updates directly in Obtainium using this repository URL.
- **Default Built-in SoundFont:** Bundles unmodified `TimGM6mb.sf2` (GPLv2) so you can play immediately, then point SynthDeck to any `.sf2`, `.sf3`, or TiMidity `.cfg` folder on your device.

---

## Build from Source

See [BUILD-PUBLIC.md](BUILD-PUBLIC.md) and [REBORN.md](REBORN.md) for SDK/NDK versions, 16 KB ELF alignment checks, and public release (`-PpublicRelease=true`) build commands.

## Privacy & License

- Privacy policy: [PRIVACY.md](PRIVACY.md) (no ads, no analytics, no telemetry).
- License: [LICENSE](LICENSE) (GNU GPLv2) and bundled third-party notices under `app/src/main/assets/licenses/`. Please review [BUILD-PUBLIC.md](BUILD-PUBLIC.md) before redistributing third-party binaries.

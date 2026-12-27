# SynthDeck

**An open-source Android MIDI player for people who love customizing how their music sounds with SoundFonts (`.sf2` / `.sf3`) and TiMidity++ settings (`.cfg`).**

手元の MIDI ファイル（`.mid` / `.kar` / `.rmi`）や MOD・音声ファイルを、お気に入りの SoundFont（`.sf2` / `.sf3`）や TiMidity++ の `.cfg` 設定でじっくり鳴らせる Android 音楽プレーヤーです。

---

## Download & Install / ダウンロード・導入

- **Latest Release / 最新版 APK:** [GitHub Releases (Latest)](https://github.com/syombolic2525/synthdeck/releases/latest)
- **Supported Android / 対応 OS:** Android 8–16（`minSdk 24` / Android 7.0+、16 KB ページサイズ対応）
- **Choosing an APK / ABI の選び方:**
  - `SynthDeck-*-arm64-v8a.apk` — Recommended for modern 64-bit Android devices / 現行の 64bit Android 端末向け（実機検証済み・16 KB ELF アライン済み）
  - `SynthDeck-*-armeabi-v7a.apk` — For older 32-bit Android devices / 旧型の 32bit Android 端末向け（ビルド・署名検証のみ）
  - Verify checksums with `SHA256SUMS.txt` attached to each release / 各リリース添付の `SHA256SUMS.txt` で整合性を確認できます。
- **Auto-Updates via Obtainium / Obtainium での自動更新:** Add `https://github.com/syombolic2525/synthdeck` in [Obtainium](https://github.com/ImranR98/Obtainium) to track signed GitHub Releases directly.
- **Sideloading / インストール手順:** Download the APK matching your device ABI and open it to install. Android will ask you to allow installing unknown apps for your browser or file manager. / 端末に合う APK をダウンロードして開き、Android の案内どおりに「不明なアプリのインストール」を許可してください。
- **Privacy / プライバシー:** Offline-first — no ads, no analytics, no telemetry. Audio and SoundFont folders are accessed strictly via Android Storage Access Framework (SAF). See [PRIVACY.md](PRIVACY.md). / 完全オフライン動作・広告なし・解析やテレメトリなし。ファイルアクセスは Android SAF 経由のみです（詳細は [PRIVACY.md](PRIVACY.md)）。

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
  Turn off **Key press depth & release fade** to keep keys flat. Each held key lights in its channel color, even when the note bends. **Glow around active keys** works independently.
  「鍵盤の押し込みとリリース余韻」をオフにすると、鍵盤は沈まず、押している間だけチャンネルの色で光ります。「鍵盤のまわりに光を広げる」は個別に切り替えられます。
- **Refined File & Playlist Library**
  Multi-select files across folders and search results, sort and batch-edit playlists with undo, and play a folder together with all of its nested subfolders.
- **Live Per-Channel Mixer & Cross-SoundFont Hot-Swapper**
  Mute, multi-solo, adjust channel levels, or swap any instrument mid-song across all `.sf2` / `.cfg` presets in your library — with optional per-song preset saving and a quick switcher covering every registered SoundFont source with access status and resolved file sizes.
- **64-Band Dual-Rate FFT Waterfall, Live Freeverb & Tools**
  Real-time Freeverb output trim (`%`), clarified DSP presets, refreshed visualizer palettes, searchable settings with section shortcuts, tempo & transpose, A–B repeat, synced lyrics, SAF WAV/batch export, and USB/Bluetooth MIDI keyboard input.
- **Default Built-in SoundFont / 既定の同梱音源**
  Bundles unmodified `TimGM6mb.sf2` (GNU GPLv2) so you can play immediately out of the box, then point SynthDeck to any `.sf2`, `.sf3`, or TiMidity `.cfg` folder on your device via SAF.

### First-time setup on Android / Android 版の初期セットアップ

On a fresh install, SynthDeck shows a short **Getting started** guide (also available anytime under **Settings → About → Getting started**):

1. **Create SynthDeck folders (optional but recommended):** Tap **Set up SynthDeck folders** (or use the same button on the empty Files tab) and create or pick a folder named `SynthDeck` inside `Documents` or `Music`. SynthDeck creates `SynthDeck/midi`, `SynthDeck/soundfonts`, and `SynthDeck/playlists` inside it and registers them with read-only SAF access (no All Files Access needed).
2. **Add external SoundFonts (optional):** Built-in `TimGM6mb.sf2` works immediately. To use your own `.sf2`, `.sf3`, or `.cfg`, copy them into `SynthDeck/soundfonts` (or any folder) and register them in **SoundFont Manager**.
3. **Prepare CFG Studio data (optional):** Only needed if you want to rebalance SoundFont volumes toward SC-88Pro levels on Android.
   - **Required once:** Download `data030403.zip` from [Saito's TiMidity++ storeroom](https://timidity.s11.xrea.com/storeroom.htm) (*"各種音源データ v2003/4/3"*). Load the ZIP directly without unzipping (`vol8p.csv` also works).
   - **Optional (bank > 0 extension tones):** Load `Sc88pro.imd` (from MIDI tone definitions such as TMIDI Player) or a UTF-8 CSV with `bank,program` lines.

新規インストール時は初回起動時に **「はじめかた」** ガイドが表示されます（あとから **「設定 → このアプリについて → はじめかた」** でもいつでも開けます）。

1. **SynthDeck フォルダを用意する（推奨）:** 「SynthDeck フォルダを用意する」ボタン（ファイルタブの未設定画面にも表示）から `Documents` や `Music` などで `SynthDeck` フォルダを作成・選択すると、`SynthDeck/midi`・`soundfonts`・`playlists` を自動作成し、安全な SAF 権限で登録します（全ファイルアクセス権限は不要）。
2. **外部サウンドフォントを登録する（任意）:** 内蔵 `TimGM6mb.sf2` はすぐ鳴らせます。お好みの `.sf2` / `.sf3` / `.cfg` を `SynthDeck/soundfonts` などに置き、「サウンドフォント管理」から登録してください。
3. **CFG Studio 用の音量データを準備する（任意）:** Android 上で SF2 の音量バランスを SC-88Pro 基準に整えたいときだけ使います。
   - **必須（初回のみ）:** [Saito さんの配布ページ](https://timidity.s11.xrea.com/storeroom.htm) の「各種音源データ v2003/4/3」から `data030403.zip` をダウンロードし、解凍せずそのまま読み込んでください（展開済みの `vol8p.csv` も使えます）。
   - **任意（バンク0以外の拡張音色）:** 拡張音色も個別に調整したい場合のみ、TMIDI Player 等の音色定義に含まれる `Sc88pro.imd`、または `bank,program` 形式の UTF-8 CSV を読み込めます。

### Balancing SoundFonts / 音源ごとの音量差が気になるときは

A `.cfg` file tells SynthDeck which sounds to use and how loud to play them. SynthDeck includes the TiMidity++ precision CFG Studio on Android as well as in the optional Windows tool [SynthDeck CFG Studio](tools/cfg-studio/README.md). Both adjust instrument, drum, and overall levels toward the SC-88Pro balance so volume jumps are reduced when you switch SoundFonts.

`.cfg` は、楽器ごとの音色や音量を指定する設定ファイルです。音源を替えるとドラムだけが大きく聴こえる、といったときに役立つのが [SynthDeck CFG Studio](tools/cfg-studio/README.md) です。Android 版にも同じ TiMidity++ 精密測定を組み込み、楽器・ドラム・全体音量を SC-88Pro のバランスへ近づけます。

<details>
<summary>Creating and using a CFG on Android / スマホで CFG を作って使うには</summary>

Open **SoundFont manager → CFG Studio**, load `data030403.zip` (or `vol8p.csv`) once, choose one or more SoundFonts, and tap **Adjust and save CFG**. SynthDeck runs the same TiMidity++ precision measurement as the desktop tool, then lets you switch to the saved CFG immediately. Several selected SF2s are combined into one CFG: entries lower in the list take priority and override the same tone, and you can reorder them before saving. The selected SoundFonts stay referenced by SynthDeck on that device. If you move the CFG to another device, keep the SF2 files it names in the same relative position.

「サウンドフォント管理」右上の「CFG Studio」を開き、先に「SC-88Pro音量データを読み込む…」から `data030403.zip`（または `vol8p.csv`）を読み込みます。SoundFont を1つ以上選んで「精密調整して保存」を押すと、Windows 版と同じ TiMidity++ 精密測定を端末内で実行します。SF2 を複数選ぶと1つの CFG にまとめて保存します。上にある SF2 が基本となり、下の SF2 ほど優先されて同じ音色を上書きします（TiMidity++ の重ね読みと同じ）。並び順は上下ボタンで変更できます。保存後にそのまま CFG へ切り替えられ、次回以降も選んだ SoundFont を参照して再生できます。別の端末へ CFG を移すときは、CFG と参照先の SF2 を同じ相対位置に置いてください。
全体音量の基準は「全体音量の基準」欄で標準からの差を dB 指定できます。0 dB で従来どおり（フル構成 −23.68 LUFS / 一部構成 −9.52 dB）、＋で大きく、−で小さくなり、音色間のバランスは保たれます。指定値は次回起動時にも引き継がれます。

![SynthDeck CFG Studio の「おまかせ」画面。音量表とエンジンを設定し、SF2 または CFG を選んで保存します。](tools/cfg-studio/quick-start.png)

</details>

---

## Screenshots

<table>
  <tr>
    <th width="50%" align="center">Piano Roll — Vertical Fall / 縦スクロール</th>
    <th width="50%" align="center">Piano Roll — Horizontal Scroll / 横スクロール</th>
  </tr>
  <tr>
    <td width="50%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.jpg" width="300" alt="Piano Roll vertical falling view" /></td>
    <td width="50%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.jpg" width="300" alt="Piano Roll horizontal scrolling view" /></td>
  </tr>
</table>

<table>
  <tr>
    <th width="33%" align="center">Meters / チャンネルメーター</th>
    <th width="33%" align="center">Keys / 使用中鍵盤（1列・最大化）</th>
    <th width="33%" align="center">FFT — Spectrum &amp; Waterfall</th>
  </tr>
  <tr>
    <td width="33%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.jpg" width="230" alt="Per-channel meters and waveform graphs" /></td>
    <td width="33%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.jpg" width="230" alt="Live per-channel mini keyboards" /></td>
    <td width="33%" align="center"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.jpg" width="230" alt="FFT spectrum and waterfall" /></td>
  </tr>
</table>

---

## Known Limitations / 既知の制限事項

- **32-bit (`armeabi-v7a`) builds are not hardware-tested / 32bit 版は実機未検証:** `armeabi-v7a` APKs are verified for build, 16 KB alignment, and release signature, but have not been tested on physical 32-bit Android hardware.
- **Excluded legacy components / 公開版に含まれない要素:** `sfArk` decompression (`sfArkLib`) and the original legacy default SoundFont (`8Rock11e.sfArk`) are excluded from public releases for licensing clarity.
- **External SoundFont licensing / 外部音源の権利:** Users are responsible for complying with the license terms of any external `.sf2`, `.sf3`, `.cfg`, or audio files they load into SynthDeck.

---

## Build from Source

See [BUILD-PUBLIC.md](BUILD-PUBLIC.md) and [REBORN.md](REBORN.md) for SDK/NDK versions, release signing & verification steps, 16 KB ELF alignment checks, and public release (`-PpublicRelease=true`) build commands.

## Privacy & License

- Privacy policy: [PRIVACY.md](PRIVACY.md) (no ads, no analytics, no telemetry).
- License: [LICENSE](LICENSE) (GNU GPLv2) and bundled third-party notices under `app/src/main/assets/licenses/`. See [BUILD-PUBLIC.md](BUILD-PUBLIC.md) for native library linking and source distribution details.

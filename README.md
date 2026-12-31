# SynthDeck

**An open-source Android MIDI, MOD, and audio player built for customizing playback with your own SoundFonts (`.sf2` / `.sf3`) and TiMidity++ `.cfg` setups.**

手元の MIDI（`.mid` / `.kar` / `.rmi`）や MOD・音声ファイルを、お気に入りの SoundFont（`.sf2` / `.sf3`）や TiMidity++ の `.cfg` 設定でじっくり鳴らせるオープンソース Android 音楽プレーヤーです。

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

## Features / 主な機能

- **Dual synthesis engines (`TiMidity++` + `FluidSynth 2.6.3`):** Switch backends anytime, with `.sf3` support and GUS `.cfg` bank, drum, `amp`, and `pan` mapping parity on FluidSynth.
- **In-place external SoundFonts via Android SAF:** Select your folder once to read large `.sf2`, `.sf3`, and `.cfg` files directly without copying them into app storage or requesting All Files Access (`MANAGE_EXTERNAL_STORAGE`).
- **60fps Piano Roll & Visualizers:** Vertical falling or horizontal scrolling piano roll with `0.2x`–`2.0x` speed, pinch zoom, and Bluetooth/local latency compensation, plus per-channel meters, mini keyboards, and a 64-band dual-rate FFT waterfall.
- **Live Per-Channel Mixer & SoundFont Swapper:** Mute, multi-solo, adjust channel levels, or hot-swap instruments across registered `.sf2` / `.cfg` sources mid-song, with per-song presets and export to a new `.cfg`.
- **Audio Effects & Playback Tools:** 7-band real-time equalizer with presets, Freeverb and DSP effects, optional Natural Polish adjustment for TiMidity++, tempo and transpose, A–B repeat, embedded MIDI text, GS/XG LCD messages and synced lyrics, SAF WAV/batch export, and USB/Bluetooth MIDI keyboard input.
- **Ready out of the box + Built-in CFG Studio:** Bundles unmodified `TimGM6mb.sf2` (GNU GPLv2) for immediate playback, and includes CFG Studio on Android (plus an optional [Windows tool](tools/cfg-studio/README.md)) to balance SoundFont volumes toward SC-88Pro levels.

- **2つの合成エンジン（TiMidity++ / FluidSynth 2.6.3）：** 設定から切り替え可能。FluidSynth でも `.sf3` と GUS `.cfg` のバンク・ドラム・`amp`/`pan` マッピングを再現します。
- **コピー不要の外部音源読み込み（Android SAF）：** フォルダを一度選ぶだけで、大容量の `.sf2` / `.sf3` や日本語パスを含む `.cfg` をそのまま読み込めます（全ファイルアクセス権限は不要）。
- **60fps ピアノロール＆各種ビジュアライザー：** 縦／横スクロール、0.2x〜2.0x 速度変更、ピンチズーム、Bluetooth 遅延補正に対応。チャンネルメーター、使用中鍵盤、64 バンド FFT ウォーターフォールも備えています。
- **リアルタイムミキサー＆音色差し替え：** 再生中にチャンネル別の音量調整・ミュート・マルチソロ、登録済み `.sf2` / `.cfg` をまたいだ音色差し替えができます。曲別プリセット保存や、元ファイルを残した別名 `.cfg` への書き出しにも対応。
- **エフェクト＆再生機能：** プリセット付き 7 バンドイコライザ、Freeverb・DSP、TiMidity++ 向けの任意のナチュラル補正、テンポ／移調、A-B リピート、曲内テキスト・GS/XG 液晶メッセージ・歌詞表示、SAF 経由の WAV 単体／一括書き出し、USB / Bluetooth MIDI キーボード入力に対応。
- **同梱音源＋内蔵 CFG Studio：** インストール直後から鳴らせる `TimGM6mb.sf2`（GNU GPLv2）を同梱。音源間の音量差を SC-88Pro 基準へ整える CFG Studio も Android 内に搭載しています（[Windows 版](tools/cfg-studio/README.md)あり）。

---

## Download & Install / ダウンロード・導入

- **Latest Release / 最新版 APK:** [GitHub Releases (Latest)](https://github.com/syombolic2525/synthdeck/releases/latest)
- **Supported Android / 対応 OS:** Android 7.0+ (`minSdk 24`, targeting Android 16 / 16 KB page-size ready) / Android 7.0 以上（`minSdk 24`、Android 16・16 KB ページサイズ対応）
- **Choosing an APK / ABI の選び方:**
  - `SynthDeck-*-arm64-v8a.apk` — Recommended for modern 64-bit Android devices / 現行の 64bit Android 端末向け（実機検証済み・16 KB ELF アライン済み）
  - `SynthDeck-*-armeabi-v7a.apk` — For older 32-bit Android devices / 旧型の 32bit Android 端末向け（ビルド・署名検証のみ）
  - Checksums are attached as `SHA256SUMS.txt` on every release. / 各リリースの `SHA256SUMS.txt` で整合性を確認できます。
- **Auto-Updates via Obtainium / Obtainium 自動更新:** Add `https://github.com/syombolic2525/synthdeck` in [Obtainium](https://github.com/ImranR98/Obtainium).
- **Sideloading / インストール:** Download the APK for your ABI, open it, and allow installing unknown apps when prompted. / 端末に合う APK を開いてインストールしてください。
- **Privacy / プライバシー:** Offline-first — no ads, no analytics, no telemetry. See [PRIVACY.md](PRIVACY.md). / 完全オフライン・広告なし・解析やテレメトリなし（詳細は [PRIVACY.md](PRIVACY.md)）。

---

## Setup & CFG Studio / 初期設定・CFG Studio

Built-in `TimGM6mb.sf2` works immediately after install. On first launch, SynthDeck shows a short **Getting started** guide (also available under **Settings → About → Getting started** / **設定 → このアプリについて → はじめかた**).

<details>
<summary>First-time setup on Android / 初期セットアップ手順</summary>

1. **Create SynthDeck folders (optional):** Tap **Set up SynthDeck folders** (or use the same button on the empty Files tab) and choose or create a `SynthDeck` folder in `Documents` or `Music`. SynthDeck creates `midi`, `soundfonts`, and `playlists` inside it via Android SAF.
2. **Add external SoundFonts (optional):** Copy your `.sf2`, `.sf3`, or `.cfg` files into `SynthDeck/soundfonts` (or any folder) and register them in **SoundFont Manager**.
3. **Prepare CFG Studio data (optional):** Only needed if you want to rebalance SoundFont volumes toward SC-88Pro levels (see below).

1. **SynthDeck フォルダを用意する（任意・推奨）：** 「SynthDeck フォルダを用意する」から `Documents` や `Music` 内に `SynthDeck` フォルダを作成・選択すると、`midi`・`soundfonts`・`playlists` を自動作成し SAF 権限で登録します。
2. **外部サウンドフォントを登録する（任意）：** `.sf2` / `.sf3` / `.cfg` を `SynthDeck/soundfonts` などに置き、「サウンドフォント管理」から登録します。
3. **CFG Studio 用の音量データを準備する（任意）：** 音源間の音量差を整えたいときだけ使います（下記参照）。

</details>

<details>
<summary>Balancing SoundFonts with CFG Studio / CFG Studio で音量を揃える</summary>

SynthDeck includes TiMidity++ precision CFG Studio on Android as well as a standalone Windows version ([tools/cfg-studio/README.md](tools/cfg-studio/README.md)). Both measure instruments, drums, and overall loudness toward SC-88Pro levels without modifying the original SoundFont files.

1. Open **SoundFont Manager → CFG Studio** and load `data030403.zip` (*"各種音源データ v2003/4/3"* from [Saito's TiMidity++ storeroom](https://timidity.s11.xrea.com/storeroom.htm)) once without unzipping (`vol8p.csv` also works).
2. *(Optional, bank > 0 extension tones)* Load `Sc88pro.imd` (from MIDI tone definitions such as TMIDI Player) or a UTF-8 `bank,program` CSV.
3. Select one or more `.sf2` or `.cfg` files (lower entries override upper entries when combined into one `.cfg`), choose the balance mode (**SC-88Pro peak** default or **Perceptual loudness**) and optional overall dB offset, then tap **Adjust and save CFG**.
4. Keep the `.cfg` and its referenced `.sf2` files in the same relative layout if you move them to another device.

Android 版・Windows 版（[tools/cfg-studio/README.md](tools/cfg-studio/README.md)）のどちらも同じ TiMidity++ 精密測定を使い、元の SF2 を改変せずに音色・ドラム・全体音量を揃えた `.cfg` を作成します。

1. 「サウンドフォント管理」右上の「CFG Studio」を開き、初回のみ [Saito さんの配布ページ](https://timidity.s11.xrea.com/storeroom.htm) の「各種音源データ v2003/4/3」から入手した `data030403.zip` を解凍せず読み込みます（展開済み `vol8p.csv` も可）。
2. *（任意・バンク 0 以外の拡張音色）* 拡張音色も個別に揃えたい場合のみ、`Sc88pro.imd` または `bank,program` 形式の UTF-8 CSV を読み込めます。
3. `.sf2` または `.cfg` を 1 つ以上選び（複数時は下に置いた音源・CFG ほど優先して 1 本の `.cfg` に統合）、音量の合わせ方（標準の「SC-88Pro ピーク基準」または「聴感ラウドネス」）と必要なら「全体音量の基準（dB）」を指定して「精密調整して保存」を押します。
4. 別の端末へ移すときは、`.cfg` と参照先 `.sf2` の相対位置を保ったままコピーしてください。

</details>

---

## Credits / クレジット

An unofficial fork based on [TiMidity AE](https://github.com/xperia64/timidity-ae) by xperia64, incorporating enhancements from the custom "unko" build of TiMidity++. Many thanks to the original authors for their work.

xperia64 氏の [TiMidity AE](https://github.com/xperia64/timidity-ae) をもとに、TiMidity++（unko 版）の改良を取り入れた非公式フォークです。土台を築いてくださった作者の皆様に感謝いたします。

- **Core open-source components:** [TiMidity++](https://timidity.sourceforge.net/), [FluidSynth](https://www.fluidsynth.org/), [SoX](https://sox.sourceforge.net/), **TimGM6mb.sf2** (Tim Brechbill & David Bolton), and AndroidX / Material Components / Media3.

---

## Known Limitations / 既知の制限事項

- **32-bit (`armeabi-v7a`) builds are not hardware-tested / 32bit 版は実機未検証:** `armeabi-v7a` APKs are verified for build, 16 KB alignment, and release signature, but have not been tested on physical 32-bit Android hardware.
- **Excluded legacy components / 公開版に含まれない要素:** `sfArk` decompression (`sfArkLib`) and the legacy `8Rock11e.sfArk` bank are excluded from public releases for licensing clarity.
- **External SoundFont licensing / 外部音源の権利:** Users are responsible for complying with the license terms of any external `.sf2`, `.sf3`, `.cfg`, or audio files they load.

---

## Build from Source, Privacy & License

- **Build & release verification:** See [BUILD-PUBLIC.md](BUILD-PUBLIC.md) for SDK/NDK versions, public release (`-PpublicRelease=true`) commands, 16 KB ELF alignment checks, release signing, and native library details.
- **Privacy policy:** [PRIVACY.md](PRIVACY.md)
- **License:** [LICENSE](LICENSE) (GNU GPLv2) and bundled third-party notices under `app/src/main/assets/licenses/`.

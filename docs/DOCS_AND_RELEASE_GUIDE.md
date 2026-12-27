# SynthDeck Documentation & Release Writing Guide

このファイルは、人間および各 AI モデル（Claude / Codex / Gemini など）が SynthDeck の公開ドキュメント・ストア説明文・GitHub リリースノートを更新するときの共通手順書です。

---

## 1. ドキュメントの役割分担（正本マップ）

どの情報をどこに書くかを混ぜないことで、矛盾や説明の重複を防ぎます。

| ファイル | 役割（誰向け・何を書くか） | 書いてはいけないもの |
| :--- | :--- | :--- |
| `README.md` | GitHub トップページ（初見ユーザー向け）。アプリの概要・スクリーンショット・主な特徴・導入リンク・クレジット・既知の制限。詳細な手順は `<details>` に畳む。 | リリースノート口調（〜を刷新した等）、細かい設定トグルの使い方解説、内部測定定数（`-23.68 LUFS` 等）、古い画面スクショ。 |
| `fastlane/metadata/android/{en-US,ja-JP}/` | Obtainium / F-Droid 等のストア表示用（`short_description.txt`, `full_description.txt`, `changelogs/<versionCode>.txt`, `images/phoneScreenshots/`）。 | `README.md` と矛盾する機能表記、500 文字を超える長大な changelog。 |
| `tools/cfg-studio/README.md` | Windows 版 CFG Studio の導入・使い方・ビルド手順・詳細仕様。 | 古い UI ボタン名（例：旧「エンジン設定」→現行「初期設定」）。 |
| `BUILD-PUBLIC.md` | ソースからのビルド、公開署名鍵の運用、16 KB アライン検証、ネイティブ構成、リリース前チェックリストの正本。 | 個人環境固有のパス、秘密鍵やパスワード。 |
| `PRIVACY.md` | プライバシー方針と使用権限の説明。`app/src/main/AndroidManifest.xml` の実態と必ず一致させる。 | マニフェストと食い違う権限説明。 |
| `REBORN.md` | 初期 v4.0.0 リビルド時の**アーカイブ資料**（履歴保存用）。現行ガイドとしては使わない。 | `README.md` の Build 案内から現行手順としてリンクしない。 |
| GitHub Releases | バージョンごとの変更点・APK 選び方・`SHA256SUMS.txt`・Compare リンク。 | 誇張表現、テスト未実施の環境を検証済みと書くこと。 |

---

## 2. 文章トーンと「売りの書き方」ルール

1. **あっさり・率直・控えめに書く**
   - 宣伝文句や過剰な美辞麗句（「圧倒的」「究極」「革命的」「完全対応」の連発）は使わない。
   - 何ができるかを短く事実ベースで伝える。読み手に売り込み感を与えない。
2. **トップの箇条書きは「初見の人」基準で粒度を揃える**
   - NG（変更履歴口調）: `clarified DSP presets`, `refreshed visualizer palettes`, `Real-time Freeverb output trim (%)`
   - OK（機能ベース）: `7-band real-time equalizer with presets, Freeverb and DSP effects`
   - 特定トグル 1 個の詳細挙動（例：鍵盤の押し込み設定）や内部パラメータ数値は、`README.md` の主な機能欄に書かず、アプリ内ヘルプや専門ドキュメントに任せる。
3. **オプション機能に勝手に「おすすめ」を付けない**
   - 既定の挙動と任意の選択肢（例：CFG Studio の「SC-88Pro ピーク基準（標準）」と「聴感ラウドネス」）は、好みが分かれる場合はフラットに並べて説明する。
4. **重複を避け、ビジュアルを上に置く**
   - `README.md` では「概要 1〜2 文 → Screenshots → 主な特徴 → ダウンロード → 折りたたみ詳細（初期設定 / CFG Studio）→ クレジット・制限・ビルド」の順を保つ。
   - 同じセットアップ手順（例：`data030403.zip` や `Sc88pro.imd`）をページ内で 2 回以上書かない。
5. **英語と日本語の粒度を揃える**
   - `README.md`・`fastlane`・GitHub Releases のどれも、日本語と英語で内容・項目数・トーンを揃える。片方の言語にだけ細かな補足や新機能を書かない。

---

## 3. スクリーンショットのルール

`fastlane/metadata/android/{en-US,ja-JP}/images/phoneScreenshots/` と `README.md` で使う画像は以下の基準を満たすこと。

1. **上下のシステム領域を必ず除去する**
   - Android 上部のステータスバー（時刻・通知アイコン・Wi-Fi / 電波・電池残量）と、下部のナビゲーションバー（3 ボタン／ジェスチャーバー）を切り落とす。
2. **プライバシーとメタデータを確認する**
   - 通知内容・個人名・私的なファイル名やフォルダパスが映っていないこと。
   - EXIF メタデータを残さないこと。
3. **サイズと日英を揃える**
   - `README.md` で横並びにする画像は同じ縦横比（ピクセルサイズ）に揃える。
   - `en-US` と `ja-JP` の両方を必ず同じ内容で更新する。
4. **古い画面画像を残さない**
   - UI が大きく変わったスクリーンショット（旧タブ名・旧ボタン名など）は、撮り直すかドキュメントから外す。

---

## 4. リリースノート＆Changelog の書き方

### トーンの基本

- **控えめ・落ち着いた文体**にする。メンテナンス更新や小規模な機能追加は、大げさに書かず「細かな機能追加と不具合修正」として淡々とまとめる。
- **ユーザー目線で 3〜5 項目**に絞る。内部クラス名やリファクタ詳細ではなく「再生や操作で何が良くなったか」を書く。
- 既定が変わらない新オプションは「設定から選べるようになりました（標準は従来のまま）」のように安心感のある書き方にする。

### GitHub Release テンプレート（日本語＋English）

```markdown
## 日本語

**SynthDeck X.Y.Z** は、＜小規模な機能追加と不具合修正をまとめたアップデート / 細かな不具合修正と安定化をまとめたメンテナンスアップデート＞です。

- ＜ユーザーに見える変更点 1＞
- ＜ユーザーに見える変更点 2＞
- ＜ユーザーに見える変更点 3＞

通常は **SynthDeck-X.Y.Z-arm64-v8a.apk**、32 ビット ARM 端末では **SynthDeck-X.Y.Z-armeabi-v7a.apk** を選んでください。これまでの公開版にそのまま上書きできます。チェックサムは `SHA256SUMS.txt` にあります。

[Changes since vPREV](https://github.com/syombolic2525/synthdeck/compare/vPREV...vX.Y.Z)

## English

**SynthDeck X.Y.Z** is a ＜small update with minor additions and bug fixes / small maintenance release with bug fixes and stability improvements＞.

- <User-facing change 1>
- <User-facing change 2>
- <User-facing change 3>

Choose **SynthDeck-X.Y.Z-arm64-v8a.apk** for most Android devices or **SynthDeck-X.Y.Z-armeabi-v7a.apk** for 32-bit ARM devices. Updates earlier releases in place. Checksums are in `SHA256SUMS.txt`.
```

### Fastlane Changelog（`fastlane/metadata/android/{ja-JP,en-US}/changelogs/<versionCode>.txt`）

- 500 文字以内に収める（日本語は `・`、英語は `•` で 2〜4 行）。
- GitHub Release の箇条書きをさらに短く要約し、APK 選択案内や URL は入れない。

---

## 5. 更新・公開前の整合チェックリスト

ドキュメント編集やリリースの前に、次を実ファイルと照合すること。

- [ ] **バージョン・対応 OS**: `app/build.gradle` の `minSdk` / `targetSdk` / `versionCode` / `versionName` と矛盾がないか（例：`minSdk 24` は Android 7.0+）。
- [ ] **権限とプライバシー**: `app/src/main/AndroidManifest.xml` の権限・intent-filter と `PRIVACY.md` の記述が一致しているか。
- [ ] **画面ラベル一致**: 手順書に書いたメニュー名・ボタン名が `app/src/main/res/values*/strings.xml` / `studio.xml` および `tools/cfg-studio/MainWindow.xaml` の現行表記と一致しているか。
- [ ] **横断整合**: 新機能や UI 変更（機能削除を含む）が `README.md`、`fastlane/metadata/android/*/full_description.txt`、`tools/cfg-studio/README.md` のあいだで食い違っていないか。
- [ ] **画像確認**: 追加・差し替えしたスクショに上下バーや個人情報が残っていないか。
- [ ] **安全検査**: コミット・push 前に git ガード（`safe_git.py`）が通ること、push 後に GitHub Actions の `Repo safety` が成功すること。

# SynthDeck CFG Studio

手持ちのサウンドフォントを切り替えるたびに音量を直す手間を減らす、Windows 用のツールです。楽器とドラムのバランスを SC-88Pro の測定値に近づけ、TiMidity++ 用の CFG を作ります。音源の波形は変更しません。

Windows 版の単体ツールです。SF2 サウンドフォントから TiMidity++ 用の CFG を作り、既存の CFG も調整できます。Windows 用の TiMidity++ コマンドラインエンジンと、下の音量表を別途用意します。UI は日本語です。Android 版の SynthDeck に組み込まれている CFG Studio と同じ精密測定処理を使います。

## はじめに

1. Windows で配布 ZIP をフォルダーに展開します。起動時にランタイムを求められた場合は、[.NET 8 デスクトップ ランタイム](https://dotnet.microsoft.com/ja-jp/download/dotnet/8.0) の Windows x64 版をインストールします。ソースから作る場合は下のビルド手順を使います。
2. Windows 用の測定エンジンを用意します。SynthDeck の Android 再生処理と同じ音質処理と浮動小数条件で測るには、このリポジトリの `jni\timidity` を `jni\timidity-win\build.ps1` でビルドした `timidity.exe` を使います（MinGW-w64 の `gcc.exe` が必要です）。配布元の他の Windows 用 [TiMidity++](https://sourceforge.net/projects/timidity/files/) も `-Ow` と `--preserve-silence` に対応していれば選べますが、リサンプラや出力段が違うため測定値は SynthDeck の最新エンジンと完全には一致しません。実行ファイルだけを一時フォルダーにコピーして測定するため、隣に専用 DLL が必要な版では動作しないことがあります。
3. [Saito さんの配布ページ](https://timidity.s11.xrea.com/storeroom.htm) の「各種音源データ v2003/4/3」から `data030403.zip` を入手し、**解凍せずに timidity.exe と同じフォルダーに置きます**。展開済みの `vol8p.csv` でも使えます。両方ある場合は CSV が優先です。
4. `SynthDeck CFG Studio.exe` を起動し、右上の「初期設定」を開いてその `timidity.exe` を選びます。エンジンと音量表の準備は初回だけです。音量表だけを別の場所から指定・差し替える場合は「初期設定」の音量表欄にある「選択…」ボタンを使います（`timidity.exe` と同じフォルダーに置いた表を置き換えた場合はエンジンを選び直すだけでも反映されます）。

配布用 ZIP には音量表、測定エンジン、音源、録音、音色一覧を同梱していません。ツールが自動でダウンロードすることもありません。手元で最新の SynthDeck 測定エンジンを使う場合は、ビルドした `timidity.exe` と `vol8p.csv`（または `data030403.zip`）を同じフォルダーに置き、「初期設定」からその `timidity.exe` を選びます。

## 測定エンジンと一致条件

Android 版 CFG Studio と Windows 版 CFG Studio は、どちらも 48 kHz・16 bit・ステレオで、`--resample=g`、音量 70%、ドラム倍率 100%、リバーブ・コーラス・ディレイ無効、`--preserve-silence` を指定して測定します。Windows 版の最新エンジンは `jni\timidity-win\build.ps1 -OutDir build\timidity-win-quality` で作れます。ビルドした `timidity.exe` を音量表と同じフォルダーに置いてください。最新エンジンと Android 版の WAV 出力はバイト単位で一致することをテスト用 MIDI で確認しています。

## CFG を作る

1. 「SC-88Pro 調整」に SF2 または CFG（または SF2 が入ったフォルダー）をドロップします。
   - **複数の SF2 / CFG を入れた場合**：「1つの CFG に重ねて統合（下が優先）」で上下の順番（↑↓）を決めて 1 つのバランス済み CFG にまとめることも、「ファイルごとに個別出力（一括バッチ）」で一括変換することもできます。
   - **既存の CFG を入れた場合**：直接 `%font` で SF2 を指定している CFG に加え、`source` / `dir` で分割された CFG の展開にも対応しています。
2. 必要なら「音量の合わせ方」と「全体音量の基準（標準比 dB）」を選びます。
   - **音量の合わせ方**：既定の「SC-88Pro ピーク基準（標準）」は最大ピーク振幅を `vol8p.csv` に直接揃えます。低音の量感を抑えたい音源向けに「聴感ラウドネス（K-weighted）」も選べます（ベース音色は実演奏音域 C2〜C4 で測定）。
   - **全体音量の基準**：`-6 / -3 / 0 / +3 / +6` プリセットまたは任意数値で、音色間のバランスを保ったまま全体を上下できます。
3. **「SC-88Pro に揃えて CFG を作成」** を押します。完了後に精度サマリー（中央誤差・最大誤差・最終 LUFS / dB）が表示され、そのまま「音色チェックで聴き比べる →」から元の音と補正後を実曲 MIDI や音色フレーズで A/B 試聴・微調整できます。
4. 「保存先を開く」で確認します。スマホでは CFG と参照先の SF2 を相対パスが合うように一緒にコピーし、SynthDeck のサウンドフォント管理で CFG を選びます。CFG だけでは音は出ません。

### どこまで揃う？

- 弱・中・強で実際に音を鳴らし、音量表に対応する標準 128 音色と SC-88Pro 全 26 ドラムキットの GS 拡張キー（25～88 鍵）について、音量を指定する `amp` を精密調整します。ミュートの `amp=0` は保ちます。
- 非標準ドラムキットでも、測定済みドラムキットと同一の SF2 サンプルを使うキーは補正値を自動継承します。また複数の SF2 / CFG を重ね合わせたときは、対象外の音色も各 SF2・旋律/ドラムごとの基準差に追従します。
- 拡張音色も個別に合わせる場合は、「初期設定」から `Sc88pro.imd` または `bank,program` 形式の CSV を選ぶ（あるいは `timidity.exe` の隣に置く）と、バンク 0 以外の SC-88Pro 拡張音色も個別に精密調整します。
- 標準音色とドラムが揃った音源は内蔵の測定用 MIDI で −23.68 LUFS を目標にし、部分音源ではピークの相対値（−9.516 dB）を使います。どちらも「全体音量の基準（標準比 dB）」で同じ差だけ上下でき、高い＋dB 指定時でも相対バランスを崩さず安全に全体シフトします。
- PAT 専用 CFG や SF3（Ogg 圧縮 SoundFont）には対応していません。SF3 は Polyphone 等で SF2 に変換してからご利用ください。

### 音色チェックと微調整

「音色チェック・微調整」タブでは、作成した結果や既存の SF2 / CFG を開き、一覧で各音色の `元 amp` / `新 amp` / `補正 dB` / `目標誤差` を確認しながら、音色フレーズや手持ちの実曲 MIDI で「元の音」と「補正後」を即座に A/B 試聴できます。気に入らない音色だけ個別に `amp` を変更したり「元に固定」して保存できます。

設定や実機録音基準は `%LOCALAPPDATA%\SynthDeck CFG Studio` に保存されます。測定レポートにはローカルのファイルパスが含まれるため、共有するときは内容を確認してください。

## Build from source

Windows x64 と [.NET 8 SDK](https://dotnet.microsoft.com/download/dotnet/8.0) を使い、リポジトリまたは展開したソース ZIP のルートから実行します。Android SDK と Gradle は不要です。

```powershell
Set-Location .\tools\cfg-studio
dotnet publish .\CfgStudio.csproj -c Release -r win-x64 --self-contained false -o .\publish
```

配布用には同じフォルダーで `.\Package.ps1` を実行します。`bin\packages` 以下にソース ZIP と、そのソースだけからビルドした Windows 版 ZIP ができます。配布時には同じ組の 2 ファイルを掲載してください。

ビルド後の動作確認には `.\SmokeTest.ps1 -Engine 'C:\TiMidity\timidity.exe'` を使えます。エンジンのパスは環境に合わせて変更してください。テスト用にリポジトリ内の TimGM6mb.sf2 を使います。ソース ZIP だけを展開した場合は `-Font` で手持ちの TimGM6mb.sf2 の場所を指定します。ミュート、同じドラムの複数割当、元ファイルと既存出力の保護を確認します。

## ライセンスとクレジット

このツールのソースと実行ファイルは GNU GPL バージョン 2（GPL-2.0-only）で提供します。ライセンス全文はリポジトリ直下または配布 ZIP の `LICENSE` をご覧ください。実行ファイルを再配布するときは、対応するソースコードも GPL に従って提供してください。

CFG を作るきっかけになったサムさんの CreateCFG、TiMidity++ の開発者の皆さん、測定資料を公開してくださった方々に感謝します。SynthDeck CFG Studio は独立した非公式ツールです。Roland 社や CreateCFG の作者による提供・監修はありません。外部のプログラム、音源、設定や測定データにはそれぞれの利用条件が適用されます。

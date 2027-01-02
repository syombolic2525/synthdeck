# SynthDeck (Public Release Guide)

独立した非公式の TiMidity AE フォーク。公開版ビルド (`-PpublicRelease=true`) の Android アプリ ID は `app.synthdeck.player`（個人開発用 debug ビルドは既定の `com.xperia64.timidityae.reborn.debug` を維持）。JNI と Java のクラス名は元プロジェクトの名前空間を保っている。元ソースの権利表示は各ファイルおよび `app/src/main/assets/licenses/` にある。

## ビルド

- JDK 17 以上（検証環境は JDK 21）、Gradle 8.14.3（同梱の `./gradlew` を使用）、Android SDK Platform 36、Build Tools 36.0.0、NDK 29.0.14033849 を用意し、`ANDROID_HOME` と `JAVA_HOME` を設定する。初回の Gradle/Maven 依存取得にはネット接続が必要。
- リポジトリルートをカレントにして次を実行する（公開版は `-PpublicRelease=true` を付与）。APK 生成のみなら `:app:assembleRelease` 単体で実行でき、JVM ユニットテストを併せて確認する場合に `:app:testReleaseUnitTest` を追加する。

```sh
# 64-bit (arm64-v8a) APK + release unit tests
./gradlew -PpublicRelease=true -Pabis=arm64-v8a :app:assembleRelease :app:testReleaseUnitTest

# 32-bit (armeabi-v7a) APK
./gradlew -PpublicRelease=true -Pabis=armeabi-v7a :app:assembleRelease
```

## 署名と配布鍵

- Gradle ビルドの署名前の成果物は `app/build/outputs/apk/release/app-release-unsigned.apk`。リポジトリには署名鍵やパスワード（`keystore.properties` 等）を一切含めない。
- 公開リリース APK（`arm64-v8a` / `armeabi-v7a`）は、v4.0.0 公開時に専用作成した配布用キーストアで `apksigner` により署名し、v4.0.0 以降ずっと同一の証明書で固定している（そのため既存バージョンからの上書きアップデートでデータを維持できる）。
  - **Subject**: `CN=SynthDeck, O=SynthDeck`
  - **Certificate SHA-256**: `5fcface8fa2b0f17e4949715059fbc45ae2753ae57e54c978bdac0929f46d0cb`
- ローカルの Android Instrumented Test を行う場合のみ `-PrcInstrumented=true :app:assembleReleaseAndroidTest` を使用し、その場合に限り検証用の開発鍵を使う。

## 音源・ライセンス・ネイティブリンク構成

- **初回同梱音源**: `app/src/main/assets/TimGM6mb.sf2`（未改変・編集可能な元 SF2、GNU GPLv2、`TimGM6mb-NOTICE.txt` および `TimGM6mb-COPYING.txt` 同梱）。公開版から `sfArk` 展開機能（`sfArkLib`）と従来の既定音源（`8Rock11e.sfArk`）は除外している。FluidR3 GM などの外部 SoundFont（`.sf2` / `.sf3`）や既存 `.cfg` は利用者自身が用意し、Android SAF 経由で読み込める。
- **ネイティブライブラリのリンク構成とソース提供**:
  - `libtimidityplusplus.so`: TiMidity++ 本体と補助モジュール（`arc`, `unimod`, `utils`, `interface`, `timidityhelperstatic`）を静的リンク。
  - `libfluidsynth_jni.so`: FluidSynth 2.6.3（LGPL-2.1）、libsndfile 1.2.2（LGPL-2.1）、Ogg/Vorbis 系ライブラリを静的ライブラリとしてビルドし、JNI ラッパーに静的リンク。
  - `libsoxhelper.so`: SoX および各コーデック（`flac`, `opus`, `vorbis`, `ogg`, `lame`, `mad`, `faad2`, `mp4ff`, `wavpack`, `gsm`, `lpc10` 等）を静的リンク。
  - `libtimiditycli.so`（`app/src/main/jniLibs/<abi>/`）: CFG Studio の精密測定用に、TiMidity++ 2.15.0 由来の改変済み `jni/timidity` ソースツリーから Android 向けにビルドしたもの（48 kHz オフライン描画、float ミキシング・リミッティング・Gaussian リサンプラー・`-ffp-contract=off` 適用。未改変の上流ビルドではない）。上流ソースアーカイブ（SHA-256 付き）、生成済み `config.h` / `interface.h`、`Android.cli.mk`、再現用 `build-cli.ps1` を `jni/timidity-cli/` に同梱。`app/src/main/assets/licenses/native/timidity-cli/` に対応ライセンスを収録している。
  - これらすべてのネイティブソースおよびビルド定義（`jni/**/Android.mk`、`jni/Application.mk`、`app/build.gradle`）は本リポジトリに含まれており、リポジトリ単体から完全な再ビルド・再リンクが可能。

CFG Studio 用の TiMidity++ CLI だけを作り直す場合:

```powershell
pwsh -File jni/timidity-cli/build-cli.ps1 -InstallToApp
```
- **権利表示・依存一覧**: アプリ内の設定「SynthDeck について・ライセンス」から `app/src/main/assets/licenses/` 配下の同梱通知（`00-SynthDeck.txt`、`TiMidityAE-COPYING.txt`、`TimGM6mb-*`、`native/*`、`android/*`）を確認できる。`app/src/main/assets/licenses/Android-dependencies.txt` は `releaseRuntimeClasspath` の実解決結果。

## リリース前チェックリスト

GitHub Releases へ公開する前に、各 ABI（`arm64-v8a` / `armeabi-v7a`）に対して以下を実行・確認する。

1. **JVM ユニットテスト**: `./gradlew -PpublicRelease=true -Pabis=arm64-v8a :app:testReleaseUnitTest` が全件パスすること。
2. **Android Lint**: `./gradlew -PpublicRelease=true :app:lintRelease` でエラー 0 件を確認すること。
3. **実機／エミュレーターテスト（Instrumented Test）**: 必要に応じて `-PrcInstrumented=true :app:assembleReleaseAndroidTest` でビルドし、`app/src/androidTest/` の `PublicReleaseSetupTest`・`ExternalSoundfontRenderTest` 等を実機またはエミュレーター上で確認すること。
4. **16 KB ページアライン**: 各リリース APK を `zipalign -f -P 16 4` で整列し、署名後に `zipalign -c -P 16 4 <signed.apk>` が成功すること。
5. **署名と検証**: 配布鍵で `apksigner sign` し、`apksigner verify --print-certs <signed.apk>` で APK Signature Scheme v2/v3 検証 OK および証明書 SHA-256（`5fcface8...46d0cb`）一致を確認すること。
6. **ABI 構成・権限確認**: `aapt2 dump badging` / APK 内容検査で各 APK が対象 ABI のみを含み、`MANAGE_EXTERNAL_STORAGE` および `INTERNET` を要求していないことを確認すること。
7. **チェックサムと安全検査**: `SHA256SUMS.txt` を生成し、リポジトリの CI（`Android CI` / `Repo safety`）がパスしていること。

Upstream: https://github.com/xperia64/timidity-ae/tree/3.0

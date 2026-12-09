# SynthDeck 4.0.0 (Public Release Guide)

独立した非公式のTiMidity AEフォーク。公開版ビルド (`-PpublicRelease=true`) のAndroidアプリIDは `app.synthdeck.player`（個人開発用debugビルドは既定の `com.xperia64.timidityae.reborn.debug` を維持）。JNIとJavaのクラス名は元プロジェクトの名前空間を保っている。元ソースの権利表示は各ファイルおよび `app/src/main/assets/licenses/` にある。

## ビルド

- JDK 17以上（検証環境はJDK 21）、Gradle 8.14.3、Android SDK Platform 36、Build Tools 36.0.0、NDK 29.0.14033849を用意する。ANDROID_HOMEとJAVA_HOMEを設定する。初回のGradle/Maven依存取得にはネット接続が必要。
- 展開したディレクトリをカレントにして次を実行する（公開版は `-PpublicRelease=true` を付与。APK の生成のみなら `:app:assembleRelease` 単体で実行でき、ユニットテスト確認を含める場合のみ `:app:testReleaseUnitTest` を追加する）。

```sh
./gradlew -PpublicRelease=true -Pabis=arm64-v8a :app:assembleRelease
```

署名前の成果物は `app/build/outputs/apk/release/app-release-unsigned.apk`。正式鍵は含まない。ローカルのAndroidテストには `-PrcInstrumented=true :app:assembleReleaseAndroidTest` を使用し、その場合に限り検証用の開発鍵を使う。配布する2つのAPKは、同じunsigned成果物を保存し、そのコピーに開発用の署名を加えたもの。

- 初回音源 `app/src/main/assets/TimGM6mb.sf2`。元の編集可能なSF2、GPLv2と通知文を同梱。FluidR3 GMは独立した追加パックとして利用できる。
- 設定の「SynthDeckについて・ライセンス」から同梱通知を確認できる。ソースツリーにはAndroid/NDKビルド定義と音源エンジンのソースがある。`app/src/main/assets/licenses/Android-dependencies.txt` はreleaseRuntimeClasspathの実解決結果。
- この候補からsfArk展開機能と従来の既定音源を除外した。既存CFGはSAFで読み込める。試験には `PublicReleaseSetupTest` と `ExternalSoundfontRenderTest` がある。
- 正式配布前に、元アプリのGPL v2.0指定とAndroidX/Media3（Apache-2.0）等の結合条件、LGPL静的リンク部のソース提供・再リンク手順、SoXコーデックや原版から継承した素材の権利表示を確定する必要がある。

Upstream: https://github.com/xperia64/timidity-ae/tree/3.0
